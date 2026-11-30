package org.nodescope.android.feature.map

import android.view.Choreographer
import kotlinx.coroutines.suspendCancellableCoroutine
import org.nodescope.android.core.model.Coordinate
import org.nodescope.android.core.model.LivePacket
import org.nodescope.android.core.model.MeshNode
import org.nodescope.android.core.model.MeshObserver
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/*
 * The map screen's view of whichever engine draws the map (MapLibre with CARTO today; the
 * Google Maps SDK is planned as an option). Everything here is engine-neutral: the screen keeps
 * the data, filters, selection, replay state and timing, and hands engines only what to draw.
 */

/** A marker to draw: a node (tappable, with a label) or an observer endpoint of a live route. */
internal data class MapMarker(val coordinate: Coordinate, val role: String, val publicKey: String? = null, val name: String? = null,
    /** For a replay's observer: the role of a node at its site, drawn as a ring around it (iOS). */
    val ringRole: String? = null,
    /** A replay's node or observer outside the selected region, drawn faded (iOS). */
    val dimmed: Boolean = false,
    /** A live route's node: white, ringed in the route's colour while a packet crosses it (iOS). */
    val routeColor: String? = null) {
    /** Identifies a temporary route marker, so a node on several routes is drawn once. */
    val anchorId: String get() = publicKey?.let { "node:$it" } ?: "observer:${coordinate.latitude},${coordinate.longitude}"
}

/** Node markers, at their [positions] when spread apart (co-located nodes), else their own. */
internal fun nodeMarkers(nodes: List<MeshNode>, positions: Map<String, Coordinate> = emptyMap()): List<MapMarker> = nodes.mapNotNull { node ->
    (positions[node.publicKey] ?: node.coordinate)?.let { MapMarker(it, node.role, node.publicKey, node.displayName) }
}

/** Endpoints stay visible while the grouped node markers continue their normal layout. */
internal fun routeAnchors(packet: LivePacket, nodes: List<MeshNode>, observers: List<MeshObserver>,
    lookup: Map<String, MeshNode> = nodeLookup(nodes)): List<MapMarker> {
    val resolved = resolvedRouteNodes(packet, nodes, lookup).filterNotNull().distinctBy { it.publicKey }
    val nodeCoordinates = resolved.mapNotNull { it.coordinate }.toSet()
    val endpoints = packetRoute(packet, nodes, observers, lookup).flatten().distinct().filterNot { it in nodeCoordinates }
        .map { MapMarker(it, "observer") }
    return nodeMarkers(resolved) + endpoints
}

/** A camera move, described without any engine's types. */
internal sealed interface CameraMove {
    data class Center(val coordinate: Coordinate, val zoom: Double) : CameraMove
    /** Fit [bounds] inside the map, kept clear of [insets] (pixels). */
    data class Fit(val bounds: CameraTarget.Bounds, val insets: FramingInsets) : CameraMove
    data object ZoomIn : CameraMove
    data object ZoomOut : CameraMove
}

/** Camera position as saved across configuration changes: latitude, longitude, zoom, bearing, tilt. */
internal typealias SavedCamera = List<Double>

/** Everything the map screen needs from an engine, whichever one draws the map. */
internal interface MapEngineState {
    /** Camera control once the map is ready (null before). */
    val camera: MapCamera?
    /** Drawing once the base map has loaded (null while it loads). */
    val overlays: MapOverlays?
    val failed: Boolean
    /** Why the base map failed to load, when the engine knows. */
    val failure: MapLoadError? get() = null
    val loading: Boolean
    /** The engine's logo, relative to the map, when it can be found (the node count sits above it). */
    val logoFrame: android.graphics.Rect?
}

/**
 * Camera control, available once an engine's map is ready. Screen positions are in pixels.
 * Zoom levels are always MapLibre's (512-pixel tiles); engines with another scale convert.
 */
internal interface MapCamera {
    val zoom: Double
    val width: Int
    val height: Int
    fun visibleBounds(): CameraTarget.Bounds
    fun toScreen(point: Coordinate): Pair<Float, Float>
    /** The zoom that [bounds] would be fitted at inside [insets], if it can be fitted. */
    fun fittedZoom(bounds: CameraTarget.Bounds, insets: FramingInsets): Double?
    fun jump(move: CameraMove)
    /** Animates over [durationMs], or the engine's default duration when null. */
    fun animate(move: CameraMove, durationMs: Int? = null)
    /** Animates and suspends until the move finishes or is interrupted. */
    suspend fun animateAndWait(move: CameraMove, durationMs: Int)
    /** Suspends until the map has finished loading and drawing what is on screen. */
    suspend fun awaitIdle()
}

/** Drawing on top of the base map, available once the base map has loaded. */
internal interface MapOverlays {
    /** The node markers; [grouped] ones may cluster, others (a route-only replay) never do. */
    fun setNodes(nodes: List<MapMarker>, grouped: Boolean)
    fun setNodeLabelsVisible(visible: Boolean)
    /** A replay's observer names: only once zoomed in to about a city, where they don't crowd (iOS). */
    fun setObserverLabelsVisible(visible: Boolean) {}
    /** Temporary markers for the nodes and observers of the routes on screen. */
    fun setRouteAnchors(markers: List<MapMarker>)
    /** One animation frame of live or replayed routes. */
    fun setRouteFrame(frame: RouteFrame)
    fun setUserLocation(point: Coordinate?)
    /** The debug map lab's sample route and its moving packet. */
    fun setRegionBorders(polygons: List<List<List<Coordinate>>>) {}
    fun setSampleRoute(route: List<Coordinate>)
    fun setSamplePacket(point: Coordinate?)
    /** Labelled place pins (Link Profile endpoints), drawn above everything and never tappable as nodes. */
    fun setPins(pins: List<MapPin>) {}
    /** A planned link (Link Profile), each stretch in its own colour with round ends. */
    fun setLinkPath(stretches: List<PathStretch>) {}
}

/**
 * One stretch of a planned link, drawn with round ends over a wider [casing]; [color] and [casing]
 * are ARGB, widths in dp. Every casing is drawn before any line, so the edge never cuts a line.
 */
internal data class PathStretch(val points: List<Coordinate>, val color: Int, val casing: Int,
    val width: Float = 4f, val casingWidth: Float = 7f)

/** ARGB as the "#RRGGBB" string MapLibre expressions take. */
internal fun Int.hexColor(): String = String.format(java.util.Locale.ROOT, "#%06X", this and 0xFFFFFF)

/** A dropped pin, styled apart from node markers so a chosen place never reads as a node. */
internal data class MapPin(val coordinate: Coordinate, val kind: Kind, val name: String) {
    enum class Kind { POINT_A, POINT_B, TENTATIVE,
        /** Estimated Coverage: the transmitter, then known nodes by their predicted margin band (iOS tints). */
        TRANSMITTER, COVERAGE_STRONG, COVERAGE_LIMITED, COVERAGE_BELOW, COVERAGE_PENDING, COVERAGE_UNKNOWN }
}

/** iOS Marker tints: A blue, B orange (brighter on dark maps), a tentative choice grey. */
internal fun MapPin.Kind.color(dark: Boolean): Int = when (this) {
    MapPin.Kind.POINT_A -> if (dark) 0xFF0A84FF.toInt() else 0xFF007AFF.toInt()
    MapPin.Kind.POINT_B -> if (dark) 0xFFFF9F0A.toInt() else 0xFFFF9500.toInt()
    MapPin.Kind.TENTATIVE -> 0xFF8E8E93.toInt()
    MapPin.Kind.TRANSMITTER -> if (dark) 0xFFBF5AF2.toInt() else 0xFFAF52DE.toInt()
    MapPin.Kind.COVERAGE_STRONG -> if (dark) 0xFF30D158.toInt() else 0xFF34C759.toInt()
    MapPin.Kind.COVERAGE_LIMITED -> if (dark) 0xFFFF9F0A.toInt() else 0xFFFF9500.toInt()
    MapPin.Kind.COVERAGE_BELOW -> if (dark) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
    MapPin.Kind.COVERAGE_PENDING -> 0xFF299EFF.toInt()
    MapPin.Kind.COVERAGE_UNKNOWN -> 0xFF8E8E93.toInt()
}

internal val MapPin.Kind.glyph: String? get() = when (this) {
    MapPin.Kind.POINT_A -> "A"
    MapPin.Kind.POINT_B -> "B"
    MapPin.Kind.TENTATIVE -> null
    MapPin.Kind.TRANSMITTER -> "T"
    else -> null
}

/** A teardrop pin with a white ring and a glyph (or dot), its tip at the bottom centre. */
internal fun pinBitmap(fill: Int, glyph: String?, density: Float): android.graphics.Bitmap {
    val width = 30f * density
    val height = 40f * density
    val radius = width / 2f - 2f * density
    val center = width / 2f
    val bitmap = android.graphics.Bitmap.createBitmap(width.toInt(), height.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val shape = android.graphics.Path().apply {
        addCircle(center, center, radius, android.graphics.Path.Direction.CW)
        moveTo(center - radius * 0.62f, center + radius * 0.78f)
        lineTo(center, height - 1.5f * density)
        lineTo(center + radius * 0.62f, center + radius * 0.78f)
        close()
    }
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    canvas.drawPath(shape, paint.apply { color = fill; style = android.graphics.Paint.Style.FILL })
    canvas.drawPath(shape, paint.apply { color = android.graphics.Color.WHITE; style = android.graphics.Paint.Style.STROKE; strokeWidth = 2f * density })
    paint.style = android.graphics.Paint.Style.FILL
    if (glyph == null) canvas.drawCircle(center, center, radius * 0.32f, paint)
    else {
        paint.textSize = 15f * density
        paint.typeface = android.graphics.Typeface.DEFAULT_BOLD
        paint.textAlign = android.graphics.Paint.Align.CENTER
        canvas.drawText(glyph, center, center - (paint.descent() + paint.ascent()) / 2f, paint)
    }
    return bitmap
}

/**
 * What a tap on the map touched, nearest first. The screen decides what the tap does: a node
 * right under the finger wins over a route under it, and a group expands only when no node is near.
 */
internal class MapTap(
    val nodeKey: String?,
    /** Whether that node is right under the finger rather than just near it. */
    val nodeUnderFinger: Boolean,
    val expandGroup: (() -> Unit)?,
    /** Keys of the drawn routes under the finger (looked up only when needed). */
    val routeKeys: () -> List<String>,
    /** Where on the map the finger landed, for screens that pick a place (not set for marker taps). */
    val coordinate: Coordinate? = null,
)

/** iOS parity: names appear only when the view is close (≤ 0.08° tall) and shows at most 60 nodes. */
internal fun showsNodeLabels(latitudeSpan: Double, visibleNodes: Int) = latitudeSpan <= 0.08 && visibleNodes <= 60

internal fun nodeLabelsVisible(bounds: CameraTarget.Bounds, nodes: List<MeshNode>): Boolean {
    val span = bounds.north - bounds.south
    val visible = if (span > 0.08) Int.MAX_VALUE else nodes.count { node -> node.coordinate?.let(bounds::contains) == true }
    return showsNodeLabels(span, visible)
}

/** The smallest bounds holding every point (which must not be empty). */
internal fun boundsOf(points: List<Coordinate>) = CameraTarget.Bounds(points.maxOf { it.latitude }, points.maxOf { it.longitude },
    points.minOf { it.latitude }, points.minOf { it.longitude })

internal val CameraTarget.Bounds.center get() = Coordinate((north + south) / 2, (east + west) / 2)

/**
 * Calls [frame] from the display's own frame callbacks, with each frame's vsync time in
 * nanoseconds, until it returns false. Drawing inside the callback, timed by vsync, moves things
 * by even steps; resuming a coroutine per frame instead added a variable delay and sometimes
 * slipped an update into the next frame, which made moving routes twitch. It also leaves
 * Compose's UI clock idle.
 */
internal suspend fun runMapFrames(frame: (vsyncNanos: Long) -> Boolean) = suspendCancellableCoroutine<Unit> { continuation ->
    val choreographer = Choreographer.getInstance()
    val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!continuation.isActive) return
            val more = try { frame(frameTimeNanos) } catch (error: Throwable) { continuation.resumeWith(Result.failure(error)); return }
            if (more) choreographer.postFrameCallback(this) else continuation.resume(Unit)
        }
    }
    choreographer.postFrameCallback(callback)
    continuation.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
}

/** Web Mercator in MapLibre's zoom scale: the world is 512 × 2^zoom dp wide. x and y run 0…1. */
internal object Mercator {
    private const val MAX_LATITUDE = 85.05112878
    fun x(longitude: Double) = (longitude + 180) / 360
    fun y(latitude: Double): Double {
        val radians = Math.toRadians(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE))
        return (1 - ln(tan(PI / 4 + radians / 2)) / PI) / 2
    }
    fun longitude(x: Double) = x * 360 - 180
    fun latitude(y: Double) = Math.toDegrees(atan(sinh(PI * (1 - 2 * y))))
    fun worldPixels(zoom: Double, density: Float) = 512.0 * 2.0.pow(zoom) * density
    /** [point] moved by a screen offset in pixels (+y is south) at [zoom]. */
    fun offset(point: Coordinate, zoom: Double, dx: Double, dy: Double, density: Float): Coordinate {
        val world = worldPixels(zoom, density)
        return Coordinate(latitude(y(point.latitude) + dy / world), longitude(x(point.longitude) + dx / world))
    }
}

/**
 * The camera that fits [bounds] inside a [width] × [height] pixel map, clear of [insets]: the
 * centre of the whole map and the zoom (MapLibre scale), as MapLibre's own bounds fitting does.
 */
internal fun fitCamera(bounds: CameraTarget.Bounds, width: Int, height: Int, insets: FramingInsets, density: Float, maxZoom: Double = 21.0): CameraMove.Center {
    val west = Mercator.x(bounds.west); val east = Mercator.x(bounds.east)
    val north = Mercator.y(bounds.north); val south = Mercator.y(bounds.south)
    val clearWidth = (width - insets.left - insets.right).coerceAtLeast(1)
    val clearHeight = (height - insets.top - insets.bottom).coerceAtLeast(1)
    val base = Mercator.worldPixels(0.0, density)
    val zoomX = if (east > west) log2(clearWidth / ((east - west) * base)) else maxZoom
    val zoomY = if (south > north) log2(clearHeight / ((south - north) * base)) else maxZoom
    val zoom = minOf(zoomX, zoomY, maxZoom).coerceAtLeast(0.0)
    // The bounds' centre sits in the middle of the clear area, off the map's centre by half the inset difference.
    val world = Mercator.worldPixels(zoom, density)
    val x = (west + east) / 2 - (insets.left - insets.right) / 2.0 / world
    val y = (north + south) / 2 - (insets.top - insets.bottom) / 2.0 / world
    return CameraMove.Center(Coordinate(Mercator.latitude(y), Mercator.longitude(x)), zoom)
}

/** A named section in system traces (Perfetto), costing nothing when no trace is recording. */
internal inline fun <T> traced(name: String, block: () -> T): T {
    android.os.Trace.beginSection(name)
    try { return block() } finally { android.os.Trace.endSection() }
}

/**
 * Why the base map failed to load, from the map engine's error message, in terms a user can pass
 * on: a refusal (key or app identity), a server problem, a network that can't reach the map
 * server (offline, VPN, Private DNS or ad blocking), a timeout or a failed secure connection.
 */
internal sealed interface MapLoadError {
    data class Refused(val status: Int) : MapLoadError
    data class ServerProblem(val status: Int) : MapLoadError
    data class Http(val status: Int) : MapLoadError
    data object Unreachable : MapLoadError
    data object TimedOut : MapLoadError
    data object SecureConnection : MapLoadError
    data class Other(val message: String) : MapLoadError
}

internal fun mapLoadError(message: String?): MapLoadError {
    val text = message.orEmpty().trim()
    Regex("""HTTP status code (\d{3})""").find(text)?.groupValues?.get(1)?.toInt()?.let { status ->
        return when (status) {
            401, 403 -> MapLoadError.Refused(status)
            in 500..599 -> MapLoadError.ServerProblem(status)
            else -> MapLoadError.Http(status)
        }
    }
    val lower = text.lowercase()
    return when {
        listOf("ssl", "certificate", "handshake", "trust anchor").any { it in lower } -> MapLoadError.SecureConnection
        listOf("timeout", "timed out").any { it in lower } -> MapLoadError.TimedOut
        listOf("unable to resolve host", "unknownhost", "no address associated", "connect", "network is unreachable", "no route to host")
            .any { it in lower } -> MapLoadError.Unreachable
        else -> MapLoadError.Other(text.take(120).ifBlank { "unknown error" })
    }
}

/** A base map that fails to load is tried again after these delays before the error is shown. */
internal val MAP_RETRY_DELAYS_MS = listOf(1_500L, 4_000L)

/** Node role colours shared by the map engines (ARGB). */
internal val MARKER_ROLE_COLORS = mapOf("repeater" to 0xFFFFAA44.toInt(), "room" to 0xFF299EFF.toInt(),
    "companion" to 0xFF45C99D.toInt(), "sensor" to 0xFFB18AFF.toInt())

/** Size of a replay observer marker's bitmap, in dp (the disc is 15 dp, its ring 18 dp). */
internal const val OBSERVER_MARKER_DP = 22f

/**
 * A replay's observer (iOS `ReplayReceiverMarker`): a green disc with a white antenna and white
 * edge, ringed in [ringColor] when a node shares the site (the marker is drawn over that node).
 */
internal fun observerMarkerBitmap(ringColor: Int?, density: Float): android.graphics.Bitmap {
    val size = OBSERVER_MARKER_DP * density
    val bitmap = android.graphics.Bitmap.createBitmap(size.toInt(), size.toInt(), android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    val c = size / 2f
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    paint.color = 0xFF3DC77A.toInt()
    canvas.drawCircle(c, c, 7.5f * density, paint)
    paint.style = android.graphics.Paint.Style.STROKE
    paint.strokeWidth = 1.2f * density; paint.color = 0xE6FFFFFF.toInt()
    canvas.drawCircle(c, c, 7.5f * density - 0.6f * density, paint)
    if (ringColor != null) {
        paint.strokeWidth = 2f * density; paint.color = ringColor
        canvas.drawCircle(c, c, 9.1f * density, paint)
    }
    // The antenna: a mast with a dot, and a radio wave either side.
    paint.color = android.graphics.Color.WHITE; paint.strokeWidth = 1.1f * density; paint.strokeCap = android.graphics.Paint.Cap.ROUND
    canvas.drawLine(c, c - 0.5f * density, c, c + 3.5f * density, paint)
    paint.style = android.graphics.Paint.Style.FILL
    canvas.drawCircle(c, c - 1.2f * density, 1.1f * density, paint)
    paint.style = android.graphics.Paint.Style.STROKE
    val wave = android.graphics.RectF(c - 3.6f * density, c - 4.8f * density, c + 3.6f * density, c + 2.4f * density)
    canvas.drawArc(wave, 140f, 80f, false, paint)
    canvas.drawArc(wave, -40f, 80f, false, paint)
    return bitmap
}
