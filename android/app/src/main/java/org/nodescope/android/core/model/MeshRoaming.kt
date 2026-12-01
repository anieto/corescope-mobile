package org.nodescope.android.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.*

@Serializable
data class RoamingArea(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Double? = null,
    val subdivision: String? = null,
) {
    val viewport get() = RegionCoordinate(latitude, longitude, radiusMeters?.div(1_000) ?: 75.0)
}

@Serializable data class RoamingStay(
    val area: RoamingArea, val firstPromptAt: Long, val reminded: Boolean = false, val tried: Boolean = false,
)
@Serializable data class RoamingTravel(
    val enabled: Boolean = false, val home: RoamingArea? = null, val stay: RoamingStay? = null,
)
data class RoamingFix(val coordinate: Coordinate, val accuracy: Double)
data class RoamingSuggestion(val area: RoamingArea, val sources: List<AnalyzerSource>)

class RoamingBoundaries(raw: String) {
    private val states = Json.decodeFromString<Map<String, List<List<List<List<Double>>>>>>(raw)
    fun reference(code: String): Coordinate? = states[code]?.firstOrNull()?.firstOrNull()?.firstOrNull()
        ?.let { Coordinate.valid(it.getOrNull(1), it.getOrNull(0)) }

    /** Signed distance to the nearest simplified Census boundary. */
    fun clearance(code: String, fix: Coordinate): Double? {
        val polygons = states[code] ?: return null
        val latitudeScale = 111_195.0
        val longitudeScale = latitudeScale * cos(fix.latitude * PI / 180)
        var distance = Double.POSITIVE_INFINITY
        var inside = false
        for (polygon in polygons) {
            val reference = polygon.first().first().first()
            val longitude = wrap(fix.longitude - reference)
            var insidePolygon = false
            for (ring in polygon) for ((a, b) in ring.zipWithNext()) {
                val ax = (wrap(a[0] - reference) - longitude) * longitudeScale
                val bx = (wrap(b[0] - reference) - longitude) * longitudeScale
                val ay = (a[1] - fix.latitude) * latitudeScale
                val by = (b[1] - fix.latitude) * latitudeScale
                val dx = bx - ax
                val dy = by - ay
                val length = dx * dx + dy * dy
                if (length > 0) {
                    val fraction = (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
                    distance = min(distance, hypot(ax + dx * fraction, ay + dy * fraction))
                }
                if ((ay > 0) != (by > 0) && ax - ay * dx / dy > 0) insidePolygon = !insidePolygon
            }
            inside = inside || insidePolygon
        }
        return if (inside) distance else -distance
    }

    private fun wrap(delta: Double) = when {
        delta > 180 -> delta - 360
        delta < -180 -> delta + 360
        else -> delta
    }
}

class MeshRoaming(private val boundaries: RoamingBoundaries) {
    data class Result(val travel: RoamingTravel, val suggestion: RoamingSuggestion? = null)
    private data class Match(val area: RoamingArea, val source: AnalyzerSource, val subdivision: String?, val metro: String?)

    fun approximateHome(fix: RoamingFix, label: String): RoamingArea? {
        if (fix.accuracy !in 0.0..25_000.0) return null
        return RoamingArea("current-location", label, round(fix.coordinate.latitude * 10) / 10,
            round(fix.coordinate.longitude * 10) / 10, 55_000 + fix.accuracy)
    }

    fun homeOptions(sources: List<AnalyzerSource>): List<RoamingArea> =
        sources.flatMap { source -> source.serviceAreas.orEmpty().flatMap { area ->
            listOfNotNull(statewide(area, source)) + area.metros.mapNotNull { metro ->
                metroArea(area, metro, 45_000.0)?.copy(name = "${metro.name}, ${area.subdivisionName ?: area.country}")
            }
        } }.distinctBy { it.id }.sortedBy { it.name.lowercase() }

    fun evaluate(
        travel: RoamingTravel, location: RoamingFix, homeHost: String, sources: List<AnalyzerSource>,
        visiting: Boolean, showingSuggestion: Boolean, now: Long,
    ): Result {
        val home = travel.home ?: return Result(travel)
        if (!travel.enabled || location.accuracy !in 0.0..25_000.0) return Result(travel)
        val rounded = Coordinate(round(location.coordinate.latitude * 50) / 50, round(location.coordinate.longitude * 50) / 50)
        val fix = RoamingFix(rounded, location.accuracy + distance(rounded, location.coordinate))
        val stay = travel.stay?.takeUnless { contains(home, fix) || outside(it.area, fix, 25_000.0) }
        val current = travel.copy(stay = stay)
        if (!outside(home, fix)) return Result(current)
        if (stay != null) {
            if (!contains(stay.area, fix)) return Result(current)
            if (visiting) return Result(current.copy(stay = stay.copy(tried = true)))
            if (showingSuggestion || stay.tried || stay.reminded || now - stay.firstPromptAt < 4 * 24 * 60 * 60_000L) {
                return Result(current)
            }
        }

        val homeSource = sources.firstOrNull { normalized(it.host) == normalized(homeHost) }
        val matches = sources.filter { normalized(it.host) != normalized(homeHost) }.flatMap { source ->
            source.serviceAreas.orEmpty().flatMap { area ->
                area.metros.mapNotNull { metro ->
                    metroArea(area, metro, (metro.roaming?.radiusKm ?: 30.0) * 1_000)
                        ?.takeIf { contains(it, fix) }
                        ?.let { Match(it, source, area.subdivision, metro.id) }
                } + listOfNotNull(statewide(area, source)?.takeIf { contains(it, fix) }
                    ?.let { Match(it, source, area.subdivision, null) })
            }
        }
        val closest = matches.filter { stay == null || it.area.id == stay.area.id }
            .minWithOrNull(compareBy<Match> { it.metro == null }.thenBy { distance(it.area.coordinate, rounded) })
            ?: return Result(current)
        val nearby = matches.filter {
            it.area.id == closest.area.id || (it.metro == null && it.subdivision == closest.subdivision)
        }.filter { homeSource == null || !overlap(it.source, homeSource, it.subdivision, closest.metro) }
        val ranked = nearby.sortedWith(compareBy<Match> { match ->
            nearby.any { imports(match.source, it.source, match.subdivision, closest.metro) }
        }.thenBy { it.metro == null }.thenBy { match ->
            match.source.serviceAreas.orEmpty().sumOf { max(1, it.metros.size) + if (it.coversSubdivision == true) 1 else 0 }
        }.thenBy { it.source.name.lowercase() })
        val candidates = mutableListOf<AnalyzerSource>()
        for (match in ranked) {
            if (candidates.none { it.id == match.source.id || overlap(it, match.source, match.subdivision, closest.metro) }) {
                candidates += match.source
            }
        }
        if (candidates.isEmpty()) return Result(current)
        val next = stay?.copy(reminded = true) ?: RoamingStay(closest.area, now, tried = visiting)
        return Result(current.copy(stay = next), if (visiting) null else RoamingSuggestion(closest.area, candidates))
    }

    fun contains(area: RoamingArea, fix: RoamingFix): Boolean {
        val code = area.subdivision
        return if (code != null) (boundaries.clearance(code, fix.coordinate) ?: -Double.MAX_VALUE) >= fix.accuracy + 2_000
        else distance(area.coordinate, fix.coordinate) + fix.accuracy <= (area.radiusMeters ?: return false)
    }

    private fun outside(area: RoamingArea, fix: RoamingFix, margin: Double = 0.0): Boolean {
        val code = area.subdivision
        return if (code != null) -(boundaries.clearance(code, fix.coordinate) ?: return false) > fix.accuracy + margin + 2_000
        else distance(area.coordinate, fix.coordinate) - fix.accuracy > (area.radiusMeters ?: return false) + margin
    }

    private fun metroArea(area: AnalyzerServiceArea, metro: AnalyzerMetro, meters: Double): RoamingArea? {
        val center = metro.center ?: return null
        val position = Coordinate.valid(center.getOrNull(0), center.getOrNull(1)) ?: return null
        if (!meters.isFinite() || meters <= 0) return null
        return RoamingArea("${area.country}:${metro.id}", metro.name, position.latitude, position.longitude, meters)
    }

    private fun statewide(area: AnalyzerServiceArea, source: AnalyzerSource): RoamingArea? {
        val code = area.subdivision?.takeIf { area.coversSubdivision == true } ?: return null
        val reference = boundaries.reference(code) ?: return null
        val center = source.locationCoordinate ?: reference
        return RoamingArea(code, area.subdivisionName ?: code, center.latitude, center.longitude, subdivision = code)
    }

    private fun overlap(first: AnalyzerSource, second: AnalyzerSource, subdivision: String?, metro: String?) =
        imports(first, second, subdivision, metro) || imports(second, first, subdivision, metro)

    private fun imports(source: AnalyzerSource, other: AnalyzerSource, subdivision: String?, metro: String?) =
        source.feedImports.orEmpty().any { it.sourceId == other.id &&
            (it.subdivision == null || it.subdivision == subdivision) && (it.metroID == null || it.metroID == metro) }

    private val RoamingArea.coordinate get() = Coordinate(latitude, longitude)
    private fun normalized(host: String) = runCatching { org.nodescope.android.core.network.normalizeHost(host).lowercase() }
        .getOrDefault(host.trim().lowercase())
}

private fun distance(first: Coordinate, second: Coordinate): Double {
    val latitude = Math.toRadians(second.latitude - first.latitude)
    val longitude = Math.toRadians(second.longitude - first.longitude)
    val a = sin(latitude / 2).pow(2) + cos(Math.toRadians(first.latitude)) *
        cos(Math.toRadians(second.latitude)) * sin(longitude / 2).pow(2)
    return 12_742_000 * asin(sqrt(a.coerceIn(0.0, 1.0)))
}
