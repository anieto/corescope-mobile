package org.nodescope.android.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val DEFAULT_HOST = "analyzer.meshtexas.org"

@Serializable
data class AnalyzerSource(
    val id: String,
    val name: String,
    val host: String,
    val subtitle: String,
    /** The preferred source for its country. */
    val isDefault: Boolean = false,
    /** Optional community viewport for "All regions", shared with iOS (`mapCenter` is [lat, lon]). */
    val mapCenter: List<Double>? = null,
    val mapRadiusKm: Double? = null,
    /** Optional square logo, as a path inside the registry folder (`icons/<name>.png`), shared with iOS. */
    val icon: String? = null,
    /** `corescope` or `beacon`; registry v1 entries may omit it and are CoreScope. */
    val type: String? = null,
    val subtitles: Map<String, String>? = null,
    val country: String? = null,
    val location: List<Double>? = null,
    val serviceAreas: List<AnalyzerServiceArea>? = null,
    val feedImports: List<AnalyzerFeedImport>? = null,
    val iconVariants: Map<String, String>? = null,
    val iconAnimation: Map<String, Map<String, String>>? = null,
) {
    fun displaySubtitle(language: String): String =
        ContentTranslation.pick(subtitles, ContentTranslation.languages(language)) ?: subtitle

    val backendType: AnalyzerSourceType get() = AnalyzerSourceType.from(type) ?: AnalyzerSourceType.CORESCOPE
    val locationCoordinate: Coordinate? get() = location?.takeIf { it.size == 2 }
        ?.let { Coordinate.valid(it[0], it[1]) }

    val viewport: RegionCoordinate? get() = Coordinate.valid(mapCenter?.getOrNull(0), mapCenter?.getOrNull(1))
        ?.let { RegionCoordinate(it.latitude, it.longitude, mapRadiusKm ?: 250.0) }
}
@Serializable
data class AnalyzerServiceArea(
    val country: String,
    val subdivision: String? = null,
    val subdivisionName: String? = null,
    val metros: List<AnalyzerMetro> = emptyList(),
    val coversSubdivision: Boolean? = null,
)

@Serializable
data class AnalyzerMetro(
    val id: String, val name: String, val center: List<Double>? = null, val roaming: AnalyzerRoamingRadius? = null,
)
@Serializable data class AnalyzerRoamingRadius(val radiusKm: Double)
@Serializable data class AnalyzerFeedImport(val sourceId: String? = null, val subdivision: String? = null, val metroID: String? = null)

enum class AnalyzerSourceType(val raw: String) {
    CORESCOPE("corescope"), BEACON("beacon");
    val displayName: String get() = if (this == BEACON) "Beacon" else "CoreScope"
    companion object { fun from(raw: String?) = entries.firstOrNull { it.raw == raw } }
}
@Serializable
data class SourceDocument(val version: Int, val sources: List<AnalyzerSource>)

@Serializable
data class MeshNode(
    @SerialName("public_key") val publicKey: String,
    val name: String? = null,
    val role: String,
    val lat: Double? = null,
    val lon: Double? = null,
    @SerialName("last_seen") val lastSeen: String,
    @SerialName("first_seen") val firstSeen: String? = null,
    @SerialName("advert_count") val advertCount: Int? = null,
) {
    val displayName: String get() = name?.takeIf(String::isNotBlank) ?: publicKey.take(12)
    val coordinate: Coordinate? get() = Coordinate.gps(lat, lon)
}
@Serializable
data class NodesResponse(val nodes: List<MeshNode>, val total: Int)

@Serializable
data class MapDefaults(val center: List<Double>, val zoom: Double) {
    val coordinate: Coordinate? get() = Coordinate.valid(center.getOrNull(0), center.getOrNull(1))
}

data class Coordinate(val latitude: Double, val longitude: Double) {
    companion object {
        /** Analyzer GPS uses the exact (0, 0) pair for an unset position. */
        fun gps(latitude: Double?, longitude: Double?): Coordinate? =
            valid(latitude, longitude)?.takeUnless { it.latitude == 0.0 && it.longitude == 0.0 }

        fun valid(latitude: Double?, longitude: Double?): Coordinate? =
            if (latitude != null && longitude != null && latitude.isFinite() && longitude.isFinite() &&
                latitude in -90.0..90.0 && longitude in -180.0..180.0) Coordinate(latitude, longitude) else null
    }
}

data class AnalyzerSelection(val host: String, val region: String?)
data class AnalyzerSnapshot(
    val nodes: List<MeshNode>,
    val total: Int,
    val regions: Map<String, String>,
    val mapDefaults: MapDefaults?,
    val configurationIncomplete: Boolean = false,
    val regionCoordinates: Map<String, RegionCoordinate> = emptyMap(),
    /** Named groups of regions, CoreScope only; empty when the server has none. */
    val quickPicks: List<RegionQuickPick> = emptyList(),
    /**
     * How long the analyzer waits for every observer to report a packet (`/api/config/client`
     * `propagationBufferMs`), for the live map's Realistic Propagation; null when not published.
     */
    val propagationBufferMs: Long? = null,
)

@Serializable
data class RegionCoordinate(val lat: Double, val lon: Double, val radiusKm: Double? = null) {
    val coordinate: Coordinate? get() = Coordinate.valid(lat, lon)
}
@Serializable
data class RegionCoordinatesResponse(val coords: Map<String, RegionCoordinate> = emptyMap())
