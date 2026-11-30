package org.nodescope.android.feature.map

import android.graphics.RectF
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.*
import org.maplibre.android.style.layers.*
import org.maplibre.android.style.layers.PropertyFactory.*
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.*
import org.nodescope.android.core.model.Coordinate
import kotlin.coroutines.resume

private const val NODES = "nodescope-nodes"
private const val POINTS = "nodescope-points"
private const val CLUSTERS = "nodescope-clusters"
private const val NODE_LABELS = "nodescope-node-labels"
/** A route-only replay's nodes: never grouped, so no count badge is left once the replay ends. */
private const val REPLAY_NODES = "nodescope-replay-nodes"
private const val REPLAY_POINTS = "nodescope-replay-points"
private const val REPLAY_LABELS = "nodescope-replay-labels"
private const val ROUTE_NODES = "nodescope-route-nodes"
private const val ROUTE_NODE_POINTS = "nodescope-route-node-points"
private const val REGION_BORDERS = "nodescope-region-borders"
private const val ROUTE = "nodescope-route"
private const val PACKET = "nodescope-packet"
private const val USER_LOCATION = "nodescope-user-location"
private const val PINS = "nodescope-pins"
private const val LINK_PATH = "nodescope-link-path"
private val emptyFeatures get() = FeatureCollection.fromFeatures(emptyList<Feature>())

/** CARTO basemap styles, in the order of the layers menu (Standard, Light, Dark). */
private val cartoStyles = listOf("voyager", "positron", "dark-matter")

/** The MapLibre engine: a MapView drawing CARTO's vector basemaps. */
@Stable
internal class MapLibreEngine(val view: MapView) : MapEngineState {
    var map by mutableStateOf<MapLibreMap?>(null)
        private set
    internal var style by mutableStateOf<Style?>(null)
    override var failed by mutableStateOf(false)
        internal set
    override var failure by mutableStateOf<MapLoadError?>(null)
        internal set
    /** MapLibre's logo, relative to the map, so the node count can sit above it. */
    override var logoFrame by mutableStateOf<android.graphics.Rect?>(null)
        internal set
    /** Equal for the same map, so effects keyed on it restart only when the map changes. */
    override val camera: MapCamera? get() = map?.let { MapLibreCamera(it, view) }
    /** Equal for the same loaded style; a new style (or a retry) gets fresh overlays. */
    override val overlays: MapOverlays? get() = style?.let(::MapLibreOverlays)
    override val loading get() = !failed && style == null
    internal fun attach(ready: MapLibreMap) { map = ready }
}

@Composable
internal fun rememberMapLibreEngine(): MapLibreEngine {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // A MapView is destroyed with the lifecycle it was attached to, so a new lifecycle (e.g. the
    // navigation entry being replaced) gets a new MapView; a destroyed one is never reused,
    // which left the map blank and crashed MapLibre ("called after the MapView was destroyed").
    // TextureView rather than the default SurfaceView: resizing a SurfaceView map (folding or
    // unfolding a foldable, entering split screen) deadlocked the OpenGL render thread against
    // the UI thread and froze the app (MapLibre fixed this only for its Vulkan renderer).
    return remember(context, lifecycle) {
        val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
        MapLibreEngine(MapView(context, options).apply { onCreate(null) })
    }
}

/**
 * Hosts [engine]'s MapView: its lifecycle, CARTO style ([styleMode] indexes the layers menu),
 * taps and camera reports. [bottomInset] lifts the MapLibre logo above the replay controls.
 */
// Map load failures are logged with android.util.Log: Timber only arrives through MapLibre, with no
// tree planted, so it would log nothing in release builds.
@android.annotation.SuppressLint("LogNotTimber")
@Composable
internal fun MapLibreEngineHost(engine: MapLibreEngine, styleMode: Int, retry: Int, bottomInset: Int, savedCamera: SavedCamera,
    onCameraIdle: (SavedCamera) -> Unit, onTap: (MapTap) -> Boolean, modifier: Modifier = Modifier,
    onLongPress: ((MapTap) -> Unit)? = null,
    /** The user started panning or zooming (not a move the app made). */
    onGestureMove: (() -> Unit)? = null) {
    val view = engine.view
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentSavedCamera by rememberUpdatedState(savedCamera)
    val currentOnCameraIdle by rememberUpdatedState(onCameraIdle)
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnGestureMove by rememberUpdatedState(onGestureMove)
    // A style that fails to load (often a brief CARTO or network hiccup) is tried again after
    // MAP_RETRY_DELAYS_MS before the error is shown; a manual retry or another style starts over.
    val scope = rememberCoroutineScope()
    var reload by remember(engine) { mutableIntStateOf(0) }
    val autoRetries = remember(engine) { intArrayOf(0) }
    LaunchedEffect(styleMode, retry) { autoRetries[0] = 0 }
    // MapLibre draws its logo as an ImageView inside the MapView; track where it lands.
    DisposableEffect(view) {
        val listener = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> engine.logoFrame = findLogoFrame(view) }
        view.addOnLayoutChangeListener(listener)
        onDispose { view.removeOnLayoutChangeListener(listener) }
    }
    // The logo rides up with the replay controls (the node count follows it via logoFrame).
    val map = engine.map
    val logoBase = remember(map) { map?.uiSettings?.let { intArrayOf(it.logoMarginLeft, it.logoMarginTop, it.logoMarginRight, it.logoMarginBottom) } }
    LaunchedEffect(map, bottomInset) {
        val base = logoBase ?: return@LaunchedEffect
        map?.uiSettings?.setLogoMargins(base[0], base[1], base[2], base[3] + bottomInset)
    }
    DisposableEffect(view, lifecycle) {
        var alive = true
        var started = false
        var resumed = false
        fun sync() {
            val active = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (active && !started) { view.onStart(); started = true }
            if (foreground && !resumed) { view.onResume(); resumed = true }
            if (!foreground && resumed) { view.onPause(); resumed = false }
            if (!active && started) { view.onStop(); started = false }
        }
        val observer = LifecycleEventObserver { _, _ -> sync() }
        lifecycle.addObserver(observer)
        sync()
        val failure = MapView.OnDidFailLoadingMapListener { message ->
            // Only the style itself: once it has loaded, a missing tile isn't a failed map.
            if (!alive || engine.style != null) return@OnDidFailLoadingMapListener
            Log.w("NodeScope", "Map style failed to load (attempt ${autoRetries[0] + 1}): $message")
            val attempt = autoRetries[0]
            if (attempt < MAP_RETRY_DELAYS_MS.size) {
                autoRetries[0] = attempt + 1
                scope.launch { delay(MAP_RETRY_DELAYS_MS[attempt]); reload++ }
            } else {
                engine.failure = mapLoadError(message)
                engine.failed = true
            }
        }
        view.addOnDidFailLoadingMapListener(failure)
        view.getMapAsync { ready ->
            if (alive) {
                val saved = currentSavedCamera
                ready.cameraPosition = CameraPosition.Builder()
                    .target(LatLng(saved[0], saved[1])).zoom(saved[2])
                    .bearing(saved[3]).tilt(saved[4]).build()
                ready.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) currentOnGestureMove?.invoke()
                }
                ready.addOnCameraIdleListener {
                    ready.cameraPosition.let { c -> c.target?.let { currentOnCameraIdle(listOf(it.latitude, it.longitude, c.zoom, c.bearing, c.tilt)) } }
                }
                // What is under the finger, for a tap or a long press.
                fun tapAt(coordinate: LatLng): MapTap {
                    val point = ready.projection.toScreenLocation(coordinate)
                    val radius = 24 * context.resources.displayMetrics.density
                    val area = RectF(point.x-radius, point.y-radius, point.x+radius, point.y+radius)
                    val hits = ready.queryRenderedFeatures(area, ROUTE_NODE_POINTS, REPLAY_POINTS, POINTS, CLUSTERS)
                    // Spread co-located nodes sit close together: pick the marker nearest the tap.
                    fun distance(feature: Feature) = (feature.geometry() as? Point)?.let {
                        val screen = ready.projection.toScreenLocation(LatLng(it.latitude(), it.longitude()))
                        kotlin.math.hypot((screen.x - point.x).toDouble(), (screen.y - point.y).toDouble())
                    } ?: Double.MAX_VALUE
                    val node = hits.filter { it.hasProperty("publicKey") }.minByOrNull(::distance)
                    val cluster = hits.filter { it.hasProperty("cluster_id") }.minByOrNull(::distance)
                    return MapTap(
                        nodeKey = node?.getStringProperty("publicKey"),
                        nodeUnderFinger = node != null && distance(node) <= radius / 2,
                        expandGroup = cluster?.let { group -> {
                            val center = group.geometry() as? Point
                            val source = ready.style?.getSourceAs<GeoJsonSource>(NODES)
                            if (center != null && source != null) ready.animateCamera(CameraUpdateFactory.newLatLngZoom(
                                LatLng(center.latitude(), center.longitude()), source.getClusterExpansionZoom(group).toDouble()))
                        } },
                        routeKeys = {
                            ready.queryRenderedFeatures(area, "live-route-halo")
                                .mapNotNull { line -> if (line.hasProperty("route")) line.getStringProperty("route") else null }
                        },
                        coordinate = Coordinate.valid(coordinate.latitude, coordinate.longitude))
                }
                ready.addOnMapClickListener { coordinate -> currentOnTap(tapAt(coordinate)) }
                ready.addOnMapLongClickListener { coordinate ->
                    currentOnLongPress?.let { it(tapAt(coordinate)); true } ?: false
                }
                engine.attach(ready)
            }
        }
        onDispose {
            alive = false
            lifecycle.removeObserver(observer)
            view.removeOnDidFailLoadingMapListener(failure)
            if (resumed) view.onPause()
            if (started) view.onStop()
            view.onDestroy()
        }
    }
    LaunchedEffect(map, styleMode, retry, reload) {
        val ready = map ?: return@LaunchedEffect
        engine.failed = false
        engine.failure = null
        engine.style = null
        val name = cartoStyles[styleMode]
        ready.setStyle("https://basemaps.cartocdn.com/gl/$name-gl-style/style.json") { loaded ->
            if (!view.isDestroyed) {
                if (name == "dark-matter") tintDarkMatter(loaded)
                addOverlays(loaded, dark = name == "dark-matter"); autoRetries[0] = 0; engine.style = loaded
            }
        }
    }
    // Keyed so a replacement MapView is attached (the factory only runs once per key).
    key(view) { AndroidView(factory = { view }, modifier = modifier) }
}

private data class MapLibreCamera(val map: MapLibreMap, val view: MapView) : MapCamera {
    override val zoom get() = map.cameraPosition.zoom
    override val width get() = view.width
    override val height get() = view.height
    override fun visibleBounds() = map.projection.visibleRegion.latLngBounds.let { CameraTarget.Bounds(it.latitudeNorth, it.longitudeEast, it.latitudeSouth, it.longitudeWest) }
    override fun toScreen(point: Coordinate) = map.projection.toScreenLocation(point.latLng).let { it.x to it.y }
    override fun fittedZoom(bounds: CameraTarget.Bounds, insets: FramingInsets) =
        map.getCameraForLatLngBounds(bounds.latLngBounds, intArrayOf(insets.left, insets.top, insets.right, insets.bottom))?.zoom
    override fun jump(move: CameraMove) = map.moveCamera(move.update)
    override fun animate(move: CameraMove, durationMs: Int?) =
        if (durationMs == null) map.animateCamera(move.update) else map.animateCamera(move.update, durationMs)
    override suspend fun animateAndWait(move: CameraMove, durationMs: Int) = map.animateCameraAndWait(move.update, durationMs)
    override suspend fun awaitIdle() = view.awaitIdle()
}

private val Coordinate.latLng get() = LatLng(latitude, longitude)
private val CameraTarget.Bounds.latLngBounds get() = LatLngBounds.from(north, east, south, west)
private val CameraMove.update: CameraUpdate get() = when (this) {
    is CameraMove.Center -> CameraUpdateFactory.newLatLngZoom(coordinate.latLng, zoom)
    is CameraMove.Fit -> CameraUpdateFactory.newLatLngBounds(bounds.latLngBounds, insets.left, insets.top, insets.right, insets.bottom)
    CameraMove.ZoomIn -> CameraUpdateFactory.zoomIn()
    CameraMove.ZoomOut -> CameraUpdateFactory.zoomOut()
}

private data class MapLibreOverlays(val style: Style) : MapOverlays {
    // Looked up once per style: route frames are pushed on every display frame.
    private val lineSource by lazy { style.getSourceAs<GeoJsonSource>("live-lines") }
    private val dotSource by lazy { style.getSourceAs<GeoJsonSource>("live-dots") }
    private val ringSource by lazy { style.getSourceAs<GeoJsonSource>("live-rings") }
    private fun source(id: String) = style.getSourceAs<GeoJsonSource>(id)

    override fun setNodes(nodes: List<MapMarker>, grouped: Boolean) {
        // The grouped source would bundle a route's nearby hops into a numbered badge when zoomed
        // out, which stayed behind after the replay's own markers faded; route nodes go to an
        // ungrouped source instead.
        val features = markerFeatures(nodes)
        source(NODES)?.setGeoJson(if (grouped) features else emptyFeatures)
        source(REPLAY_NODES)?.setGeoJson(if (grouped) emptyFeatures else features)
    }
    override fun setNodeLabelsVisible(visible: Boolean) {
        val shown = visibility(if (visible) Property.VISIBLE else Property.NONE)
        listOf(NODE_LABELS, REPLAY_LABELS).forEach { style.getLayer(it)?.setProperties(shown) }
    }
    override fun setRouteAnchors(markers: List<MapMarker>) {
        source(ROUTE_NODES)?.setGeoJson(FeatureCollection.fromFeatures(markers.map { marker ->
            marker.feature().apply {
                addStringProperty("anchorId", marker.anchorId)
                addStringProperty("observerIcon", observerImage(marker.ringRole))
            }
        }))
    }
    override fun setObserverLabelsVisible(visible: Boolean) {
        style.getLayer(OBSERVER_LABELS)?.setProperties(visibility(if (visible) Property.VISIBLE else Property.NONE))
    }
    override fun setRouteFrame(frame: RouteFrame) {
        lineSource?.setGeoJson(FeatureCollection.fromFeatures(frame.lines.map { line ->
            Feature.fromGeometry(LineString.fromLngLats(line.points.map { it.point })).apply {
                addStringProperty("color", line.color)
                addNumberProperty("opacity", line.opacity)
                addStringProperty("route", line.route)
                addBooleanProperty("dashed", line.dashed)
            }
        }))
        dotSource?.setGeoJson(FeatureCollection.fromFeatures(frame.heads.map { (point, color) ->
            Feature.fromGeometry(point.point).apply { addStringProperty("color", color) }
        }))
        ringSource?.setGeoJson(FeatureCollection.fromFeatures(frame.rings.map { ring ->
            Feature.fromGeometry(ring.center.point).apply {
                addStringProperty("color", ring.color)
                addNumberProperty("radius", ring.radius)
                addNumberProperty("width", ring.width)
                addNumberProperty("opacity", ring.opacity)
            }
        }))
    }
    override fun setUserLocation(point: Coordinate?) {
        source(USER_LOCATION)?.setGeoJson(point?.let { FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(it.point))) } ?: emptyFeatures)
    }
    override fun setRegionBorders(polygons: List<List<List<Coordinate>>>) {
        source(REGION_BORDERS)?.setGeoJson(FeatureCollection.fromFeatures(polygons.map { rings ->
            Feature.fromGeometry(Polygon.fromLngLats(rings.map { ring -> ring.map { it.point } }))
        }))
    }

    override fun setSampleRoute(route: List<Coordinate>) {
        source(ROUTE)?.setGeoJson(if (route.size > 1)
            FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(LineString.fromLngLats(route.map { it.point }))))
            else emptyFeatures)
    }
    override fun setSamplePacket(point: Coordinate?) {
        source(PACKET)?.setGeoJson(if (point == null) emptyFeatures else FeatureCollection.fromFeatures(listOf(Feature.fromGeometry(point.point))))
    }
    override fun setLinkPath(stretches: List<PathStretch>) {
        source(LINK_PATH)?.setGeoJson(FeatureCollection.fromFeatures(stretches.filter { it.points.size > 1 }.map { stretch ->
            Feature.fromGeometry(LineString.fromLngLats(stretch.points.map { it.point })).apply {
                addStringProperty("color", stretch.color.hexColor())
                addNumberProperty("opacity", (stretch.color ushr 24) / 255f)
                addNumberProperty("width", stretch.width)
                addStringProperty("casing", stretch.casing.hexColor())
                addNumberProperty("casingOpacity", (stretch.casing ushr 24) / 255f)
                addNumberProperty("casingWidth", stretch.casingWidth)
            }
        }))
    }
    override fun setPins(pins: List<MapPin>) {
        source(PINS)?.setGeoJson(FeatureCollection.fromFeatures(pins.map { pin ->
            Feature.fromGeometry(pin.coordinate.point).apply {
                addStringProperty("pin", pinImage(pin.kind))
                addStringProperty("name", pin.name)
            }
        }))
    }
}

/**
 * CARTO's Dark Matter is near-black, which reads as another app next to the navy dark theme and
 * Google's dark map, and its roads and water barely show. Land, water, roads and boundaries are
 * recoloured toward the theme by layer id; labels are left as CARTO draws them.
 */
private fun tintDarkMatter(style: Style) {
    style.layers.forEach { layer ->
        val id = layer.id
        when (layer) {
            is BackgroundLayer -> layer.setProperties(backgroundColor(DARK_LAND))
            is FillLayer -> when {
                id == "water" -> "#0C1925"
                id == "building-top" -> "#202C37"
                id == "landuse_residential" -> "#16202A"
                id == "landcover" || id == "landuse" || id.startsWith("park_") -> DARK_LAND
                else -> null
            }?.let { layer.setProperties(fillColor(it)) }
            is LineLayer -> darkMatterLine(id)?.let { layer.setProperties(lineColor(it)) }
        }
    }
}

private const val DARK_LAND = "#18232D"

private fun darkMatterLine(id: String): String? = when {
    id == "waterway" -> "#23415A"
    id.startsWith("boundary_county") -> "#2B3946"
    id.startsWith("boundary_") -> "#4D5F70"
    id.startsWith("aeroway") -> "#24323E"
    id.endsWith("rail_dash") -> DARK_LAND
    id.endsWith("rail") -> "#2B3743"
    !(id.startsWith("road_") || id.startsWith("tunnel_") || id.startsWith("bridge_")) -> null
    // Casings sit just darker than the land so the fills read as raised lines.
    "_case" in id -> "#111921"
    "_path" in id -> "#25313C"
    "mot_" in id || "trunk_" in id -> "#4E6276"
    "pri_" in id -> "#43566A"
    "sec_" in id -> "#38495A"
    else -> "#2D3B49"
}

private fun pinImage(kind: MapPin.Kind) = "nodescope-pin-${kind.name.lowercase()}"
private fun observerImage(ringRole: String?) = "nodescope-observer-${ringRole?.lowercase()?.takeIf { it in MARKER_ROLE_COLORS } ?: "none"}"
private const val OBSERVER_LABELS = "nodescope-route-observer-labels"

private val Coordinate.point get() = Point.fromLngLat(longitude, latitude)

private fun MapMarker.feature() = Feature.fromGeometry(coordinate.point).apply {
    publicKey?.let { addStringProperty("publicKey", it) }
    name?.let { addStringProperty("name", it) }
    addStringProperty("role", role)
    if (dimmed) addBooleanProperty("dimmed", true)
    routeColor?.let { addStringProperty("routeColor", it) }
}

/** Full strength, or [faded] for a marker outside the selected region. */
private fun dimmedOpacity(faded: Float) = switchCase(eq(get("dimmed"), literal(true)), literal(faded), literal(1f))

private fun markerFeatures(markers: List<MapMarker>): FeatureCollection = FeatureCollection.fromFeatures(markers.map { it.feature() })

/**
 * The MapLibre logo has no public view reference: it is the one visible, wide ImageView in the
 * MapView (the attribution button is square). Returns its bounds relative to the MapView.
 */
private fun findLogoFrame(root: android.view.ViewGroup): android.graphics.Rect? {
    val rootLocation = IntArray(2).also(root::getLocationInWindow)
    fun search(group: android.view.ViewGroup): android.widget.ImageView? {
        for (index in 0 until group.childCount) {
            when (val child = group.getChildAt(index)) {
                is android.widget.ImageView -> if (child.isVisible && child.height > 0 && child.width > child.height * 2) return child
                is android.view.ViewGroup -> search(child)?.let { return it }
            }
        }
        return null
    }
    val logo = search(root) ?: return null
    val location = IntArray(2).also(logo::getLocationInWindow)
    val left = location[0] - rootLocation[0]
    val top = location[1] - rootLocation[1]
    return android.graphics.Rect(left, top, left + logo.width, top + logo.height)
}

private fun addOverlays(style: Style, dark: Boolean) {
    // Group only 3+ nodes that nearly touch, and show every node individually from
    // regional zoom (zoom 9, e.g. a whole metro area) inward.
    style.addSource(GeoJsonSource(NODES, emptyFeatures, GeoJsonOptions().withCluster(true)
        .withClusterMaxZoom(8).withClusterRadius(24).withClusterMinPoints(3)))
    style.addLayer(CircleLayer(POINTS, NODES).withFilter(not(has("point_count"))).withProperties(
        circleRadius(5f), circleColor(match(get("role"), literal("#299EFF"), stop("repeater", "#FFAA44"), stop("room", "#299EFF"), stop("companion", "#45C99D"), stop("sensor", "#B18AFF"))), circleStrokeWidth(1f), circleStrokeColor("#C5E4FA")))
    style.addLayer(CircleLayer(CLUSTERS, NODES).withFilter(has("point_count")).withProperties(
        circleRadius(12f), circleColor("#21465E"), circleStrokeWidth(1f), circleStrokeColor("#6994AF")))
    style.addLayer(SymbolLayer("nodescope-counts", NODES).withFilter(has("point_count")).withProperties(
        textField(toString(get("point_count_abbreviated"))), textSize(11f), textColor("#FFFFFF"), textAllowOverlap(true)))
    // Font stack served by CARTO's glyph endpoint for these styles; labels that collide are hidden.
    fun labels(id: String, source: String) = SymbolLayer(id, source).withFilter(not(has("point_count"))).withProperties(
        textField(get("name")), textFont(arrayOf("Montserrat Medium", "Open Sans Bold", "Noto Sans Regular", "HanWangHeiLight Regular", "NanumBarunGothic Regular")),
        textSize(11f), textAnchor(Property.TEXT_ANCHOR_TOP), textOffset(arrayOf(0f, 0.8f)), textMaxWidth(10f),
        textColor(if (dark) "#FFFFFF" else "#14243A"), textHaloColor(if (dark) "rgba(0,0,0,0.72)" else "rgba(255,255,255,0.85)"),
        textHaloWidth(1.6f), visibility(Property.NONE))
    style.addLayer(labels(NODE_LABELS, NODES))
    style.addSource(GeoJsonSource(REPLAY_NODES, emptyFeatures))
    style.addLayer(CircleLayer(REPLAY_POINTS, REPLAY_NODES).withProperties(
        circleRadius(5f), circleColor(match(get("role"), literal("#299EFF"), stop("repeater", "#FFAA44"), stop("room", "#299EFF"), stop("companion", "#45C99D"), stop("sensor", "#B18AFF"))), circleStrokeWidth(1f), circleStrokeColor("#C5E4FA"),
        circleOpacity(dimmedOpacity(0.5f)), circleStrokeOpacity(dimmedOpacity(0.5f))))
    style.addLayer(labels(REPLAY_LABELS, REPLAY_NODES))
    // Live hops as on iOS: a soft halo under a thin core, a small white head, and arrival rings.
    style.addSource(GeoJsonSource("live-lines", emptyFeatures).apply { setOverrideSynchronousUpdate(true) })
    val solid = not(eq(get("dashed"), literal(true)))
    style.addLayer(LineLayer("live-route-halo", "live-lines").withFilter(solid).withProperties(lineColor(get("color")), lineWidth(6f),
        lineOpacity(product(get("opacity"), literal(0.18f))), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addLayer(LineLayer("live-route-lines", "live-lines").withFilter(solid).withProperties(lineColor(get("color")), lineWidth(2f),
        lineOpacity(product(get("opacity"), literal(0.85f))), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    // Bridges over unresolved hops: dashed, no halo (dash lengths are in line widths).
    style.addLayer(LineLayer("live-route-dashed", "live-lines").withFilter(eq(get("dashed"), literal(true))).withProperties(
        lineColor(get("color")), lineWidth(2f), lineOpacity(product(get("opacity"), literal(0.85f))),
        lineDasharray(arrayOf(2f, 2f)), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addSource(GeoJsonSource("live-rings", emptyFeatures).apply { setOverrideSynchronousUpdate(true) })
    style.addLayer(CircleLayer("live-route-rings", "live-rings").withProperties(circleOpacity(0f), circleRadius(get("radius")),
        circleStrokeColor(get("color")), circleStrokeWidth(get("width")), circleStrokeOpacity(get("opacity"))))
    style.addSource(GeoJsonSource("live-dots", emptyFeatures).apply { setOverrideSynchronousUpdate(true) })
    style.addLayer(CircleLayer("live-route-dots", "live-dots").withProperties(circleColor("#FFFFFF"), circleRadius(3.5f), circleStrokeColor(get("color")), circleStrokeWidth(1.5f)))
    style.addSource(GeoJsonSource(REGION_BORDERS, emptyFeatures))
    style.addLayerBelow(FillLayer("nodescope-region-fill", REGION_BORDERS)
        .withProperties(fillColor("#299EFF"), fillOpacity(0.06f)), POINTS)
    style.addLayerBelow(LineLayer("nodescope-region-outline", REGION_BORDERS)
        .withProperties(lineColor("#299EFF"), lineOpacity(0.45f), lineWidth(1f)), POINTS)

    style.addSource(GeoJsonSource(ROUTE_NODES, emptyFeatures))
    // A live route's nodes light up white, ringed in the route's colour (iOS); a replay's keep
    // their role colour, faded outside the selected region.
    val live = has("routeColor")
    style.addLayer(CircleLayer(ROUTE_NODE_POINTS, ROUTE_NODES).withFilter(not(eq(get("role"), literal("observer")))).withProperties(
        circleRadius(switchCase(live, literal(4.5f), literal(6f))),
        circleColor(switchCase(live, literal("#FFFFFF"),
            match(get("role"), literal("#65DDB4"), stop("repeater", "#FFAA44"), stop("room", "#299EFF"), stop("companion", "#45C99D"), stop("sensor", "#B18AFF")))),
        circleStrokeWidth(2f), circleStrokeColor(switchCase(live, get("routeColor"), literal("#FFFFFF"))),
        circleOpacity(dimmedOpacity(0.5f)), circleStrokeOpacity(dimmedOpacity(0.5f))))
    // A replay's observers: ringed antenna markers over the route's nodes, named once zoomed in
    // to about a city (setObserverLabelsVisible), below the marker.
    val markerDensity = android.content.res.Resources.getSystem().displayMetrics.density
    (MARKER_ROLE_COLORS.keys + "none").forEach { role ->
        style.addImage(observerImage(role.takeIf { it != "none" }), observerMarkerBitmap(MARKER_ROLE_COLORS[role], markerDensity))
    }
    style.addLayer(SymbolLayer("nodescope-route-observers", ROUTE_NODES).withFilter(eq(get("role"), literal("observer"))).withProperties(
        iconImage(get("observerIcon")), iconAllowOverlap(true), iconIgnorePlacement(true), iconOpacity(dimmedOpacity(0.55f))))
    style.addLayer(labels(OBSERVER_LABELS, ROUTE_NODES)
        .withFilter(all(eq(get("role"), literal("observer")), has("name"))).withProperties(textOffset(arrayOf(0f, 1.1f))))
    style.addSource(GeoJsonSource(ROUTE, emptyFeatures))
    style.addLayer(LineLayer("nodescope-route-line", ROUTE).withProperties(lineColor("#299EFF"), lineWidth(4f)))
    // A planned link: a casing so it reads on any basemap, then the coloured stretches. Every
    // stretch's casing is drawn before any line, so colour changes don't break the edge.
    style.addSource(GeoJsonSource(LINK_PATH, emptyFeatures))
    style.addLayer(LineLayer("nodescope-link-casing", LINK_PATH).withProperties(lineColor(get("casing")), lineOpacity(get("casingOpacity")),
        lineWidth(get("casingWidth")), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addLayer(LineLayer("nodescope-link-line", LINK_PATH).withProperties(lineColor(get("color")), lineOpacity(get("opacity")),
        lineWidth(get("width")), lineCap(Property.LINE_CAP_ROUND), lineJoin(Property.LINE_JOIN_ROUND)))
    style.addSource(GeoJsonSource(PACKET, emptyFeatures))
    style.addLayer(CircleLayer("nodescope-packet-dot", PACKET).withProperties(
        circleRadius(9f), circleColor("#00BCD4"), circleStrokeWidth(1f), circleStrokeColor("#C5E4FA")))
    // Your position: a soft halo under a blue dot with a white ring (the platform convention).
    style.addSource(GeoJsonSource(USER_LOCATION, emptyFeatures))
    style.addLayer(CircleLayer("nodescope-user-halo", USER_LOCATION).withProperties(circleRadius(16f), circleColor("#1A73E8"), circleOpacity(0.18f)))
    style.addLayer(CircleLayer("nodescope-user-dot", USER_LOCATION).withProperties(
        circleRadius(7f), circleColor("#1A73E8"), circleStrokeWidth(2.5f), circleStrokeColor("#FFFFFF")))
    // Place pins sit on top, tip on the coordinate, with their name below like iOS Markers.
    // Drawn at device density so MapLibre scales them 1:1.
    val density = android.content.res.Resources.getSystem().displayMetrics.density
    MapPin.Kind.entries.forEach { style.addImage(pinImage(it), pinBitmap(it.color(dark), it.glyph, density)) }
    style.addSource(GeoJsonSource(PINS, emptyFeatures))
    style.addLayer(SymbolLayer("nodescope-pins", PINS).withProperties(
        iconImage(get("pin")), iconAnchor(Property.ICON_ANCHOR_BOTTOM), iconAllowOverlap(true), iconIgnorePlacement(true),
        textField(get("name")), textFont(arrayOf("Montserrat Medium", "Open Sans Bold", "Noto Sans Regular", "HanWangHeiLight Regular", "NanumBarunGothic Regular")),
        textSize(11f), textAnchor(Property.TEXT_ANCHOR_TOP), textOffset(arrayOf(0f, 0.3f)), textOptional(true),
        textColor(if (dark) "#FFFFFF" else "#14243A"), textHaloColor(if (dark) "rgba(0,0,0,0.72)" else "rgba(255,255,255,0.85)"),
        textHaloWidth(1.6f)))
}

private suspend fun MapLibreMap.animateCameraAndWait(update: CameraUpdate, durationMs: Int) =
    suspendCancellableCoroutine<Unit> { continuation ->
        animateCamera(update, durationMs, object : MapLibreMap.CancelableCallback {
            override fun onCancel() { if (continuation.isActive) continuation.resume(Unit) }
            override fun onFinish() { if (continuation.isActive) continuation.resume(Unit) }
        })
    }

/** Suspends until the map has finished loading and drawing what is on screen. */
private suspend fun MapView.awaitIdle() = suspendCancellableCoroutine<Unit> { continuation ->
    val listener = object : MapView.OnDidBecomeIdleListener {
        override fun onDidBecomeIdle() {
            removeOnDidBecomeIdleListener(this)
            if (continuation.isActive) continuation.resume(Unit)
        }
    }
    addOnDidBecomeIdleListener(listener)
    continuation.invokeOnCancellation { removeOnDidBecomeIdleListener(listener) }
}
