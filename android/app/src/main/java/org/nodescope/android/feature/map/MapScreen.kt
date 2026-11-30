package org.nodescope.android.feature.map

import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import org.nodescope.android.core.design.withDescription
import org.nodescope.android.core.design.MeshModalBottomSheet
import org.nodescope.android.core.design.meshPageBackground
import org.nodescope.android.core.design.meshTopAppBarColors
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import org.nodescope.android.core.design.rememberFoldSplit
import org.nodescope.android.core.design.rememberTabletopSplit
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.isActive
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextOverflow
import org.nodescope.android.core.network.LiveFeedState
import org.nodescope.android.feature.packets.ConnectionBadge
import org.nodescope.android.feature.explore.NodeBrowser
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.nodescope.android.BuildConfig
import org.nodescope.android.R
import org.nodescope.android.core.model.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(snapshot: AnalyzerSnapshot?, focusedKey: String? = null, onNode: (String) -> Unit, sampleRoute: List<Coordinate> = emptyList(), feed: () -> LiveFeedState = { LiveFeedState() }, onRefresh: () -> Unit = {}, regionControl: @Composable () -> Unit = {}, focusedCoordinate: Coordinate? = null, selectedRegion: String? = null, sourceViewport: RegionCoordinate? = null, routeReplay: RouteReplay? = null, onExitReplay: () -> Unit = {}, host: String? = null, showActiveNodes: Boolean = false, onActiveNodesShown: () -> Unit = {}, onShowPackets: (() -> Unit)? = null, onShowPacketsSheet: (() -> Unit)? = null,
    /** Share of the map's height covered by the live packets sheet (iOS `bottomObscuredFraction`). */
    bottomObscuredFraction: Float = 0f, onLiveFeedDemand: (java.util.UUID, String, org.nodescope.android.core.network.LiveFeedDemand?) -> Unit = { _, _, _ -> },
    resetRequest: Int = 0,
    browse: org.nodescope.android.core.network.BrowseRepository? = null,
    savedNodeKeys: Set<String> = emptySet(),
) {
    val resources = LocalResources.current
    if (!BuildConfig.MAPS_CONFIGURED) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.map_unavailable), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.map_unavailable_description))
        }
        return
    }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.3f
    var search by remember { mutableStateOf(false) }
    var layersOpen by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // Google Maps when supported, with the user’s map selection remembered across launches.
    var providerChoice by remember { mutableStateOf(loadMapProvider(context)) }
    fun choose(choice: MapProviderChoice) { providerChoice = choice; saveMapProvider(context, choice) }
    // A picked CARTO style sticks; until then it follows the app theme.
    val mode = providerChoice.cartoStyle(darkTheme)
    var filtersOpen by remember { mutableStateOf(false) }
    var keyOpen by remember { mutableStateOf(false) }
    // Saved per analyzer, as on iOS.
    var filters by remember(host) { mutableStateOf(host?.let { loadMapFilters(context, it) } ?: MapFilters()) }
    LaunchedEffect(host, filters) { host?.let { saveMapFilters(context, it, filters) } }
    LaunchedEffect(showActiveNodes) { if (showActiveNodes) { filters = MapFilters.ACTIVE_NODES; onActiveNodesShown() } }
    // An observer belongs to one region, so a region change clears the observer choice (iOS).
    var filterRegion by rememberSaveable { mutableStateOf(selectedRegion) }
    LaunchedEffect(selectedRegion) {
        if (filterRegion != selectedRegion) { filterRegion = selectedRegion; filters = filters.copy(observerId = null) }
    }
    // The feed is read only through these (and the live routes below), so a new packet doesn't
    // recompose this screen: each notifies only when its own value changes.
    val currentFeed by rememberUpdatedState(feed)
    val feedObservers by remember { derivedStateOf(structuralEqualityPolicy()) { currentFeed().observers } }
    val observersLoaded by remember { derivedStateOf(structuralEqualityPolicy()) { currentFeed().observersLoaded } }
    val connection by remember { derivedStateOf(structuralEqualityPolicy()) { currentFeed().connection } }
    val observerOptions = remember(feedObservers, selectedRegion) { mapObserverOptions(feedObservers, selectedRegion) }
    LaunchedEffect(observersLoaded, observerOptions) {
        val chosen = filters.observerId ?: return@LaunchedEffect
        if (observersLoaded && observerOptions.none { it.id.equals(chosen, true) }) filters = filters.copy(observerId = null)
    }
    // Activity windows move with time; re-check every minute while one is set.
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(filters.activity) {
        clock = System.currentTimeMillis()
        while (filters.activity != ActivityFilter.ALL) { delay(60_000); clock = System.currentTimeMillis() }
    }
    var routeDetail by remember { mutableStateOf<RouteDetails?>(null) }
    var selectedNode by remember(host, selectedRegion) { mutableStateOf<MeshNode?>(null) }
    val beacon = org.nodescope.android.core.design.LocalBeaconSource.current
    var statuses by remember(host, beacon) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(host, browse, beacon, snapshot != null) {
        if (host != null && !beacon && browse != null) {
            statuses = browse.repeaterMetadata(host).mapNotNull { (key, metadata) ->
                metadata.status?.let { key to it }
            }.toMap()
        }
    }
    val reportedStatus = filters.reportedStatus?.takeIf { statuses.isNotEmpty() }
    val selectedKey = selectedNode?.publicKey
    val displayedNodes = remember(snapshot?.nodes, filters.roles, filters.activity, clock, reportedStatus, statuses,
        savedNodeKeys, focusedKey, selectedKey) {
        snapshot?.nodes.orEmpty().filter { node ->
            val key = node.publicKey.lowercase(java.util.Locale.ROOT)
            node.coordinate != null && filters.shows(node, clock) &&
                (reportedStatus == null || statuses[key] == reportedStatus ||
                    key in savedNodeKeys || node.publicKey == focusedKey || node.publicKey == selectedKey)
        }
    }
    LaunchedEffect(routeReplay?.id) { selectedNode = null }
    // Reselecting the Map tab closes the selected node, route details, search and filters (iOS);
    // the shell ends any replay.
    org.nodescope.android.core.design.OnTabReset(resetRequest) {
        selectedNode = null; routeDetail = null; search = false; filtersOpen = false; keyOpen = false
    }
    val currentAllNodes by rememberUpdatedState(snapshot?.nodes.orEmpty())
    // Replay mode (iOS): live traffic pauses; bottom controls replay the route, pick another
    // route, show only its nodes, or return to live.
    var replayActive by remember(routeReplay?.id) { mutableStateOf(routeReplay != null) }
    var replayIndex by remember(routeReplay?.id) { mutableIntStateOf(routeReplay?.selected ?: 0) }
    var routeOnly by remember(routeReplay?.id) { mutableStateOf(true) }
    var replayStart by remember(routeReplay?.id) { mutableLongStateOf(System.currentTimeMillis() + 700) }
    // A replay waits until the map has framed it and finished drawing (set by the framing
    // effect below), so it never starts while the camera is still moving or tiles are loading.
    var replayReady by remember(routeReplay?.id) { mutableStateOf(false) }
    // The replayed routes: the chosen one, or all of them together (iOS All Routes).
    val shownReplayRoutes = remember(routeReplay, replayIndex, replayActive) {
        if (replayActive) routeReplay?.shownRoutes(replayIndex).orEmpty() else emptyList()
    }
    val replayPoints = remember(shownReplayRoutes) { shownReplayRoutes.flatMap { it.subchains.flatten() } }
    // The first replay of a request (arriving from another screen) waits a little longer before
    // starting than one started on the map, so there's time to take in the view (iOS 0.75 / 0.5 s).
    var replayLeadIn by remember(routeReplay?.id) { mutableLongStateOf(750L) }
    fun nextReplayStart(): Long = (System.currentTimeMillis() + replayLeadIn).also { replayLeadIn = 500L }
    // The replay controls float over the bottom of the map rather than shrinking it: resizing
    // the MapView re-centres it mid-flight, which made starting a replay jitter. Bottom controls
    // and the framed route are kept clear of them instead.
    val showsReplayControls = replayActive && routeReplay != null
    var replayControlsHeight by remember { mutableIntStateOf(0) }
    val controlsInset by animateIntAsState(if (showsReplayControls) replayControlsHeight else 0, tween(250), label = "replay-inset")
    val mapNodes = if (shownReplayRoutes.isNotEmpty() && routeOnly) shownReplayRoutes.flatMap { it.nodes }.distinctBy { it.publicKey } else displayedNodes
    var cameraValues by rememberSaveable { mutableStateOf(listOf(0.0, 0.0, 1.0, 0.0, 0.0)) }
    var initialized by rememberSaveable { mutableStateOf(false) }
    var lastRegion by rememberSaveable { mutableStateOf(selectedRegion) }
    // The analyzer the camera was last framed for; a different one frames afresh.
    var framedHost by rememberSaveable { mutableStateOf(host) }
    var lastFocus by rememberSaveable { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val liveActions = org.nodescope.android.core.design.LocalLiveFeedActions.current
    val beaconSource = org.nodescope.android.core.design.LocalBeaconSource.current
    val beaconMetadata by remember(beaconSource) { derivedStateOf {
        feed().beacon?.takeIf { beaconSource && it.metadataNeedsRecovery }?.let { true to it.metadataRecoveryError }
    } }
    val liveFeedConsumer = remember { java.util.UUID.randomUUID() }
    val currentLiveFeedDemand by rememberUpdatedState(onLiveFeedDemand)
    LaunchedEffect(lifecycle, host) {
        val sourceHost = host ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                currentLiveFeedDemand(liveFeedConsumer, sourceHost,
                    org.nodescope.android.core.network.LiveFeedDemand(configuration =
                        org.nodescope.android.core.network.LiveFeedConfiguration(
                            resolvePath = true, includeObserverKey = true, includeRepeats = true)))
                kotlinx.coroutines.awaitCancellation()
            } finally {
                currentLiveFeedDemand(liveFeedConsumer, sourceHost, null)
            }
        }
    }
    // Switching provider replaces the engine; the new map opens where the old one was looking.
    val engine: MapEngineState = if (providerChoice.provider == MapProvider.GOOGLE) rememberGoogleMapEngine() else rememberMapLibreEngine()
    // Camera control once the map is ready, and overlay drawing once its base style has loaded.
    val camera = engine.camera
    val overlays = engine.overlays
    var retry by remember { mutableIntStateOf(0) }
    val currentOnNode by rememberUpdatedState(onNode)
    val currentDisplayedNodes by rememberUpdatedState(mapNodes)
    val selectNode by rememberUpdatedState<(String) -> Unit>({ key ->
        val node = (currentAllNodes + currentDisplayedNodes).firstOrNull { it.publicKey == key }
        if (node != null) { routeDetail = null; selectedNode = node } else currentOnNode(key)
    })
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    // Region and location framing keep clear of the top controls and bottom count/attribution.
    val framingInsets = FramingInsets((24 * density).toInt(), (72 * density).toInt(), (24 * density).toInt(), (104 * density).toInt())
    fun refreshLabels(nodes: List<MeshNode>) {
        val current = engine.camera ?: return
        val bounds = current.visibleBounds()
        engine.overlays?.setNodeLabelsVisible(nodeLabelsVisible(bounds, nodes))
        engine.overlays?.setObserverLabelsVisible(bounds.north - bounds.south <= 0.25)
    }
    // "Center on my location" (iOS): permission is asked on the first tap, one fix is taken,
    // and the position is only kept in memory to draw the dot.
    val locationScope = rememberCoroutineScope()
    var userLocation by remember { mutableStateOf<Coordinate?>(null) }
    var locating by remember { mutableStateOf(false) }
    var locationMessage by remember { mutableStateOf<String?>(null) }
    fun centerOnUser() {
        if (locating) return
        locating = true
        locationScope.launch {
            val result = currentLocation(context)
            locating = false
            when (result) {
                is LocationResult.Found -> {
                    userLocation = result.coordinate
                    val box = regionBounds(RegionCoordinate(result.coordinate.latitude, result.coordinate.longitude, 10.0))
                    engine.camera?.animate(CameraMove.Fit(box, framingInsets), 600)
                }
                LocationResult.ServicesOff -> locationMessage = resources.getString(R.string.live_map_turn_on_location_services_to_center_the_map)
                LocationResult.Unavailable -> locationMessage = resources.getString(R.string.live_map_couldn_t_find_your_location_try_again_in)
            }
        }
    }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants.values.any { it }) centerOnUser()
        else locationMessage = resources.getString(R.string.live_map_location_permission_is_off_you_can_allow_it)
    }
    LaunchedEffect(locationMessage) { if (locationMessage != null) { delay(5_000); locationMessage = null } }
    // Co-located markers fan out by a fixed screen distance; recompute when zoom settles.
    val spreadZoom = kotlin.math.round(cameraValues[2] * 4) / 4
    // Settings → Live Map → Group Nearby Nodes. Off, every node is drawn on its own, with ones that
    // would cover each other while zoomed out thinned to one dot (iOS).
    val groupsNodes = LiveMapSettings.groupsNodes(context)
    val routeOnlyReplay = shownReplayRoutes.isNotEmpty() && routeOnly
    val thinned = remember(mapNodes, spreadZoom, groupsNodes, routeOnlyReplay) {
        if (groupsNodes || routeOnlyReplay) mapNodes to emptyMap() else thinCoveredNodes(mapNodes, spreadZoom)
    }
    val coveredNodes = thinned.second
    val nodes = remember(thinned, routeOnlyReplay, shownReplayRoutes, statuses, resources) {
        nodeMarkers(thinned.first, spreadCoincidentNodes(thinned.first, spreadZoom))
            .let { if (routeOnlyReplay) dimOutside(it, shownReplayRoutes) else it }
            .map { marker ->
                val status = marker.publicKey?.lowercase(java.util.Locale.ROOT)?.let(statuses::get)
                if (status == null) marker else marker.copy(name = resources.getString(
                    R.string.repeater_marker_status, marker.name,
                    resources.getString(org.nodescope.android.core.design.reportedStatusLabel(status)),
                ))
            }
    }
    val progress = remember { Animatable(0f) }
    var replay by remember { mutableIntStateOf(0) }
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(overlays, nodes, routeOnlyReplay, groupsNodes) {
        // A route-only replay's nodes are never grouped, so no count badge outlives the replay.
        overlays?.setNodes(nodes, grouped = groupsNodes && !routeOnlyReplay)
        refreshLabels(mapNodes)
    }
    // Region centers and names stay valid for the analyzer while a new region's nodes load,
    // so a region change can frame immediately instead of waiting (never with stale nodes).
    var framingSnapshot by remember(host) { mutableStateOf<AnalyzerSnapshot?>(null) }
    LaunchedEffect(snapshot) { snapshot?.let { framingSnapshot = it } }
    LaunchedEffect(camera, snapshot, focusedKey, focusedCoordinate, selectedRegion, sourceViewport, host) {
        val ready = camera ?: return@LaunchedEffect
        val data = snapshot ?: framingSnapshot?.takeIf { lastRegion != selectedRegion }?.copy(nodes = emptyList()) ?: return@LaunchedEffect
        val selected = data.nodes.firstOrNull { it.publicKey == focusedKey }?.coordinate ?: focusedCoordinate
        val regionChanged = lastRegion != selectedRegion
        val fresh = !initialized || framedHost != host
        if (fresh || regionChanged || (selected != null && focusedKey != lastFocus)) {
            val update = if (selected != null && !regionChanged) CameraMove.Center(selected, 13.0)
            else when (val target = cameraTarget(data, selectedRegion, sourceViewport)) {
                null -> null
                is CameraTarget.Center -> CameraMove.Center(target.coordinate, target.zoom)
                is CameraTarget.Bounds -> CameraMove.Fit(target, framingInsets)
            }
            if (update != null) {
                // Animate moves within an analyzer; the first framing of each analyzer is instant.
                if (fresh) ready.jump(update) else ready.animate(update, 600)
                initialized = true
                framedHost = host
                lastRegion = selectedRegion
            }
        }
        lastFocus = focusedKey
    }
    LaunchedEffect(overlays, userLocation) { overlays?.setUserLocation(userLocation) }
    val borderBackend = org.nodescope.android.core.design.LocalBeaconBackend.current
        ?.takeIf { it.serverInfo.supportsRegionBorders }
    var borders by remember(borderBackend, selectedRegion) { mutableStateOf<List<List<List<Coordinate>>>>(emptyList()) }
    var borderEndpointAvailable by remember(borderBackend, selectedRegion) { mutableStateOf(true) }
    LaunchedEffect(borderBackend, selectedRegion, filters.regionOutlines) {
        if (borderBackend == null || !filters.regionOutlines) return@LaunchedEffect
        try {
            val reader = borderBackend.regionReader
            val codes = selectedRegion?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
                ?: reader.catalog().iatas.map { it.iata }
            val responses = codes.distinct().map { reader.border(it) }
            borderEndpointAvailable = codes.isEmpty() || responses.any { it != null }
            borders = responses.filterNotNull().flatten()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            borders = emptyList()
        }
    }
    val showsRegionOutlines = borderBackend != null && borderEndpointAvailable
    val visibleFilters = if (showsRegionOutlines) filters else filters.copy(regionOutlines = false)
    LaunchedEffect(overlays, borders, filters.regionOutlines) {
        overlays?.setRegionBorders(if (filters.regionOutlines) borders else emptyList())
    }
    LaunchedEffect(overlays, sampleRoute) { overlays?.setSampleRoute(sampleRoute) }
    LaunchedEffect(overlays, sampleRoute, progress.value) { overlays?.setSamplePacket(routePosition(sampleRoute, progress.value)) }
    LaunchedEffect(replay, sampleRoute) {
        if (replay == 0 || sampleRoute.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            progress.snapTo(0f)
            if (ValueAnimator.areAnimatorsEnabled()) progress.animateTo(1f, tween(4000, easing = LinearEasing))
            else progress.snapTo(1f)
        }
    }
    // Live routes are built outside composition, from the feed, for the animation loop and taps
    // only: a new packet must not recompose this whole screen, since the map around them is unchanged.
    val currentNodes by rememberUpdatedState(snapshot?.nodes.orEmpty())
    val currentFilters by rememberUpdatedState(filters)
    val routeBuilder = remember { LiveRouteBuilder() }
    // The settled zoom, read (not observed) when a route is built, so hops too short to see pass through.
    val settledZoom = remember { doubleArrayOf(Double.NaN) }
    // Settings → Live Map → Realistic Propagation: hold each packet for the analyzer's buffer
    // (5 s when it doesn't say), then animate all of its paths together.
    val realistic = LiveMapSettings.realisticPropagation(context)
    val currentHold by rememberUpdatedState(if (realistic) snapshot?.propagationBufferMs ?: 5_000L else null)
    val paths = remember { derivedStateOf { LiveTrafficPause.pausedAt; currentFeed().let {
        routeBuilder.build(it.visiblePackets, currentNodes, it.observers, currentFilters, settledZoom[0].takeUnless(Double::isNaN), currentHold)
    } } }
    val replayRoute = remember(shownReplayRoutes, replayStart, replayReady) {
        shownReplayRoutes.takeIf { replayReady && it.isNotEmpty() }?.let { shown ->
            val (hops, receivers) = planReplayHops(shown, replayStart, replayIndex == ALL_ROUTES, settledZoom[0].takeUnless(Double::isNaN))
            // The observers that heard the routes are their endpoints, ringed in the colour of a
            // node at the same site, which their marker covers (iOS).
            val observers = receivers.map { (name, at) -> MapMarker(at, "observer", name = name, ringRole = siteRole(at, currentAllNodes),
                dimmed = shown.any { at in it.outsideReceivers }) }
            LiveRoute("replay-${routeReplay?.id}-$replayIndex-$replayStart", replayStart, "#FFA833",
                dimOutside(nodeMarkers(shown.flatMap { it.nodes }.distinctBy { it.publicKey }), shown) + observers, emptyList(), replay = true, plannedHops = hops)
        }
    }
    // While replaying, only the replayed route animates (live traffic resumes on "Live").
    val currentReplayRoute by rememberUpdatedState(replayRoute)
    val replaying by rememberUpdatedState(replayActive && routeReplay != null)
    val latestPathsState = remember { derivedStateOf { if (replaying) listOfNotNull(currentReplayRoute) else paths.value } }
    val latestPaths by latestPathsState
    val currentCoveredNodes by rememberUpdatedState(coveredNodes)
    fun onTap(tap: MapTap): Boolean {
        // A route under the finger opens its details (iOS), unless a node marker is right there.
        val route = if (tap.nodeUnderFinger) null else tap.routeKeys().firstNotNullOfOrNull { key ->
            latestPaths.firstOrNull { it.key == key && (it.packet != null || it.replay) }
        }
        // A thinned-out spot hides other nodes under its dot: zoom in until they come apart (iOS).
        val stack = tap.nodeKey?.let { key -> currentCoveredNodes[key]?.let { covered ->
            (covered + listOfNotNull(currentAllNodes.firstOrNull { it.publicKey == key })).mapNotNull { it.coordinate }
        } }
        return when {
            stack != null && stack.size > 1 -> {
                val ready = engine.camera
                if (ready != null) {
                    val margin = (48 * density).toInt()
                    val fit = fitCamera(boundsOf(stack), ready.width, ready.height, FramingInsets(margin, margin, margin, margin), density)
                    ready.animate(CameraMove.Center(fit.coordinate, minOf(maxOf(fit.zoom, THIN_MARKERS_BELOW_ZOOM + 1), 13.0)), 500)
                }
                true
            }
            tap.nodeUnderFinger -> { selectNode(tap.nodeKey!!); true }
            tap.expandGroup != null && tap.nodeKey == null -> { tap.expandGroup.invoke(); true }
            route != null && route.replay -> {
                val replay = routeReplay
                val tapped = nearestReplayRoute(shownReplayRoutes, tap.coordinate)
                if (replay == null || tapped == null) false
                else { selectedNode = null; routeDetail = replayRouteDetails(replay, tapped, currentAllNodes); true }
            }
            route != null -> { selectedNode = null; routeDetail = routeDetails(route.packet!!, currentAllNodes, route.observedAt); true }
            tap.nodeKey != null -> { selectNode(tap.nodeKey); true }
            else -> { selectedNode = null; false }
        }
    }
    var replayPlaying by remember { mutableStateOf(false) }
    LaunchedEffect(replayRoute) {
        val route = replayRoute ?: return@LaunchedEffect run { replayPlaying = false }
        replayPlaying = true
        // The button reflects travel along the route, not the fade that follows (as on iOS).
        delay((route.hops.maxOfOrNull { it.startsAt + it.travel } ?: 0L) - System.currentTimeMillis())
        replayPlaying = false
    }
    // Move the camera only when the replayed route isn't already in the clear part of the map,
    // so picking packets or routes that are already in view doesn't shake the map.
    LaunchedEffect(camera, routeReplay?.id, replayIndex) {
        val ready = camera ?: return@LaunchedEffect
        if (routeReplay == null) return@LaunchedEffect
        fun play() { replayStart = nextReplayStart(); replayReady = true }
        val points = replayPoints
        if (points.isEmpty()) return@LaunchedEffect play()
        // A map that was just created (e.g. arriving from Channels) needs its style first.
        withTimeoutOrNull(3_000) { snapshotFlow { engine.overlays }.first { it != null } }
        // Judge and frame against the controls' real height (measured on their first layout),
        // so the camera makes one move instead of correcting itself as they appear.
        withTimeoutOrNull(300) { snapshotFlow { replayControlsHeight }.first { it > 0 } }
        val insets = replayFramingInsets(ready.width, ready.height, replayControlsHeight, density, bottomObscuredFraction)
        val screen = points.map(ready::toScreen)
        if (!replayNeedsFraming(screen, ready.width, ready.height, insets, ready.zoom)) return@LaunchedEffect play()
        val update = if (points.size > 1) {
            val bounds = boundsOf(points)
            val fitted = ready.fittedZoom(bounds, insets)
            // Nodes a few hundred metres apart would fit at building level; stop at street level.
            if (fitted != null && fitted > REPLAY_MAX_ZOOM) CameraMove.Center(bounds.center, REPLAY_MAX_ZOOM)
            else CameraMove.Fit(bounds, insets)
        }
        // A single point is centred: the controls cover at most the bottom 35%.
        else CameraMove.Center(points[0], maxOf(ready.zoom, REPLAY_POINT_ZOOM))
        withTimeoutOrNull(1_500) { ready.animateAndWait(update, 500) }
        // Then let the new area's tiles load (the map reports idle once everything is drawn).
        withTimeoutOrNull(1_500) { ready.awaitIdle() }
        play()
    }
    // When the packets sheet opens, resizes or closes during a replay, keep the route in the part
    // of the map still visible (iOS `refitReplayForVisibleMapArea`). The replay itself carries on.
    var framedFraction by remember { mutableFloatStateOf(bottomObscuredFraction) }
    LaunchedEffect(bottomObscuredFraction) {
        if (framedFraction == bottomObscuredFraction) return@LaunchedEffect
        framedFraction = bottomObscuredFraction
        val ready = camera ?: return@LaunchedEffect
        val points = replayPoints
        if (routeReplay == null || points.isEmpty()) return@LaunchedEffect
        val insets = replayFramingInsets(ready.width, ready.height, replayControlsHeight, density, bottomObscuredFraction)
        if (!replayNeedsFraming(points.map(ready::toScreen), ready.width, ready.height, insets, ready.zoom)) return@LaunchedEffect
        val update = if (points.size > 1) {
            val bounds = boundsOf(points)
            val fitted = ready.fittedZoom(bounds, insets)
            if (fitted != null && fitted > REPLAY_MAX_ZOOM) CameraMove.Center(bounds.center, REPLAY_MAX_ZOOM) else CameraMove.Fit(bounds, insets)
        } else CameraMove.Center(points[0], maxOf(ready.zoom, REPLAY_POINT_ZOOM))
        withTimeoutOrNull(1_500) { ready.animateAndWait(update, 300) }
    }
    val replayingNow by rememberUpdatedState(routeReplay != null)
    // A replay pauses while the user pans or zooms and carries on once the map settles (iOS):
    // [0] when the pause began (0 when running), [1] the time spent paused so far.
    val replayPause = remember { LongArray(2) }
    LaunchedEffect(replayStart) { replayPause[0] = 0; replayPause[1] = 0 }
    fun pauseReplay() { if (replayingNow && replayPause[0] == 0L) replayPause[0] = System.currentTimeMillis() }
    fun resumeReplay() {
        if (replayPause[0] != 0L) { replayPause[1] += System.currentTimeMillis() - replayPause[0]; replayPause[0] = 0 }
    }
    LaunchedEffect(overlays) {
        val drawing = overlays ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Anchor wall-clock receipt timestamps to the frame clock once; clock corrections
            // cannot jump particles.
            val clockOffset = System.currentTimeMillis() - System.nanoTime() / 1_000_000
            var previousRoutes: List<LiveRoute>? = null
            // A replay's observers stay until it ends, as on iOS, not only while a hop is moving.
            var anchoredPaths: List<LiveRoute>? = null
            var previousKeys: List<String>? = null
            var lastDrawnAt: Long? = null
            var lastFrame: RouteFrame? = null
            while (isActive) {
                var observedPaths = latestPaths
                var now = 0L
                var anyActive = false
                runMapFrames { vsyncNanos ->
                    now = clockOffset + vsyncNanos / 1_000_000
                    // A replay's clock stands still while the user moves the map.
                    if (replayingNow) now = (if (replayPause[0] != 0L) replayPause[0] else now) - replayPause[1]
                    val animate = ValueAnimator.areAnimatorsEnabled()
                    observedPaths = latestPaths
                    val active = observedPaths.filter { it.isActive(now) }
                    // A route entering or leaving draws at once. A route rebuilt because its packet
                    // gained observations (dozens per packet on networks with many observers) waits
                    // for the next capped redraw, which also refreshes its markers.
                    val keys = active.map { it.key }
                    val keptPaths = if (replayingNow) observedPaths else emptyList()
                    val routesEnteredOrLeft = keys != previousKeys || keptPaths !== anchoredPaths
                    previousKeys = keys
                    if (shouldDrawRouteFrame(now, lastDrawnAt, routesEnteredOrLeft, replayingNow)) {
                        // Temporary route markers only change when the routes do.
                        if (active != previousRoutes || keptPaths !== anchoredPaths) {
                            val kept = keptPaths.flatMap { route -> route.anchors.filter { it.role == "observer" } }
                            traced("NodeScope:anchors") { drawing.setRouteAnchors((active.flatMap { it.anchors } + kept).distinctBy { it.anchorId }) }
                            previousRoutes = active
                            anchoredPaths = keptPaths
                        }
                        // Named sections show the route work in system traces (no cost when not tracing).
                        val frame = traced("NodeScope:frame") { routeFrame(active, now, animate) }
                        if (frame != lastFrame) traced("NodeScope:draw") { drawing.setRouteFrame(frame) }
                        lastFrame = frame
                        lastDrawnAt = now
                    }
                    anyActive = active.isNotEmpty()
                    // Keep drawing every frame while something is moving.
                    anyActive && animate
                }
                // With animations off, routes appear complete and are redrawn every 100 ms.
                if (anyActive) { delay(100); continue }
                // A replay is scheduled slightly ahead so the camera can frame it first.
                val nextStart = observedPaths.filter { it.receivedAt > now }.minOfOrNull { it.receivedAt }
                if (nextStart != null) {
                    withTimeoutOrNull(nextStart - now) { snapshotFlow { latestPaths }.first { it !== observedPaths } }
                } else {
                    // No display callbacks or source updates while the map is idle.
                    snapshotFlow { latestPaths }.first { it !== observedPaths }
                }
            }
        }
    }
    BackHandler(enabled = selectedNode != null && bottomObscuredFraction == 0f && !filtersOpen && !keyOpen && !search) {
        selectedNode = null
    }
    if (filtersOpen) MapFiltersSheet(filters, observerOptions, onChange = { filters = it },
        onDismiss = { filtersOpen = false }, hasReportedStatuses = statuses.isNotEmpty(),
        showsRegionOutlines = showsRegionOutlines)
    if (keyOpen) MapKeySheet(onDismiss = { keyOpen = false })
    routeDetail?.let { details -> RouteDetailsSheet(details, onNode = { routeDetail = null; currentOnNode(it) }, onDismiss = { routeDetail = null }) }
    if (search) MeshModalBottomSheet(onDismissRequest = { search = false }) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
            Text(stringResource(R.string.live_map_search_nodes), Modifier.padding(horizontal = 20.dp), style = MaterialTheme.typography.titleLarge)
            NodeBrowser(snapshot?.nodes.orEmpty(), snapshot?.total ?: 0, statuses, savedNodeKeys) { key ->
                search = false
                snapshot?.nodes?.firstOrNull { it.publicKey == key }?.coordinate?.let {
                    engine.camera?.animate(CameraMove.Center(it, 13.0))
                }
                selectNode(key)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val replayPanelMaxHeight = maxHeight * 0.35f
    Column(Modifier.fillMaxSize()) {
        // The app shell's Scaffold already applies the status-bar inset; don't add it twice.
        // The map's own screen is opaque, so the bar carries the mesh that runs on above it.
        TopAppBar(modifier = Modifier.meshPageBackground(), colors = meshTopAppBarColors(), windowInsets = WindowInsets(0, 0, 0, 0), title = {
            Column {
                Text(stringResource(R.string.live_map_live_map), style = MaterialTheme.typography.titleLarge)
                // Paused by hand from the live packets panel: say so, and offer to resume (iOS).
                if (LiveTrafficPause.isPaused) Row(Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) { LiveTrafficPause.resume() }
                    .withDescription(stringResource(R.string.live_map_live_traffic_paused_resume)) { description -> contentDescription = description },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(Icons.Outlined.Pause, null, Modifier.size(14.dp), tint = org.nodescope.android.core.design.ActivityAmber)
                    Text(stringResource(R.string.live_map_paused_resume), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
                else ConnectionBadge(connection)
            }
        }, actions = {
            // Wide screens with the live packets panel hidden get it back from here.
            onShowPackets?.let { IconButton(onClick = it) { Icon(Icons.Outlined.Sensors, stringResource(R.string.live_map_show_live_packets)) } }
            IconButton(onClick = onRefresh) { Icon(Icons.Outlined.Refresh, stringResource(R.string.live_map_refresh_map_data)) }
            IconButton(onClick = { search = true }) { Icon(Icons.Outlined.Search, stringResource(R.string.live_map_search_nodes_2)) }
            Box {
                IconButton(onClick = { layersOpen = true }) { Icon(Icons.Outlined.Layers, stringResource(R.string.live_map_map_layers)) }
                MapLayersMenu(layersOpen, { layersOpen = false }, providerChoice, darkTheme) { choose(it); layersOpen = false }
            }
        })
    val previewFold = rememberFoldSplit()
    val previewTabletop = rememberTabletopSplit()
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().then(previewFold.modifier).then(previewTabletop.modifier)) {
        val onCameraIdle: (SavedCamera) -> Unit = { cameraValues = it; settledZoom[0] = it[2]; resumeReplay(); refreshLabels(currentDisplayedNodes) }
        when (engine) {
            is MapLibreEngine -> MapLibreEngineHost(engine, styleMode = mode, retry = retry, bottomInset = controlsInset, savedCamera = cameraValues,
                onCameraIdle = onCameraIdle, onTap = ::onTap, modifier = Modifier.fillMaxSize(), onGestureMove = ::pauseReplay)
            is GoogleMapEngine -> GoogleMapEngineHost(engine, mapType = providerChoice.googleType, dark = darkTheme, bottomInset = controlsInset,
                savedCamera = cameraValues, onCameraIdle = onCameraIdle, onTap = ::onTap, modifier = Modifier.fillMaxSize(), onGestureMove = ::pauseReplay)
        }
        Column(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // The region gives way first on a narrow screen, so Filters and the key stay in reach.
                Surface(Modifier.weight(1f, fill = false), shape = MaterialTheme.shapes.medium, shadowElevation = 1.dp) { regionControl() }
                Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 1.dp) {
                    val filterState = if (visibleFilters.isFiltering) stringResource(R.string.live_map_filters_active, visibleFilters.activeCount) else stringResource(R.string.live_map_none)
                    TextButton(onClick = { filtersOpen = true }, modifier = Modifier.semantics {
                        stateDescription = filterState
                    }, colors = if (visibleFilters.isFiltering) ButtonDefaults.textButtonColors() else ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                        Icon(Icons.Outlined.FilterList, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (visibleFilters.isFiltering) stringResource(R.string.live_map_active, visibleFilters.activeCount) else stringResource(R.string.live_map_filters))
                    }
                }
                // What the map's markers, lines and colours mean (iOS Map Key).
                Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 1.dp) {
                    IconButton(onClick = { keyOpen = true }, Modifier.size(40.dp)) { Icon(Icons.Outlined.Info, stringResource(R.string.live_map_map_key_2)) }
                }
            }
            // A sparse Beacon server can genuinely have no nodes yet (iOS "No Nodes Reported Yet").
            if (beaconSource && snapshot != null && snapshot.nodes.isEmpty()) Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 4.dp) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.live_map_no_nodes_reported_yet), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.live_map_beacon_adds_nodes_as_it_hears_their_advertisements),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // A Beacon map waits for its node catalog after every reconnect (iOS metadata overlay).
            beaconMetadata?.let { (_, error) ->
                Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 4.dp) {
                    Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (error == null) stringResource(R.string.live_map_map_data_may_be_outdated_waiting_for_refresh) else stringResource(R.string.live_map_map_data_may_be_outdated),
                            Modifier.weight(1f, fill = false).padding(vertical = 10.dp), style = MaterialTheme.typography.bodySmall)
                        if (error != null) TextButton(onClick = liveActions.retryMetadata) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
            locationMessage?.let { message ->
                Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 4.dp) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { locationMessage = null }) { Icon(Icons.Outlined.Close, stringResource(R.string.live_map_dismiss)) }
                    }
                }
            }
            if (engine.failed) Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 4.dp) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    val google = engine is GoogleMapEngine
                    // The reason is worded so a user can pass it on when reporting a map that won't load.
                    val message = when {
                        google -> stringResource(R.string.google_maps_unavailable)
                        else -> engine.failure?.let { stringResource(R.string.map_load_failed_because, it.describe()) } ?: stringResource(R.string.map_load_failed)
                    }
                    Text(message, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (!google) TextButton(onClick = { retry++ }) { Text(stringResource(R.string.retry)) }
                }
            }
            if (sampleRoute.isNotEmpty()) Surface(shape = MaterialTheme.shapes.medium) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    Text(stringResource(R.string.sample_route), style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { replay++ }) { Text(stringResource(R.string.replay_sample)) }
                }
            }
        }
        if (engine.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
        // Location sits above zoom, which sits just above the attribution line at the right edge.
        Column(Modifier.align(Alignment.BottomEnd).offset { IntOffset(0, -controlsInset) }.padding(end = 12.dp, bottom = 56.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Phones: opens the live packets sheet (the iPhone map's "Show live packets" button).
            onShowPacketsSheet?.let { show ->
                Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 2.dp) {
                    IconButton(onClick = show) { Icon(Icons.Outlined.Sensors, stringResource(R.string.live_map_show_live_packets)) }
                }
            }
            Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 2.dp) {
                IconButton(onClick = { if (hasLocationPermission(context)) centerOnUser() else locationPermission.launch(LOCATION_PERMISSIONS) }, enabled = !locating) {
                    if (locating) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Outlined.MyLocation, stringResource(R.string.live_map_center_on_my_location))
                }
            }
            Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 2.dp) {
                Column {
                    IconButton(onClick = { engine.camera?.animate(CameraMove.ZoomIn) }) { Icon(Icons.Outlined.Add, stringResource(R.string.zoom_in)) }
                    HorizontalDivider(Modifier.width(32.dp).align(Alignment.CenterHorizontally))
                    IconButton(onClick = { engine.camera?.animate(CameraMove.ZoomOut) }) { Icon(Icons.Outlined.Remove, stringResource(R.string.zoom_out)) }
                }
            }
        }
        // Required CARTO/OpenStreetMap attribution: one line, bottom right (MapLibre's own logo is bottom left).
        // Google Maps draws its own logo and attribution.
        if (engine is MapLibreEngine) Surface(Modifier.align(Alignment.BottomEnd).offset { IntOffset(0, -controlsInset) }.padding(end = 8.dp, bottom = 6.dp), shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)) {
            Row {
                TextButton(onClick = { uriHandler.openUri("https://www.openstreetmap.org/copyright") }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.common_openstreetmap_attribution), style = MaterialTheme.typography.labelSmall)
                }
                TextButton(onClick = { uriHandler.openUri("https://carto.com/attributions") }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(stringResource(R.string.common_carto_attribution), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        // Node count centered just above the MapLibre logo (measured; falls back to bottom left).
        var countSize by remember { mutableStateOf(IntSize.Zero) }
        val gap = with(LocalDensity.current) { 4.dp.roundToPx() }
        val logo = engine.logoFrame
        Surface((if (logo != null && countSize != IntSize.Zero) Modifier.align(Alignment.TopStart).offset {
                IntOffset((logo.centerX() - countSize.width / 2).coerceAtLeast(gap), logo.top - gap - countSize.height)
            } else Modifier.align(Alignment.BottomStart).offset { IntOffset(0, -controlsInset) }.padding(start = 8.dp, bottom = 34.dp)).onSizeChanged { countSize = it },
            shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)) {
            Text(pluralStringResource(R.plurals.live_map_nodes, mapNodes.size, mapNodes.size), Modifier.padding(horizontal = 14.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
        }
        val preview = selectedNode
        if (preview != null && bottomObscuredFraction == 0f) {
            val leftPane = previewFold.offset
            val endClearance = if (leftPane == null) 64.dp else 12.dp
            val availableWidth = (leftPane ?: maxWidth) - endClearance - 12.dp
            val replayClearance = with(LocalDensity.current) { controlsInset.toDp() }
            val bottomClearance = replayClearance + if (maxHeight < 340.dp) 42.dp else 76.dp
            val availableHeight = (maxHeight - (previewTabletop.offset ?: 0.dp) - bottomClearance - 12.dp)
                .coerceAtMost(maxHeight * 0.55f)
            if (availableWidth > 0.dp && availableHeight > 0.dp) {
                MapNodePreview(
                    preview,
                    onDetails = { selectedNode = null; currentOnNode(preview.publicKey) },
                    onDismiss = { selectedNode = null },
                    modifier = Modifier.align(if (leftPane == null) Alignment.BottomStart else androidx.compose.ui.AbsoluteAlignment.BottomLeft)
                        .padding(horizontal = 12.dp)
                        .padding(bottom = bottomClearance)
                        .widthIn(max = minOf(360.dp, availableWidth))
                        .heightIn(max = availableHeight),
                )
            }
        }
        // Kept while sliding away, after the replay itself has been cleared.
        var lastReplay by remember { mutableStateOf(routeReplay) }
        if (routeReplay != null) lastReplay = routeReplay
        SlideUpVisibility(showsReplayControls, Modifier.align(Alignment.BottomCenter)) {
            lastReplay?.let { shown ->
                ReplayControls(
                    playing = replayPlaying || !replayReady, routes = shown.routes, selected = replayIndex, routeOnly = routeOnly,
                    onPlay = { replayStart = nextReplayStart() },
                    onLive = { replayActive = false; onExitReplay() },
                    // Another route waits for its own framing; the same one just restarts.
                    onRoute = { if (it == replayIndex) replayStart = nextReplayStart() else { replayReady = false; replayIndex = it } },
                    onRouteOnly = { routeOnly = !routeOnly },
                    modifier = Modifier.fillMaxWidth().heightIn(max = replayPanelMaxHeight).onSizeChanged { replayControlsHeight = it.height })
            }
        }
    }
    }
}

}

/**
 * The part of the map a replayed route must stay inside: clear of the region and filter
 * buttons (top), the zoom and location buttons (right), and the node count, logo and
 * attribution sitting on top of the replay controls (bottom). Shrunk proportionally when the
 * map is too small for all of it (landscape phones), so the camera always has room to frame.
 */
internal data class FramingInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal fun replayFramingInsets(width: Int, height: Int, controlsHeight: Int, density: Float, obscuredFraction: Float = 0f): FramingInsets {
    fun dp(value: Int) = (value * density).toInt()
    var left = maxOf(dp(24), (width * 0.06f).toInt())
    var right = dp(76)
    var top = dp(72)
    var bottom = controlsHeight + dp(72)
    // A packets sheet over the map: keep the route above it with a little room (iOS: the
    // obscured share plus 8%, at most 80% of the height).
    if (obscuredFraction > 0f) bottom = maxOf(bottom, (height * minOf(obscuredFraction + 0.08f, 0.8f)).toInt())
    val maxVertical = if (obscuredFraction > 0f) 0.92f else 0.8f
    if (left + right > width * 0.6f) { val scale = width * 0.6f / (left + right); left = (left * scale).toInt(); right = (right * scale).toInt() }
    if (top + bottom > height * maxVertical) { val scale = height * maxVertical / (top + bottom); top = (top * scale).toInt(); bottom = (bottom * scale).toInt() }
    return FramingInsets(left, top, right, bottom)
}

internal const val REPLAY_MAX_ZOOM = 14.0
internal const val REPLAY_POINT_ZOOM = 12.0
/** A route spanning less than half the clear area, both ways, is zoomed in to. */
private const val REPLAY_SMALL_SHARE = 0.5f

/**
 * Whether a replayed route (its points on screen, in pixels) needs the camera to move: when any
 * point is outside the clear area, or the route is so small there that it's hard to follow
 * (under half the area both ways, or a lone point while zoomed far out). Routes
 * already framed at street level are left alone.
 */
internal fun replayNeedsFraming(points: List<Pair<Float, Float>>, width: Int, height: Int, insets: FramingInsets, zoom: Double): Boolean {
    if (points.isEmpty()) return false
    val left = insets.left.toFloat(); val top = insets.top.toFloat()
    val right = (width - insets.right).toFloat(); val bottom = (height - insets.bottom).toFloat()
    if (points.any { (x, y) -> x < left || x > right || y < top || y > bottom }) return true
    if (points.size == 1) return zoom < REPLAY_POINT_ZOOM - 2
    if (zoom >= REPLAY_MAX_ZOOM) return false
    val spanX = points.maxOf { it.first } - points.minOf { it.first }
    val spanY = points.maxOf { it.second } - points.minOf { it.second }
    return spanX < (right - left) * REPLAY_SMALL_SHARE && spanY < (bottom - top) * REPLAY_SMALL_SHARE
}

@Composable
private fun MapLoadError.describe(): String = when (this) {
    // A refusal usually means this copy's signing certificate isn't on the map key: name it.
    is MapLoadError.Refused -> stringResource(R.string.map_error_refused, status, LocalContext.current.let { context ->
        remember { runCatching { org.nodescope.android.app.AppIdentity.fingerprint(org.nodescope.android.app.AppIdentity.signingSha1(context)) }.getOrDefault("unavailable") }
    })
    is MapLoadError.ServerProblem -> stringResource(R.string.map_error_server, status)
    is MapLoadError.Http -> stringResource(R.string.map_error_http, status)
    MapLoadError.Unreachable -> stringResource(R.string.map_error_unreachable)
    MapLoadError.TimedOut -> stringResource(R.string.map_error_timeout)
    MapLoadError.SecureConnection -> stringResource(R.string.map_error_secure)
    is MapLoadError.Other -> message
}

/** A non-interactive group title inside a dropdown menu. */
@Composable
internal fun MenuSectionHeader(title: String) {
    Text(title, Modifier.padding(horizontal = 16.dp, vertical = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Slides in from the bottom edge (outside any Row/Column scope, which have their own overloads). */
@Composable
private fun SlideUpVisibility(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(visible, modifier, enter = slideInVertically(tween(250)) { it }, exit = slideOutVertically(tween(200)) { it }) { content() }
}

/** iOS replay controls: Replay / Play again with Live, then route choice and Route only. */
@Composable
internal fun ReplayControls(playing: Boolean, routes: List<ReplayRoute>, selected: Int, routeOnly: Boolean,
    onPlay: () -> Unit, onLive: () -> Unit, onRoute: (Int) -> Unit, onRouteOnly: () -> Unit, modifier: Modifier = Modifier) {
    // The app's mesh, lined up with the navigation bar below it, as on the other bars.
    Surface(modifier.meshPageBackground(), color = androidx.compose.ui.graphics.Color.Transparent) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.live_map_route_replay), style = MaterialTheme.typography.titleSmall)
                    Text(if (playing) stringResource(R.string.live_map_playing_live_routes_paused) else stringResource(R.string.live_map_finished_live_routes_paused),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onLive) { Icon(Icons.Outlined.Close, stringResource(R.string.live_map_exit_replay_and_return_to_live)) }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onPlay) {
                    Icon(Icons.Outlined.Replay, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text(if (playing) stringResource(R.string.live_map_restart) else stringResource(R.string.live_map_play_again))
                }
                // Routes are named by the observer that heard them, as in packet details.
                val options = remember(routes) { routes.map { it.option ?: org.nodescope.android.feature.packets.RouteOption(emptyList(), hops = it.hops) } }
                if (routes.size > 1) org.nodescope.android.feature.packets.RoutePicker(options, selected, onRoute, Modifier.widthIn(max = 320.dp), allowsAll = true)
                else options.getOrNull(selected)?.let { option ->
                    Text(listOfNotNull(option.heardBy.firstOrNull()?.observer, pluralStringResource(R.plurals.live_map_route_hops, option.hops, option.hops)).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilterChip(selected = routeOnly, onClick = onRouteOnly, label = { Text(stringResource(R.string.live_map_route_nodes_only)) },
                    leadingIcon = { Icon(if (routeOnly) Icons.Outlined.Check else Icons.Outlined.Hub, null, Modifier.size(18.dp)) })
                TextButton(onClick = onLive) { Text(stringResource(R.string.live_map_return_to_live)) }
            }
        }
    }
}

/** Explicit debug-only synthetic fixture, never mixed into analyzer data. */
fun mapLabSnapshot(): AnalyzerSnapshot {
    val points = listOf(Coordinate(30.2672, -97.7431), Coordinate(30.30, -97.72), Coordinate(30.33, -97.68))
    return AnalyzerSnapshot(points.mapIndexed { index, point ->
        MeshNode("sample-$index", "Sample node ${index + 1}", "repeater", point.latitude, point.longitude, "2026-01-01T00:00:00Z")
    }, 3, emptyMap(), MapDefaults(listOf(30.30, -97.72), 11.0))
}

internal fun regionSpan(region: RegionCoordinate): Pair<Double, Double> {
    val radius = region.radiusKm?.takeIf { it.isFinite() && it > 0 }?.coerceAtMost(2000.0) ?: 45.0
    val latitude = ((radius * 2.4) / 111).coerceAtLeast(0.15)
    return latitude to (latitude / kotlin.math.cos(Math.toRadians(region.lat)).coerceAtLeast(0.2))
}

/** The map picker: CARTO's three styles and, in builds with a key, Google's four map types. */
@Composable
internal fun MapLayersMenu(expanded: Boolean, onDismiss: () -> Unit, choice: MapProviderChoice, darkTheme: Boolean,
    onChoose: (MapProviderChoice) -> Unit) {
    val mode = choice.cartoStyle(darkTheme)
    DropdownMenu(expanded, onDismiss) {
        val google = googleMapsAvailable(LocalContext.current)
        // Grouped by provider when there is more than one.
        if (google) MenuSectionHeader(stringResource(R.string.map_provider_carto))
        listOf(R.string.standard, R.string.light, R.string.dark).forEachIndexed { index, label ->
            val chosen = choice.provider == MapProvider.CARTO && mode == index
            DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                onChoose(choice.copy(provider = MapProvider.CARTO, cartoStyle = index))
            }, trailingIcon = { if (chosen) Icon(Icons.Outlined.Check, null) })
        }
        if (google) {
            HorizontalDivider()
            MenuSectionHeader(stringResource(R.string.map_provider_google))
            listOf(GoogleMapType.MAP to R.string.google_map, GoogleMapType.SATELLITE to R.string.google_satellite,
                GoogleMapType.TERRAIN to R.string.google_terrain, GoogleMapType.HYBRID to R.string.google_hybrid).forEach { (type, label) ->
                val chosen = choice.provider == MapProvider.GOOGLE && choice.googleType == type
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                    onChoose(choice.copy(provider = MapProvider.GOOGLE, googleType = type))
                }, trailingIcon = { if (chosen) Icon(Icons.Outlined.Check, null) })
            }
        }
    }
}
