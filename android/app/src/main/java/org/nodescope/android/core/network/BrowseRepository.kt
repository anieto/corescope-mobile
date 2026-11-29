package org.nodescope.android.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.nodescope.android.core.model.*

/** A GRP_TXT/CHAN packet from /api/packets, reduced to what channel monitoring needs. */
data class ChannelPacket(
    val id: Long, val hash: String, val firstSeen: String?, val observationCount: Int,
    val observerName: String?, val snr: Double?, val payload: GroupPayload,
)
/** Server-decoded group payload: `CHAN` when the analyzer decrypted it, `GRP_TXT` when it could not. */
data class GroupPayload(
    val type: String, val channel: String? = null, val channelHash: Int? = null,
    val mac: String? = null, val encryptedData: String? = null,
    val sender: String? = null, val text: String? = null, val pathLength: Int? = null,
)

interface BrowseRepository {
    suspend fun channels(selection: AnalyzerSelection): List<MeshChannel>
    /**
     * Newest first from [offset] (0 = the latest page). `total` says whether older messages exist;
     * CoreScope reports the channel's total, Beacon the loaded count plus one while more remain.
     */
    suspend fun channelMessages(host: String, hash: String, offset: Int = 0): ChannelMessagesResponse
    suspend fun cachedChannelPreview(host: String, hash: String): Cached<ChannelMessagesResponse>? = null
    /** Preview-only fetch, using the same latest 500 messages as iOS. */
    suspend fun regionalChannelPreviewMessages(host: String, hash: String): ChannelMessagesResponse =
        channelMessages(host, hash)
    suspend fun liveChannelMessages(host: String, hash: String): ChannelMessagesResponse =
        channelMessages(host, hash)
    suspend fun channelPackets(selection: AnalyzerSelection): List<ChannelPacket>
    suspend fun observers(host: String): List<MeshObserver>
    suspend fun observerAnalytics(host: String, id: String): ObserverAnalytics
    suspend fun nodeHealth(host: String, publicKey: String): NodeHealth
    suspend fun nodePaths(host: String, publicKey: String): NodePaths
    suspend fun nodeReach(host: String, publicKey: String): NodeReach
    /** Neutral neighbors: CoreScope derives them from reach; Beacon reads its neighbors endpoint. */
    suspend fun neighbors(host: String, publicKey: String): NeighborCollection = nodeReach(host, publicKey).neighborCollection()
    suspend fun nodeAnalytics(host: String, publicKey: String, days: Int): NodeAnalytics
    /** Beacon's cut-down node health; CoreScope sources use [nodeHealth]. */
    suspend fun beaconNodeHealth(host: String, publicKey: String): BeaconNodeHealth =
        throw BeaconUnsupportedException(BackendCapability.NODE_HEALTH)
    suspend fun packetDetail(host: String, hash: String): PacketDetail
    /** Every node on the analyzer (no region), for Explore's search and dashboard. */
    /** Beacon only: one observer's server record (CoreScope screens use the observer list). */
    suspend fun observerDetail(host: String, id: String): MeshObserver =
        throw UnsupportedOperationException("Observer detail is not available on this server.")
    suspend fun repeaterIsUnclaimed(host: String, publicKey: String): Boolean = false
    suspend fun repeaterMetadata(host: String, force: Boolean = false): Map<String, RepeaterMetadata> = emptyMap()
    suspend fun allNodes(host: String): List<MeshNode>
    /** The analyzer's latest packets (no region), for Explore's search and dashboard. */
    suspend fun recentPackets(host: String, limit: Int = 1_000): List<LivePacket>
    suspend fun packetPage(host: String, size: Int, cursor: AnalyzerCursor?): AnalyzerPage<LivePacket> {
        require(cursor == null)
        return AnalyzerPage(recentPackets(host, size), null)
    }
    /** Runs [block] against saved responses only (null when not saved or older than [maxAgeMillis]). */
    /** Node Check's view of one node, or null when the analyzer has never heard it. CoreScope only. */
    suspend fun nodeCheckInput(host: String, publicKey: String): NodeCheckInput? =
        throw BeaconUnsupportedException(BackendCapability.NODE_CHECK)
    /** Nodes whose name or key matches, for Node Check's lookup. CoreScope only. */
    suspend fun searchNodes(host: String, query: String): List<MeshNode> =
        throw BeaconUnsupportedException(BackendCapability.NODE_CHECK)
    suspend fun <T> saved(maxAgeMillis: Long, block: suspend BrowseRepository.() -> T): Cached<T>? = null
}

fun channelsUrl(selection: AnalyzerSelection): HttpUrl = endpoint(selection.host, "api", "channels").newBuilder()
    .apply { selection.region?.let { addQueryParameter("region", it) } }.build()

/** Channel identifiers such as `#test` are encoded as one path segment. */
fun channelMessagesUrl(host: String, hash: String, offset: Int = 0): HttpUrl = endpoint(host, "api", "channels", hash, "messages")
    .let { url -> if (offset == 0) url else url.newBuilder().addQueryParameter("limit", "100").addQueryParameter("offset", offset.toString()).build() }

/** CoreScope filters payload type with `type`; it ignores the `payloadType` spelling. */
fun channelPacketsUrl(selection: AnalyzerSelection): HttpUrl = endpoint(selection.host, "api", "packets").newBuilder()
    .addQueryParameter("limit", "1000").addQueryParameter("type", "5")
    .apply { selection.region?.let { addQueryParameter("region", it) } }.build()

fun observerAnalyticsUrl(host: String, id: String): HttpUrl = endpoint(host, "api", "observers", id, "analytics")

/** `section` is `health`, `paths` or `reach`; each is independently optional on older analyzers. */
fun nodeSectionUrl(host: String, publicKey: String, section: String): HttpUrl = endpoint(host, "api", "nodes", publicKey, section)

fun packetDetailUrl(host: String, hash: String): HttpUrl = endpoint(host, "api", "packets", hash)

fun nodeAnalyticsUrl(host: String, publicKey: String, days: Int): HttpUrl =
    nodeSectionUrl(host, publicKey, "analytics").newBuilder().addQueryParameter("days", days.toString()).build()

/**
 * Channel reads are never saved to disk: as on iOS they change quickly and are only kept
 * briefly in memory. [ephemeral] is their source; in a restore it is the saved-only source,
 * so channels simply come back empty.
 */
class HttpBrowseRepository(private val client: BodySource, private val ephemeral: BodySource = client,
    private val cache: ResponseCache? = null,
    private val channelRequestClock: () -> Long = { System.nanoTime() / 1_000_000 }) : BrowseRepository {
    constructor(client: OkHttpClient, cache: ResponseCache? = null) : this(client.saving(cache), client.saving(null), cache)

    private data class RepeaterCatalogAttempt(
        val url: HttpUrl,
        val snapshot: Cached<Map<String, RepeaterMetadata>>?,
        val attemptedAt: Long,
    )

    private val repeaterMutex = Mutex()
    private var repeaterAttempt: RepeaterCatalogAttempt? = null

    override suspend fun repeaterIsUnclaimed(host: String, publicKey: String): Boolean {
        val url = endpoint(host, "api", "repeaters", publicKey, "info")
        return try {
            val info = protocolJson.parseToJsonElement(ephemeral.read(url)).jsonObject
            val key = info["pubkey"] as? JsonPrimitive
            key?.isString == true && key.content.equals(publicKey, ignoreCase = true) &&
                (info["claimers"] as? JsonArray)?.isEmpty() == true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun repeaterMetadata(host: String, force: Boolean): Map<String, RepeaterMetadata> =
        repeaterMutex.withLock {
            val url = endpoint(normalizeHost(host), "api", "repeaters", "info")
            val now = System.currentTimeMillis()
            val attempt = repeaterAttempt?.takeIf { it.url == url }
            val previous = attempt?.snapshot?.takeIf { now - it.savedAt in 0..ResponseCache.STALE_LIFETIME }
                ?: cache?.restore(ResponseCache.STALE_LIFETIME) { source -> parseRepeaterCatalog(source.read(url)) }
            val lastAttempt = attempt?.attemptedAt ?: previous?.savedAt
            if (!force && lastAttempt != null &&
                now - lastAttempt in 0 until FieldRequestBudget.AUTOMATIC_CATALOG_REFRESH_INTERVAL_MILLIS
            ) return@withLock previous?.value.orEmpty()

            val snapshot = try {
                val response = ephemeral.read(url)
                // An old CoreScope server can return the HTML application for an unknown route.
                val body = if (response.trimStart().startsWith("<")) EMPTY_REPEATER_CATALOG else response
                val catalog = parseRepeaterCatalog(body)
                cache?.write(url, body)
                Cached(catalog, now)
            } catch (error: CancellationException) {
                throw error
            } catch (error: HttpFailure) {
                if (error.status == 404) {
                    cache?.write(url, EMPTY_REPEATER_CATALOG)
                    Cached(emptyMap(), now)
                } else previous
            } catch (_: Exception) {
                previous
            }
            repeaterAttempt = RepeaterCatalogAttempt(url, snapshot, now)
            snapshot?.value.orEmpty()
        }

    private fun parseRepeaterCatalog(body: String) =
        decodeRepeaterCatalog(protocolJson.parseToJsonElement(body).jsonObject)

    override suspend fun <T> saved(maxAgeMillis: Long, block: suspend BrowseRepository.() -> T): Cached<T>? =
        cache?.restore(maxAgeMillis) { HttpBrowseRepository(it).block() }

    override suspend fun channels(selection: AnalyzerSelection) =
        protocolJson.decodeFromString<ChannelsResponse>(ephemeral.read(channelsUrl(selection))).channels

    override suspend fun channelMessages(host: String, hash: String, offset: Int) =
        readChannelMessages(channelMessagesUrl(host, hash, offset))

    private val previewLoads = RequestFlights<HttpUrl, Cached<ChannelMessagesResponse>>(finishWhenCallerLeaves = true)
    private val previewPages = linkedMapOf<HttpUrl, Cached<ChannelMessagesResponse>>()

    override suspend fun cachedChannelPreview(host: String, hash: String): Cached<ChannelMessagesResponse>? {
        val key = channelMessagesUrl(host, hash)
        return previewLoads.existing(key) ?: synchronized(previewPages) {
            previewPages[key]?.takeIf { System.currentTimeMillis() - it.savedAt < 30_000 }
        }
    }

    override suspend fun regionalChannelPreviewMessages(host: String, hash: String): ChannelMessagesResponse {
        val key = channelMessagesUrl(host, hash)
        return previewLoads.load(key) {
            val page = Cached(newestChannelMessages(host, hash, 500), System.currentTimeMillis())
            synchronized(previewPages) {
                previewPages.remove(key)
                previewPages[key] = page
                if (previewPages.size > 32) previewPages.remove(previewPages.keys.first())
            }
            page
        }.value
    }

    override suspend fun liveChannelMessages(host: String, hash: String) =
        newestChannelMessages(host, hash, 50)

    private suspend fun newestChannelMessages(host: String, hash: String, limit: Int): ChannelMessagesResponse {
        val url = channelMessagesUrl(host, hash).newBuilder()
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("offset", "0")
            .build()
        return readChannelMessages(url)
    }

    private val channelRequestMutex = Mutex()
    private val channelRequests = mutableMapOf<HttpUrl, Long>()

    private suspend fun readChannelMessages(url: HttpUrl): ChannelMessagesResponse {
        // Use the endpoint without paging parameters so the preview and conversation share a slot.
        val key = url.newBuilder().query(null).build()
        while (true) {
            val wait = channelRequestMutex.withLock {
                val now = channelRequestClock()
                val remaining = channelRequests[key]?.let { it + 1_000 - now } ?: 0L
                if (remaining <= 0) channelRequests[key] = now
                remaining
            }
            if (wait <= 0) break
            delay(wait)
        }
        return protocolJson.decodeFromString(ephemeral.read(url))
    }

    override suspend fun channelPackets(selection: AnalyzerSelection) = parseChannelPackets(ephemeral.read(channelPacketsUrl(selection)))

    override suspend fun observers(host: String) =
        protocolJson.decodeFromString<ObserversResponse>(client.read(endpoint(host, "api", "observers"))).observers

    override suspend fun observerAnalytics(host: String, id: String) =
        protocolJson.decodeFromString<ObserverAnalytics>(client.read(observerAnalyticsUrl(host, id)))

    override suspend fun nodeHealth(host: String, publicKey: String) =
        protocolJson.decodeFromString<NodeHealth>(client.read(nodeSectionUrl(host, publicKey, "health")))
    override suspend fun nodePaths(host: String, publicKey: String) =
        protocolJson.decodeFromString<NodePaths>(client.read(nodeSectionUrl(host, publicKey, "paths")))
    override suspend fun nodeReach(host: String, publicKey: String) =
        protocolJson.decodeFromString<NodeReach>(client.read(nodeSectionUrl(host, publicKey, "reach")))
    override suspend fun allNodes(host: String) = protocolJson.decodeFromString<NodesResponse>(
        client.read(endpoint(host, "api", "nodes").newBuilder().addQueryParameter("limit", "5000").build())).nodes.distinctBy { it.publicKey }
    override suspend fun recentPackets(host: String, limit: Int): List<LivePacket> =
        collectAnalyzerPages(limit, identity = { it.hash.ifBlank { "id:" + it.id } }) { cursor, size -> packetPage(host, size, cursor) }

    override suspend fun packetPage(host: String, size: Int, cursor: AnalyzerCursor?): AnalyzerPage<LivePacket> =
        coreScopePacketPage(client, endpoint(host, "api", "packets"), size, cursor)
    override suspend fun packetDetail(host: String, hash: String) =
        protocolJson.decodeFromString<PacketDetail>(client.read(packetDetailUrl(host, hash)))
    override suspend fun nodeAnalytics(host: String, publicKey: String, days: Int) =
        protocolJson.decodeFromString<NodeAnalytics>(client.read(nodeAnalyticsUrl(host, publicKey, days)))

    // Node Check reads are never saved: a check should always reflect what the analyzer hears now.
    override suspend fun nodeCheckInput(host: String, publicKey: String): NodeCheckInput? = kotlinx.coroutines.coroutineScope {
        val observers = async { runCatching { observers(host) }.getOrNull().orEmpty() }
        val detailBody = try {
            ephemeral.read(endpoint(host, "api", "nodes", publicKey))
        } catch (e: HttpFailure) {
            observers.cancel()
            if (e.status == 404) return@coroutineScope null
            if (e.status == 409) throw NodeCheckAmbiguousKeyException()
            throw e
        }
        val regions = observers.await().mapNotNull { observer -> observer.iata?.takeIf(String::isNotBlank)?.let { observer.id to it } }.toMap()
        val (node, adverts) = parseNodeCheckDetail(detailBody, regions)
        // A key prefix resolves to the full key; health and clock need the full one.
        val health = async { runCatching { parseNodeCheckHealth(ephemeral.read(nodeSectionUrl(host, node.publicKey, "health"))) }.getOrNull() }
        val clock = async { runCatching { parseNodeCheckClock(ephemeral.read(nodeSectionUrl(host, node.publicKey, "clock-skew"))) }.getOrNull() }
        val healthValue = health.await()
        NodeCheckInput(node, adverts, healthValue?.first.orEmpty(), healthValue?.second, clock.await(), regions)
    }

    override suspend fun searchNodes(host: String, query: String): List<MeshNode> = protocolJson.decodeFromString<NodeSearchResponse>(
        ephemeral.read(endpoint(host, "api", "nodes", "search").newBuilder().addQueryParameter("q", query).build())).nodes
}

/** `/api/nodes/search` lists nodes without a total. */
private const val EMPTY_REPEATER_CATALOG = """{"repeaters":[]}"""

@Serializable private data class NodeSearchResponse(val nodes: List<MeshNode> = emptyList())

class NodeCheckAmbiguousKeyException : IllegalStateException("More than one node starts with that key. Enter more of it.")

/** Malformed or non-channel packets are skipped rather than failing the whole response. */
fun parseChannelPackets(body: String): List<ChannelPacket> {
    val root = protocolJson.parseToJsonElement(body).jsonObject
    return (root["packets"] as? JsonArray).orEmpty().mapNotNull { element ->
        runCatching {
            val packet = element.jsonObject
            val decoded = when (val value = packet["decoded_json"]) {
                is JsonObject -> value
                is JsonPrimitive -> value.contentOrNull?.let { protocolJson.parseToJsonElement(it) as? JsonObject }
                else -> null
            } ?: return@runCatching null
            val payload = parseGroupPayload(decoded) ?: return@runCatching null
            ChannelPacket(
                id = packet["id"]?.jsonPrimitive?.longOrNull ?: return@runCatching null,
                hash = packet.text("hash").orEmpty(),
                firstSeen = packet.text("first_seen") ?: packet.text("timestamp"),
                observationCount = packet["observation_count"]?.jsonPrimitive?.intOrNull ?: 1,
                observerName = packet.text("observer_name"),
                snr = packet["snr"]?.jsonPrimitive?.doubleOrNull,
                payload = payload,
            )
        }.getOrNull()
    }
}

fun parseGroupPayload(decoded: JsonObject): GroupPayload? {
    val type = decoded.text("type")?.takeIf { it == "CHAN" || it == "GRP_TXT" } ?: return null
    val hash = (decoded["channelHash"] as? JsonPrimitive)?.let { value ->
        value.intOrNull ?: value.contentOrNull?.let { it.toIntOrNull() ?: it.toIntOrNull(16) }
    }
    return GroupPayload(type, decoded.text("channel"), hash, decoded.text("mac"), decoded.text("encryptedData"),
        decoded.text("sender"), decoded.text("text"), (decoded["path_len"] as? JsonPrimitive)?.intOrNull)
}

private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
