package org.nodescope.android.core.network

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import org.nodescope.android.core.model.Coordinate

internal data class BeaconRecordedRoute(val hopCount: Int, val hops: List<Hop>, val lastSeen: Long) {
    @Serializable
    data class Hop(val hashBytes: String, val node: Node? = null) {
        val label: String get() = node?.name?.takeIf(String::isNotBlank) ?: hashBytes.uppercase()
    }

    @Serializable
    data class Node(
        val name: String? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val lat: Double? = null,
        val lng: Double? = null,
        val publicKey: String? = null,
    ) {
        val coordinate: Coordinate? get() = Coordinate.gps(latitude ?: lat, longitude ?: lng)
    }

    fun matchesEndpoints(source: String, target: String): Boolean {
        fun matches(hop: Hop?, key: String): Boolean =
            hop?.node?.publicKey?.takeIf { it.isNotEmpty() }?.lowercase()?.let { it == key.lowercase() } ?: true
        return matches(hops.firstOrNull(), source) && matches(hops.lastOrNull(), target)
    }

    @Serializable
    data class WithinRegion(val hopCount: Int, val hops: List<Hop>, val lastSeen: Long) {
        val route: BeaconRecordedRoute get() = BeaconRecordedRoute(hopCount, hops, lastSeen)
    }

    @Serializable
    data class CrossRegion(val sourceSegment: List<Hop>, val targetSegment: List<Hop>,
        val crossHop: Boundary, val totalHops: Int) {
        @Serializable data class Boundary(val lastSeen: Long)
        val route: BeaconRecordedRoute get() = BeaconRecordedRoute(totalHops, sourceSegment + targetSegment, crossHop.lastSeen)
    }
}

internal suspend fun BeaconBackend.recordedRoutes(source: String, target: String, region: String?): List<BeaconRecordedRoute>? =
    coroutineScope {
        val from = async { nodeReader.nodeSummary(source) }
        val to = async { nodeReader.nodeSummary(target) }
        val a = from.await()
        val b = to.await()
        // Longer query prefixes also find routes recorded with shorter hops. With no advertised
        // width, narrow the search before the server applies its result limit.
        fun prefix(key: String, node: BeaconNode?) =
            key.lowercase().take(2 * (node?.hashSize?.takeIf { it in 1..4 } ?: 4))
        val fromHash = prefix(source, a)
        val toHash = prefix(target, b)
        val selected = region.orEmpty().split(",").map(String::trim).filter(String::isNotEmpty)
        fun filter(codes: List<String>): List<Pair<String, String>> {
            val normalized = codes.map(String::uppercase).distinct().sorted()
            return if (normalized.size in 1..100) listOf("iatas" to normalized.joinToString(",")) else emptyList()
        }
        val routes = try {
            client.get(ListSerializer(BeaconRecordedRoute.WithinRegion.serializer()), listOf("routes", "search"),
                listOf("from" to fromHash, "to" to toHash) + filter(selected)).map { it.route }
        } catch (e: BeaconApiException.Server) {
            if (e.status == 404) return@coroutineScope null
            throw e
        }
        val areaA = a?.iatas?.maxByOrNull { it.lastHeard ?: Long.MIN_VALUE }?.iata
        val areaB = b?.iatas?.maxByOrNull { it.lastHeard ?: Long.MIN_VALUE }?.iata
        val cross = if (areaA != null && areaB != null && !areaA.equals(areaB, true)) {
            // A crossing can use any region where either endpoint was heard.
            val heardAreas = (a?.iatas.orEmpty() + b?.iatas.orEmpty()).map { it.iata }
            val crossFilter = if (selected.isEmpty()) emptyList() else filter(selected + heardAreas)
            try {
                client.get(ListSerializer(BeaconRecordedRoute.CrossRegion.serializer()), listOf("routes", "cross"),
                    listOf("fromHash" to fromHash, "toHash" to toHash) + crossFilter).map { it.route }
            } catch (e: BeaconApiException.Server) {
                if (e.status != 404) throw e
                emptyList()
            }
        } else emptyList()
        (routes + cross).filter { it.matchesEndpoints(source, target) }.sortedWith(compareBy<BeaconRecordedRoute> { it.hopCount }.thenByDescending { it.lastSeen })
    }
