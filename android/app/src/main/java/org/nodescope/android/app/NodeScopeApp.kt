package org.nodescope.android.app

import androidx.glance.appwidget.updateAll

import org.nodescope.android.core.design.UiText

import org.nodescope.android.feature.learn.*
import androidx.lifecycle.createSavedStateHandle

import androidx.compose.ui.draw.clip
import org.nodescope.android.core.design.meshPageBackground
import androidx.compose.ui.graphics.Color
import org.nodescope.android.core.design.PaneShape
import org.nodescope.android.core.design.PaneGap
import org.nodescope.android.core.design.LocalWideLayout
import androidx.compose.foundation.background
import androidx.compose.animation.AnimatedContentScope
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavBackStackEntry
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import org.nodescope.android.feature.candidatesites.resume
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import org.nodescope.android.core.storage.NodeLibrary
import org.nodescope.android.core.storage.SavedKind
import org.nodescope.android.core.model.NodeScopeLink
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.*
import androidx.navigation.toRoute
import kotlinx.serialization.Serializable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.nodescope.android.R
import org.nodescope.android.core.network.SessionState
import org.nodescope.android.core.network.LiveFeedState
import org.nodescope.android.feature.packets.PacketScreen
import org.nodescope.android.feature.packets.PacketDetailScreen
import org.nodescope.android.feature.packets.MessagePacketScreen
import org.nodescope.android.feature.packets.PacketDetailViewModel
import org.nodescope.android.feature.packets.routeSubchains
import org.nodescope.android.feature.packets.HeardPath
import org.nodescope.android.feature.packets.RouteHearing
import org.nodescope.android.feature.packets.RouteOption
import org.nodescope.android.feature.packets.mergeRouteOptions
import org.nodescope.android.feature.packets.receivers
import org.nodescope.android.feature.packets.routeOptions
import androidx.compose.ui.text.style.TextOverflow
import org.nodescope.android.core.storage.AppPreferences
import org.nodescope.android.feature.explore.*
import org.nodescope.android.feature.map.*
import org.nodescope.android.feature.onboarding.OnboardingScreen
import org.nodescope.android.feature.onboarding.SourceScreen
import org.nodescope.android.feature.settings.*
import androidx.lifecycle.viewmodel.compose.viewModel
import org.nodescope.android.core.model.AnalyzerSelection
import org.nodescope.android.core.network.BrowseRepository
import org.nodescope.android.core.storage.MonitoredChannelStore
import org.nodescope.android.feature.channels.*
import org.nodescope.android.core.model.AnalyzerSourceChoices
import org.nodescope.android.core.network.normalizeHost
import org.nodescope.android.feature.coverage.PlannerRadioDefault
import org.nodescope.android.feature.observers.*
import org.nodescope.android.feature.nodes.*

@Serializable sealed interface TopLevelRoute
@Serializable data object MapRoute : TopLevelRoute
@Serializable data object ExploreRoute : TopLevelRoute
@Serializable data object ChannelsRoute : TopLevelRoute
@Serializable data object ObserversRoute : TopLevelRoute
@Serializable data object SettingsRoute : TopLevelRoute

/**
 * A destination with an opaque background. While navigating, the old and new screen are both
 * drawn for a frame or two (longer when leaving the map); transparent screens showed each
 * other through during that overlap ("ghosting"), so each now covers what's beneath it.
 */
private inline fun <reified T : Any> NavGraphBuilder.screen(noinline content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit) {
    composable<T> { entry ->
        val scope = this
        val background = when (T::class) {
            MapRoute::class, MapLabRoute::class, NodeAnalyticsRoute::class, LinkProfileRoute::class, EstimatedCoverageRoute::class -> Modifier.background(MaterialTheme.colorScheme.background)
            SettingsRoute::class, AboutRoute::class, GlossaryRoute::class -> Modifier.meshPageBackground(subdued = false)
            else -> Modifier.meshPageBackground()
        }
        Box(Modifier.fillMaxSize().then(background)) { scope.content(entry) }
    }
}

/**
 * Screen transitions. Switching tabs is instant, as on iOS and in Google's apps, and so is
 * any change to or from the map: MapLibre draws into its own surface, which can't fade, so
 * during a cross-fade its markers stayed drawn over the next screen ("ghosting"). Other
 * screen changes get a short fade instead of Navigation's 700 ms default.
 */
private fun NavBackStackEntry.isTab() = Destination.entries.any { destination.hasRoute(it.route::class) }
private fun NavBackStackEntry.isMap() = destination.hasRoute(MapRoute::class) || destination.hasRoute(LinkProfileRoute::class)
private fun instant(from: NavBackStackEntry, to: NavBackStackEntry) = (from.isTab() && to.isTab()) || from.isMap() || to.isMap()
private fun screenEnter(from: NavBackStackEntry, to: NavBackStackEntry): EnterTransition =
    if (instant(from, to)) EnterTransition.None else fadeIn(tween(180))
private fun screenExit(from: NavBackStackEntry, to: NavBackStackEntry): ExitTransition =
    if (instant(from, to)) ExitTransition.None else fadeOut(tween(180))

enum class Destination(val title: Int, val icon: ImageVector, val route: TopLevelRoute) {
    MAP(R.string.map, Icons.Outlined.Map, MapRoute),
    EXPLORE(R.string.explore, Icons.Outlined.Explore, ExploreRoute),
    CHANNELS(R.string.channels, Icons.Outlined.Forum, ChannelsRoute),
    OBSERVERS(R.string.observers, Icons.Outlined.Sensors, ObserversRoute),
    SETTINGS(R.string.settings, Icons.Outlined.Settings, SettingsRoute),
}
@Serializable data class NodeRoute(val publicKey: String, val refreshOnOpen: Boolean = false, val openedFromNodeVision: Boolean = false)
@Serializable data class NodeAnalyticsRoute(val publicKey: String)
@Serializable data object NodePlannerRoute
@Serializable data class EstimatedCoverageRoute(val studyId: String? = null, val linkSeed: String? = null, val planId: String? = null,
    /** A recovery draft to resume. */
    val draftId: String? = null)
@Serializable data object UnfinishedStudiesRoute
@Serializable data object CandidateSitesRoute
/** Saved studies and candidate sites; [kind] narrows the list to one tool's studies (its Open button). */
@Serializable data class SavedPlansRoute(val kind: String? = null)
/** One study plan; [filter] is the type filter it opens with. */
@Serializable data class StudyPlanRoute(val planId: String, val filter: String = "ALL")
/** [publicKey] is set when opened from a node's page; Explore opens it empty to look a node up. */
@Serializable data class NodeCheckRoute(val publicKey: String? = null)
@Serializable data class LinkProfileRoute(
    val studyId: String? = null, val planId: String? = null, val draftId: String? = null,
    val originLatitude: String? = null, val originLongitude: String? = null,
    val targetLatitude: String? = null, val targetLongitude: String? = null,
    val targetName: String? = null, val targetKey: String? = null,
)
@Serializable data object SourceRoute
@Serializable data object MeshRoamingRoute
@Serializable data object PacketRoute
@Serializable data class PacketDetailRoute(val groupId: String)
@Serializable data object DiagnosticsRoute
@Serializable data class CoreScopeAccountRoute(val watchKey: String? = null, val watchName: String? = null)
@Serializable data object FavoritesRoute
@Serializable data object MyNodesRoute
@Serializable data object StorageRoute
@Serializable data object AboutRoute
@Serializable data object GlossaryRoute
@Serializable data class MessagePacketRoute(val hash: String, val sender: String = "", val text: String = "")
@Serializable data object MapLabRoute
@Serializable data class ChannelRoute(val id: String, val name: String)
@Serializable data object AddChannelRoute
@Serializable data class ObserverRoute(val id: String, val name: String)

@Composable
fun NodeScopeApp(model: AppViewModel, preferences: AppPreferences) {
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) {
        model.recordBackground()
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_START) {
        model.refreshBeaconAfterBackground()
    }
    var travelForeground by remember { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { travelForeground = true }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_PAUSE) { travelForeground = false }
    val travelContext = LocalContext.current
    val sources by model.sources.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val error by model.writeError.collectAsStateWithLifecycle()
    LaunchedEffect(travelForeground, preferences.onboarded, preferences.roamingTravel.enabled,
        preferences.roamingTravel.home, preferences.host, sources) {
        if (travelForeground && preferences.onboarded && preferences.roamingTravel.enabled && preferences.roamingTravel.home != null) {
            val fix = org.nodescope.android.feature.map.currentLocation(travelContext, useCached = false)
                as? org.nodescope.android.feature.map.LocationResult.Found
            if (fix != null) {
                try {
                    model.evaluateTravelLocation(org.nodescope.android.core.model.RoamingFix(fix.coordinate, fix.accuracyMeters))
                } catch (e: java.io.IOException) {
                    model.dismissTravelSuggestion()
                }
            } else {
                model.dismissTravelSuggestion()
            }
        }
    }
    if (!preferences.onboarded) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().meshPageBackground().safeDrawingPadding()) {
                OnboardingScreen(sources, preferences.savedHost, saving, error?.asString(), { model.selectSource(it) }, model.sourceIcons)
            }
        }
    } else {
        val sourceStatus by model.sourceStatus.collectAsStateWithLifecycle()
        val selectedHost = runCatching { org.nodescope.android.core.network.normalizeHost(preferences.host).lowercase() }
            .getOrDefault(preferences.host.lowercase())
        val widgetContext = LocalContext.current.applicationContext
        val widgetAccount = org.nodescope.android.core.storage.AccountSelectionStore.shared(widgetContext).activeId(selectedHost)
        LaunchedEffect(selectedHost, sourceStatus.host, sourceStatus.ready, sourceStatus.beacon != null, widgetAccount) {
            val widgetStore = org.nodescope.android.widget.MyNodesWidgetStore(widgetContext)
            widgetStore.invalidateAccess()
            if (sourceStatus.host == selectedHost && sourceStatus.ready) {
                widgetStore.verifySource(selectedHost.takeIf { sourceStatus.beacon == null })
            }
            if (org.nodescope.android.widget.MyNodesWidgetStore.widgetIds(widgetContext).isNotEmpty()) {
                org.nodescope.android.widget.MyNodesPrototypeWidget().updateAll(widgetContext)
            }
        }
        if (!(sourceStatus.host == selectedHost && sourceStatus.ready)) {
            SourceCheck(sourceStatus.error.takeIf { sourceStatus.host == selectedHost },
                onRetry = model::retrySourceDetection, onChooseAnother = model::chooseAnotherSource,
                onReturnHome = if (preferences.visitingHost != null) model::returnFromRoaming else null)
            return
        }
        val liveActions = remember(model) {
            org.nodescope.android.core.design.LiveFeedActions(model::setLiveFeedDemand, model::refreshBeaconObservers, model::retryBeaconMetadata)
        }
        key(preferences.host, sourceStatus.backendType) { CompositionLocalProvider(
            org.nodescope.android.core.design.LocalBeaconSource provides (sourceStatus.beacon != null),
            org.nodescope.android.core.design.LocalBeaconBackend provides sourceStatus.beacon,
            org.nodescope.android.core.design.LocalLiveFeedActions provides liveActions) {
            val rawState by model.state.collectAsStateWithLifecycle()
            // Preferences and session emit separately: never expose a previous selection's data.
            val state = rawState.takeIf { it.selection?.host == preferences.host && it.selection.region == preferences.region }
                ?: SessionState(loading = true)
            val rawLive by model.live.collectAsStateWithLifecycle()
            // Read only inside the provider, so each packet doesn't recompose the whole app shell.
            val live = { rawLive.takeIf { it.selection?.host == preferences.host && it.selection.region == preferences.region } ?: LiveFeedState() }
            val sourceChangedAt by model.sourceChangedAt.collectAsStateWithLifecycle()
            val pendingLink by model.pendingLink.collectAsStateWithLifecycle()
            val pendingImport by model.pendingImport.collectAsStateWithLifecycle()
            pendingImport?.let { uri -> org.nodescope.android.feature.candidatesites.ImportPackageSheet(uri, model::importHandled) }
            val pendingSwitch by model.pendingSourceSwitch.collectAsStateWithLifecycle()
            pendingSwitch?.let { pending ->
                AlertDialog(onDismissRequest = model::cancelSourceSwitch, title = { Text(stringResource(R.string.app_unsaved_work_couldn_t_be_kept)) },
                    text = {
                        Text(stringResource(R.string.app_unsaved_studies_switch_message, pending.affected.joinToString()))
                    },
                    confirmButton = { TextButton(onClick = { model.selectSource(pending.input, pending.onSaved) }) { Text(stringResource(R.string.retry)) } },
                    dismissButton = {
                        Row {
                            TextButton(onClick = model::cancelSourceSwitch) { Text(stringResource(R.string.common_cancel)) }
                            TextButton(onClick = { model.selectSource(pending.input, pending.onSaved, keepDrafts = false) }) {
                                Text(stringResource(R.string.app_switch_without_saving), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    })
            }
            val selectedSource = sources.firstOrNull { source ->
                runCatching { normalizeHost(source.host) }.getOrNull().equals(preferences.host, true)
            }
            val roamingSuggestion by model.roamingSuggestion.collectAsStateWithLifecycle()
            val roamingError by model.roamingError.collectAsStateWithLifecycle()
            val homeName = sources.firstOrNull { it.host.equals(preferences.homeHost, true) }?.name ?: preferences.homeHost
            val visitViewport = preferences.visitingArea?.viewport ?: selectedSource?.viewport ?:
                selectedSource?.locationCoordinate?.takeIf { preferences.visitingHost != null }?.let {
                    org.nodescope.android.core.model.RegionCoordinate(it.latitude, it.longitude, 45.0)
                }
            AppShell(preferences, state, model::setRegion, { model.refresh(); model.reconnectLive() }, model::setAppearance, model::selectDestination,
                sourceScreen = { onDone -> SourceScreen(sources, preferences.homeHost, saving, error?.asString(), { host -> model.selectSource(host, onDone) }, model.sourceIcons) },
                roamingScreen = { org.nodescope.android.feature.roaming.MeshRoamingScreen(model, preferences) },
                roamingStatus = {
                    org.nodescope.android.feature.roaming.MeshRoamingStatus(
                        homeName, preferences.visitingHost?.let { selectedSource?.name ?: it },
                        roamingSuggestion, saving, roamingError, model::returnFromRoaming,
                        { model.tryRoamingSource(it, manual = false) }, model::dismissTravelSuggestion,
                    )
                },
                feed = live, onReconnect = model::reconnectLive, browse = model.browse, monitoredChannels = { model.monitoredChannels },
                onLiveFeedDemand = model::setLiveFeedDemand,
                diagnostics = model.diagnostics, cacheStorage = model.cacheStorage, myNodesRepositories = model::myNodesRepositories, myNodesSnapshots = model.myNodesSnapshots, sourceChangedAt = sourceChangedAt,
                pendingLink = pendingLink, onLinkHandled = model::linkHandled, sourceSessionId = sourceStatus.session.id, onDistanceUnit = model::setDistanceUnit, onBackgroundTexture = model::setBackgroundTexture,
                sourceName = selectedSource?.name, sourceViewport = visitViewport,
                sourceCountry = selectedSource?.country,
                otherSourceNames = sources.associate { runCatching { normalizeHost(it.host).lowercase() }.getOrDefault(it.host) to it.name })
        } }
    }
}

/** Shown until the selected analyzer is identified as CoreScope or Beacon (iOS app root). */
@Composable
private fun SourceCheck(error: UiText?, onRetry: () -> Unit, onChooseAnother: () -> Unit,
                        onReturnHome: (() -> Unit)? = null) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().meshPageBackground().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (error == null) {
                CircularProgressIndicator()
                Text(stringResource(R.string.app_checking_analyzer_source), color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Icon(Icons.Outlined.CloudOff, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.app_couldn_t_identify_this_server), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                Text(error.asString(), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                if (onReturnHome != null) TextButton(onClick = onReturnHome) { Text(stringResource(R.string.roaming_return_home)) }
                TextButton(onClick = onChooseAnother) { Text(stringResource(R.string.app_choose_another_source)) }
            }
        }
    }
}

/** Settings → Support development opens this page in the browser. */
const val SUPPORT_URL = "https://buymeacoffee.com/anieto"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppShell(
    preferences: AppPreferences, state: SessionState,
    onRegion: (String?) -> Unit, onRefresh: () -> Unit,
    onAppearance: (org.nodescope.android.core.storage.Appearance) -> Unit,
    onDestination: (String) -> Unit,
    sourceScreen: @Composable (() -> Unit) -> Unit,
    feed: () -> LiveFeedState = { LiveFeedState() }, onReconnect: () -> Unit = {}, nodeLibrary: NodeLibrary? = null,
    browse: BrowseRepository? = null, monitoredChannels: () -> MonitoredChannelStore? = { null },
    sourceViewport: org.nodescope.android.core.model.RegionCoordinate? = null,
    sourceName: String? = null,
    sourceCountry: String? = null,
    diagnostics: org.nodescope.android.core.network.AnalyzerDiagnostics? = null,
    cacheStorage: org.nodescope.android.core.storage.CacheStorage? = null, sourceChangedAt: Long? = null,
    myNodesRepositories: (() -> org.nodescope.android.core.storage.MyNodesRepositories)? = null,
    myNodesSnapshots: org.nodescope.android.core.storage.MyNodesSnapshotStore? = null,
    pendingLink: PendingLink? = null, onLinkHandled: (Long) -> Unit = {},
    sourceSessionId: java.util.UUID? = null,
    onDistanceUnit: (org.nodescope.android.core.storage.DistanceUnit) -> Unit = {},
    onBackgroundTexture: (Boolean) -> Unit = {},
    otherSourceNames: Map<String, String> = emptyMap(),
    roamingScreen: (@Composable () -> Unit)? = null,
    roamingStatus: @Composable () -> Unit = {},
    onLiveFeedDemand: (java.util.UUID, String, org.nodescope.android.core.network.LiveFeedDemand?) -> Unit = { _, _, _ -> },
) {
    val context = LocalContext.current
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    // The live feed changes several times a second. The shell reads it through this State, so a new
    // packet recomposes only the screens that show packets: rebuilding the shell (and with it the
    // navigation graph, which is keyed on its builder) on every packet made the map's animation hitch.
    val feedProvider by rememberUpdatedState(feed)
    val currentSourceCountry by rememberUpdatedState(sourceCountry)
    val currentAnalyzerHost by rememberUpdatedState(preferences.host)

    fun plannerRadioDefault(feed: LiveFeedState): PlannerRadioDefault {
        val radios = feed.takeIf { it.selection?.host.equals(currentAnalyzerHost, ignoreCase = true) }
            ?.observers.orEmpty().map { it.radio }
        val region = AnalyzerSourceChoices(emptyList()).userCountry
        return PlannerRadioDefault.resolve(radios, currentSourceCountry, region)
    }
    val liveFeed = remember { derivedStateOf { feedProvider() } }
    val library = nodeLibrary ?: remember(preferences.host) { NodeLibrary.forAnalyzer(context, preferences.host) }
    LaunchedEffect(preferences.host, library.state.favorites) {
        org.nodescope.android.widget.MyNodesWidgetStore(context).invalidateAccess()
    }
    LaunchedEffect(preferences.host, preferences.backgroundTexture, library.state.favorites) {
        if (org.nodescope.android.widget.MyNodesWidgetStore.widgetIds(context).isNotEmpty()) {
            org.nodescope.android.widget.MyNodesPrototypeWidget().updateAll(context)
        }
    }
    val nav = rememberNavController()
    fun navigateToNode(key: String, watchedNode: Boolean, openedFromNodeVision: Boolean = false) {
        (state.snapshot?.nodes?.firstOrNull { it.publicKey == key } ?: library.node(key))?.let(library::viewed)
        nav.navigate(NodeRoute(key, refreshOnOpen = watchedNode, openedFromNodeVision = openedFromNodeVision)) {
            // Discard any old detail and its back-stack ViewModel, even on a same-node tap.
            if (watchedNode) popUpTo(Destination.EXPLORE.route)
        }
    }
    fun openNode(key: String) = navigateToNode(key, watchedNode = false)
    val initialTab = remember { Destination.entries.firstOrNull { it.name == preferences.destination } ?: Destination.MAP }
    val entry by nav.currentBackStackEntryAsState()
    var currentTab by rememberSaveable { mutableStateOf(initialTab.name) }
    /** Per-tab count of reselections, so a tab screen can return to its top level. */
    var tabResets by rememberSaveable { mutableStateOf(IntArray(Destination.entries.size)) }
    var focusedNode by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedPosition by rememberSaveable { mutableStateOf<List<Double>?>(null) }
    val isRoot = entry == null || Destination.entries.any { entry!!.destination.hasRoute(it.route::class) }
    LaunchedEffect(entry) {
        Destination.entries.firstOrNull { entry?.destination?.hasRoute(it.route::class) == true }?.let {
            currentTab = it.name
        }
    }
    fun selectTab(destination: Destination) {
        // Reselecting the current tab returns to its top level (as on iOS) and otherwise does
        // nothing: re-navigating to the showing tab rebuilt the screen, and on the map that
        // destroyed the MapView under it (blank map, then a crash).
        // Channels and Observers keep their open detail inside the screen rather than on the back
        // stack, so they're also told to return to their list.
        if (currentTab == destination.name && (isRoot || nav.popBackStack(destination.route, false))) {
            tabResets = tabResets.copyOf().also { it[destination.ordinal]++ }
            return
        }
        currentTab = destination.name
        onDestination(destination.name)
        nav.navigate(destination.route) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    // What's New: once per update with highlights, recorded as soon as it is shown so it never repeats.
    val contentLanguage = stringResource(R.string.content_language)
    val whatsNewReleases = remember(contentLanguage) { org.nodescope.android.feature.settings.WhatsNew.load(context, contentLanguage) }
    val whatsNewHistory = remember(whatsNewReleases) {
        org.nodescope.android.feature.settings.WhatsNew.history(whatsNewReleases, org.nodescope.android.BuildConfig.VERSION_NAME)
    }
    var whatsNew by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var whatsNewFromSettings by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val store = (context.applicationContext as NodeScopeApplication).container.preferences
        val lastSeen = store.takeWhatsNewLastSeen(org.nodescope.android.BuildConfig.VERSION_NAME)
        val pending = org.nodescope.android.feature.settings.WhatsNew.pending(whatsNewReleases, lastSeen, org.nodescope.android.BuildConfig.VERSION_NAME)
        if (pending.isNotEmpty()) { whatsNewFromSettings = false; whatsNew = pending.map { it.version } }
    }
    fun openFeature(feature: org.nodescope.android.feature.settings.AppFeature) {
        // Node Planner's tools sit under Explore → Node Planner, as when tapped there.
        selectTab(Destination.EXPLORE)
        when (feature) {
            org.nodescope.android.feature.settings.AppFeature.nodeCheck -> nav.navigate(NodeCheckRoute())
            org.nodescope.android.feature.settings.AppFeature.nodePlanner -> nav.navigate(NodePlannerRoute)
            org.nodescope.android.feature.settings.AppFeature.estimatedCoverage -> { nav.navigate(NodePlannerRoute); nav.navigate(EstimatedCoverageRoute()) }
            org.nodescope.android.feature.settings.AppFeature.linkProfile -> { nav.navigate(NodePlannerRoute); nav.navigate(LinkProfileRoute()) }
            org.nodescope.android.feature.settings.AppFeature.savedPlans -> { nav.navigate(NodePlannerRoute); nav.navigate(SavedPlansRoute()) }
        }
    }
    whatsNew?.let { versions ->
        org.nodescope.android.feature.settings.WhatsNewDialog(whatsNewReleases.filter { it.version in versions }.sortedWith { a, b ->
            org.nodescope.android.feature.settings.WhatsNew.compare(b.version, a.version) }, onDismiss = { whatsNew = null }, onOpen = ::openFeature,
            showsSettingsHint = !whatsNewFromSettings)
    }
    val selection = AnalyzerSelection(preferences.host, preferences.region)
    var replay by remember { mutableStateOf<RouteReplay?>(null) }
    // Explore's "Observers online" opens Observers filtered to recently active ones.
    var observerActiveRequest by remember { mutableStateOf<Long?>(null) }
    /** Explore's "Active nodes" opens the map filtered to the last 15 minutes (iOS). */
    var showActiveNodes by remember { mutableStateOf(false) }
    // A packet picked in the map's live packets panel that has no route to replay; a packet
    // with a route is highlighted through `replay` instead, so the panel always matches the map.
    var panelPacket by remember { mutableStateOf<String?>(null) }
    // Every node, whatever region is selected, so a replay can follow a packet out of the region
    // instead of jumping from its last hop there straight to each observer beyond it (iOS).
    val fieldCatalog = (LocalContext.current.applicationContext as NodeScopeApplication).container.fieldCatalog
    var replayNodes by remember(preferences.host) { mutableStateOf<Map<String, org.nodescope.android.core.model.MeshNode>>(emptyMap()) }
    var replayStartJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val replayScope = rememberCoroutineScope()
    fun placedRoutes(routes: List<RouteOption>): List<ReplayRoute> {
        val nodes = state.snapshot?.nodes.orEmpty()
        val regional = nodes.associateBy { it.publicKey.lowercase() }
        val scoped = org.nodescope.android.core.model.regionCodes(preferences.region) != null
        val observers = liveFeed.value.observers
        return routes.map { route ->
            val routeNodes = route.keys.mapNotNull { key ->
                regional[key.lowercase()] ?: replayNodes[key.lowercase()].takeIf { scoped }
            }
            val outsidePoints = routeNodes.filter { it.publicKey.lowercase() !in regional }.mapNotNull { it.coordinate }.toSet()
            // The replay ends with the hop from the last located node to each observer that heard this path.
            val receivers = route.receivers(observers)
            val outsideNames = route.heardBy.filter { scoped && it.region != null &&
                !org.nodescope.android.core.model.regionIncludes(preferences.region, it.region) }.map { it.observer.lowercase() }.toSet()
            val outsideReceivers = receivers.filter { it.first.lowercase() in outsideNames }.map { it.second }.toSet()
            val chains = routeSubchains(route.keys, routeNodes)
            val last = chains.lastOrNull()?.lastOrNull()
            val finalHops = if (last == null) emptyList() else receivers.map { it.second }.filter { it != last }.map { listOf(last, it) }
            val endsInGap = route.keys.lastOrNull()?.let { key -> routeNodes.none { it.publicKey.equals(key, true) && it.coordinate != null } } == true
            ReplayRoute(chains + finalHops, routeNodes, route.hops, route, receivers, nodeChains = chains,
                outsidePoints = outsidePoints, outsideReceivers = outsideReceivers, endsInGap = endsInGap)
        }
    }
    /** What a replayed packet carried: the live feed's copy (CoreScope), its fetched detail (Beacon), or a message screen's. */
    fun replayPacket(hash: String?, detail: org.nodescope.android.core.model.PacketDetail? = null,
        sender: String? = null, text: String? = null): org.nodescope.android.feature.map.ReplayPacket? {
        val live = hash?.takeIf(String::isNotBlank)?.let { wanted ->
            liveFeed.value.packets.filter { it.hash == wanted }.maxByOrNull { org.nodescope.android.feature.packets.observedAt(it) }
        }
        val message = detail?.decryptedMessage
        if (hash.isNullOrBlank() && live == null && detail == null) return null
        return org.nodescope.android.feature.map.ReplayPacket(
            hash = hash ?: live?.hash ?: detail?.packet?.hash,
            observedAt = live?.let { org.nodescope.android.feature.packets.observedAt(it) }
                ?: org.nodescope.android.core.model.parseInstant(detail?.packet?.timestamp)?.toEpochMilli(),
            snr = live?.snr, rssi = live?.rssi,
            sender = sender ?: message?.sender,
            text = text ?: message?.content ?: live?.payloadText,
            channel = live?.payloadChannel,
        )
    }
    /** A CoreScope transmission group's packet hash (Beacon list ids are already hashes). */
    fun groupHash(id: String): String = org.nodescope.android.feature.packets.groupTransmissions(liveFeed.value.visiblePackets, null, liveFeed.value.observers)
        .firstOrNull { it.id == id }?.latest?.hash?.takeIf(String::isNotBlank) ?: id
    fun startReplay(routes: List<RouteOption>, selected: Int, packetId: String? = null,
        packet: org.nodescope.android.feature.map.ReplayPacket? = null) {
        // Every route together unless one was chosen (a packet details route picker), so a replay
        // shows how the packet spread rather than one observer's part of it (iOS).
        val all = org.nodescope.android.feature.map.ALL_ROUTES
        val initial = if (routes.size > 1 && selected == all) all else selected.takeIf { it in routes.indices } ?: 0
        panelPacket = null
        selectTab(Destination.MAP)
        replayStartJob?.cancel()
        val host = preferences.host
        val regional = state.snapshot?.nodes.orEmpty().mapTo(HashSet()) { it.publicKey.lowercase() }
        val leavesLoaded = org.nodescope.android.core.model.regionCodes(preferences.region) != null &&
            routes.any { route -> route.keys.any { it.lowercase() !in regional && it.lowercase() !in replayNodes } }
        if (!leavesLoaded) {
            replay = RouteReplay(System.nanoTime(), placedRoutes(routes), initial, packetId, routes, packet)
            return
        }
        // Load the nodes beyond the region first (from cache when it has them); on failure the
        // replay plays with what it has.
        replayStartJob = replayScope.launch {
            runCatching { fieldCatalog.nodes(host) }.getOrNull()?.takeIf { host == preferences.host }?.let { catalog ->
                replayNodes = catalog.value.associateBy { it.publicKey.lowercase() }
            }
            if (host != preferences.host) return@launch
            replay = RouteReplay(System.nanoTime(), placedRoutes(routes), initial, packetId, routes, packet)
        }
    }
    // Live-list rows carry only the routes the app has seen: one per observer report on the
    // socket, and just one for "Recent" rows loaded from history (the REST feed is one row per
    // packet). The packet's full observation list fills in the rest, as its details screen does.
    val routeScope = rememberCoroutineScope()
    var routeLookup by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var lookingUp by remember { mutableStateOf<String?>(null) }
    /** Server-decrypted text for the packet whose routes were looked up (Beacon), keyed by its list id. */
    var lookedUpMessage by remember { mutableStateOf<Pair<String, org.nodescope.android.core.model.DecryptedPacketMessage>?>(null) }
    // Reselecting the Map tab returns it to live (iOS): no replay, highlighted node or route lookup.
    org.nodescope.android.core.design.OnTabReset(tabResets[Destination.MAP.ordinal]) {
        routeLookup?.cancel(); routeLookup = null; lookingUp = null
        replay = null; panelPacket = null; focusedNode = null; focusedPosition = null
    }
    /** A packet's distinct routes from its full observation list, limited to the selected region. */
    suspend fun packetDetailOrNull(host: String, hash: String) =
        browse?.let { repository -> runCatching { repository.packetDetail(host, hash) }.getOrNull() }
    fun routesOf(detail: org.nodescope.android.core.model.PacketDetail?, region: String?): List<RouteOption> {
        val observations = detail?.observations.orEmpty().filter { org.nodescope.android.core.model.regionIncludes(region, it.observerIata) }
        return routeOptions(observations.map { HeardPath(it.resolvedPath.orEmpty(), RouteHearing(it.observerName?.takeIf(String::isNotBlank) ?: "Observer ${it.id}", it.observerIata, it.snr, it.rssi)) })
    }
    suspend fun fullRoutes(host: String, region: String?, hash: String): List<RouteOption> =
        routesOf(packetDetailOrNull(host, hash), region)
    fun completeRoutes(id: String, hash: String) {
        if (browse == null) return
        val host = preferences.host
        val region = preferences.region
        routeLookup?.cancel()
        lookingUp = id
        lookedUpMessage = null
        routeLookup = routeScope.launch {
            val detail = packetDetailOrNull(host, hash)
            val complete = routesOf(detail, region)
            if (lookingUp == id) lookingUp = null
            if (host == preferences.host) detail?.decryptedMessage?.let { lookedUpMessage = id to it }
            if (complete.isEmpty() || host != preferences.host) return@launch
            val current = replay
            when {
                // Same replay, same id: routes (and who heard them) are added after the one playing, which keeps going.
                current?.packetId == id -> {
                    val merged = mergeRouteOptions(current.options, complete)
                    val packet = replayPacket(hash, detail) ?: current.packet
                    if (merged != current.options || packet != current.packet) {
                        replay = current.copy(routes = if (merged != current.options) placedRoutes(merged) else current.routes,
                            options = merged, packet = packet)
                    }
                }
                // Selected with no route in its row, but the full list has one.
                panelPacket == id -> startReplay(complete, org.nodescope.android.feature.map.ALL_ROUTES, id, replayPacket(hash, detail))
            }
        }
    }
    // Open a `nodescope://` link on the same tab iOS uses. Detail screens load their own data by
    // identifier and explain when it isn't on the selected analyzer (links carry no source).
    LaunchedEffect(pendingLink?.id) {
        val pending = pendingLink ?: return@LaunchedEffect
        // On a cold start, wait until navigation has its first destination.
        nav.currentBackStackEntryFlow.first()
        if (pending.watchedNodeSessionId != null && pending.watchedNodeSessionId != sourceSessionId) {
            onLinkHandled(pending.id)
            return@LaunchedEffect
        }
        val id = pending.link.identifier
        when (pending.link.kind) {
            NodeScopeLink.Kind.NODE -> {
                selectTab(Destination.EXPLORE)
                navigateToNode(id, watchedNode = pending.watchedNodeSessionId != null)
            }
            NodeScopeLink.Kind.OBSERVER -> {
                selectTab(Destination.OBSERVERS)
                nav.navigate(ObserverRoute(id, liveFeed.value.observers.firstOrNull { it.id.equals(id, true) }?.displayName ?: id.take(12)))
            }
            NodeScopeLink.Kind.CHANNEL -> { selectTab(Destination.CHANNELS); nav.navigate(ChannelRoute(id, id.removePrefix("user:"))) }
            NodeScopeLink.Kind.PACKET -> { selectTab(Destination.EXPLORE); nav.navigate(MessagePacketRoute(id)) }
            NodeScopeLink.Kind.NODE_CHECK -> {
                selectTab(Destination.EXPLORE)
                nav.navigate(NodeCheckRoute()) { launchSingleTop = true }
            }
        }
        onLinkHandled(pending.id)
    }
    // A replayed route belongs to the region it was chosen in.
    LaunchedEffect(preferences.region) { replay = null; panelPacket = null; routeLookup?.cancel(); lookingUp = null }
    val regionControl: @Composable () -> Unit = { RegionMenu(preferences, state) { focusedNode = null; focusedPosition = null; onRegion(it) } }
    val headerlessTabs = listOf(Destination.MAP.name, Destination.EXPLORE.name, Destination.CHANNELS.name, Destination.OBSERVERS.name, Destination.SETTINGS.name)
    // These destinations supply a toolbar inside their detail pane on every window size.
    val paneOwnsHeader = entry?.destination?.hasRoute<ChannelRoute>() == true ||
        entry?.destination?.hasRoute<ObserverRoute>() == true
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val expanded = maxWidth >= 600.dp
        val largeText = LocalDensity.current.fontScale >= 1.5f
        // The screen's title bar. Phones show it across the top; wide layouts put it at the top of
        // the content card, so the navigation rail never moves when a screen gains or loses a bar.
        // Settings and About use the full-strength mesh; the bars and canvas match the screen.
        val strongMesh = entry?.destination?.let { it.hasRoute<SettingsRoute>() || it.hasRoute<AboutRoute>() } == true
        val appBar: @Composable () -> Unit = {
                if (!paneOwnsHeader && (!isRoot || currentTab !in headerlessTabs)) TopAppBar(
                    // The mesh behind the shell (or the card) shows through, as under iOS's bars.
                    colors = org.nodescope.android.core.design.meshTopAppBarColors(),
                    // Inside the card the Scaffold already applied the status bar inset.
                    windowInsets = if (expanded) WindowInsets(0, 0, 0, 0) else TopAppBarDefaults.windowInsets,
                    title = {
                    Column {
                        val destination = entry?.destination
                        Text(when {
                            isRoot && currentTab == Destination.MAP.name -> stringResource(R.string.app_live_map)
                            isRoot -> stringResource(Destination.valueOf(currentTab).title)
                            destination?.hasRoute<ChannelRoute>() == true -> entry!!.toRoute<ChannelRoute>().name
                            destination?.hasRoute<ObserverRoute>() == true -> stringResource(R.string.app_observer_details)
                            destination?.hasRoute<MyNodesRoute>() == true -> stringResource(R.string.app_activity)
                            destination?.hasRoute<CoreScopeAccountRoute>() == true -> stringResource(R.string.app_corescope_account)
                            destination?.hasRoute<FavoritesRoute>() == true -> stringResource(R.string.app_favorites)
                            destination?.hasRoute<NodePlannerRoute>() == true -> stringResource(R.string.app_node_planner)
                            destination?.hasRoute<EstimatedCoverageRoute>() == true -> stringResource(R.string.app_estimated_coverage)
                            destination?.hasRoute<CandidateSitesRoute>() == true -> stringResource(R.string.app_candidate_sites)
                            destination?.hasRoute<SavedPlansRoute>() == true -> stringResource(R.string.app_saved_plans)
                            destination?.hasRoute<UnfinishedStudiesRoute>() == true -> stringResource(R.string.app_unfinished_studies)
                            destination?.hasRoute<StudyPlanRoute>() == true ->
                                org.nodescope.android.feature.candidatesites.SavedPlansLibrary.shared(androidx.compose.ui.platform.LocalContext.current)
                                    .plan(entry!!.toRoute<StudyPlanRoute>().planId)?.name ?: stringResource(R.string.app_plan)
                            destination?.hasRoute<NodeCheckRoute>() == true -> stringResource(R.string.app_node_check)
                            destination?.hasRoute<LinkProfileRoute>() == true -> stringResource(R.string.app_link_profile)
                            else -> stringResource(when {
                                destination?.hasRoute<SourceRoute>() == true -> R.string.analyzer
                                destination?.hasRoute<MeshRoamingRoute>() == true -> R.string.roaming_title
                                destination?.hasRoute<MapLabRoute>() == true -> R.string.map_lab
                                destination?.hasRoute<PacketRoute>() == true -> R.string.live_packets
                                destination?.hasRoute<PacketDetailRoute>() == true -> R.string.packet_details
                                destination?.hasRoute<MessagePacketRoute>() == true -> R.string.packet
                                destination?.hasRoute<DiagnosticsRoute>() == true -> R.string.analyzer_diagnostics
                                destination?.hasRoute<StorageRoute>() == true -> R.string.storage
                                destination?.hasRoute<AboutRoute>() == true -> R.string.about_title
                                destination?.hasRoute<GlossaryRoute>() == true -> R.string.glossary
                                destination?.hasRoute<AddChannelRoute>() == true -> R.string.add_channel
                                destination?.hasRoute<NodeAnalyticsRoute>() == true -> R.string.node_analytics
                                else -> R.string.node_details
                            })
                        }, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (isRoot) Text(preferences.host, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }, navigationIcon = {
                    if (!isRoot) IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back))
                    }
                }, actions = {
                    if (isRoot && currentTab in listOf(Destination.MAP.name, Destination.EXPLORE.name)) {
                        RegionMenu(preferences, state) { focusedNode = null; focusedPosition = null; onRegion(it) }
                        IconButton(onClick = onRefresh, enabled = !state.loading) {
                            Icon(Icons.Outlined.Refresh, stringResource(R.string.refresh))
                        }
                    }
                })
            }
        // One mesh behind the whole shell: the bars are see-through on phones, and wide layouts
        // put the rail on the mesh canvas with the content in rounded cards. Every mesh piece is
        // laid out across the window, so the screens line up with it.
        Scaffold(Modifier.meshPageBackground(subdued = !strongMesh, canvas = expanded), containerColor = Color.Transparent,
            topBar = { if (!expanded) appBar() },
            bottomBar = {
                if (!expanded && largeText) {
                    var navigationOpen by remember { mutableStateOf(false) }
                    Surface(color = Color.Transparent) {
                        Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            FilledTonalButton(onClick = { navigationOpen = true }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Outlined.Menu, null)
                                Spacer(Modifier.width(12.dp))
                                Text(stringResource(R.string.app_navigate, stringResource(Destination.valueOf(currentTab).title)), Modifier.weight(1f))
                                Icon(Icons.Outlined.ExpandMore, null)
                            }
                            DropdownMenu(expanded = navigationOpen, onDismissRequest = { navigationOpen = false }) {
                                Destination.entries.forEach { destination ->
                                    DropdownMenuItem(text = { Text(stringResource(destination.title)) },
                                        leadingIcon = { Icon(destination.icon, null) },
                                        trailingIcon = { if (currentTab == destination.name) Icon(Icons.Outlined.Check, stringResource(R.string.app_selected)) },
                                        onClick = { navigationOpen = false; selectTab(destination) })
                                }
                            }
                        }
                    }
                } else if (!expanded) NavigationBar(containerColor = Color.Transparent, tonalElevation = 0.dp) {
                    Destination.entries.forEach { destination ->
                        NavigationBarItem(selected = currentTab == destination.name, onClick = { selectTab(destination) },
                            icon = { Icon(destination.icon, null) }, label = { Text(stringResource(destination.title)) })
                    }
                }
            },
        ) { padding ->
            Row(Modifier.padding(padding).fillMaxSize()) {
                if (expanded) NavigationRail(windowInsets = WindowInsets(0, 0, 0, 0), containerColor = Color.Transparent) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        Destination.entries.forEach { destination ->
                            NavigationRailItem(selected = currentTab == destination.name, onClick = { selectTab(destination) },
                                icon = { Icon(destination.icon, null) }, label = { Text(stringResource(destination.title)) },
                                // The default pale-blue indicator nearly vanishes on the canvas; match the cards instead.
                                colors = NavigationRailItemDefaults.colors(indicatorColor = MaterialTheme.colorScheme.surface))
                        }
                    }
                }
                CompositionLocalProvider(LocalWideLayout provides expanded) {
                Column(Modifier.weight(1f).then(if (expanded) Modifier.padding(top = PaneGap, end = PaneGap, bottom = PaneGap).clip(PaneShape)
                    .meshPageBackground(subdued = !strongMesh) else Modifier)) {
                    if (expanded) appBar()
                    roamingStatus()
                    if (isRoot && currentTab in listOf(Destination.MAP.name, Destination.EXPLORE.name)) {
                        if (state.loading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            if (currentTab == Destination.MAP.name && state.snapshot?.nodes.isNullOrEmpty()) {
                                Text(stringResource(R.string.nodevision_loading_nodes), Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        state.error?.let {
                            Text(it.asString(), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                            if (state.snapshot != null) Text(stringResource(R.string.retained_data), modifier = Modifier.padding(horizontal = 16.dp))
                        }
                        if (state.snapshot?.configurationIncomplete == true) {
                            Text(stringResource(R.string.partial_configuration), modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    NavHost(navController = nav, startDestination = initialTab.route, modifier = Modifier.weight(1f),
                        enterTransition = { screenEnter(initialState, targetState) }, exitTransition = { screenExit(initialState, targetState) },
                        popEnterTransition = { screenEnter(initialState, targetState) }, popExitTransition = { screenExit(initialState, targetState) }) {
                        // Read when composing a screen, not when building the graph (see liveFeed).
                        val currentFeed by liveFeed
                        screen<MapRoute> {
                            // A Beacon map adds the recovered node catalog and live adverts; recomputed only
                            // when those change, not on every packet.
                            val loadedSnapshot = state.snapshot?.takeIf { state.selection?.host == preferences.host }
                            val beaconNodesKey by remember { derivedStateOf {
                                currentFeed.beacon?.let { listOf(it.nodeSequence, it.nodeCatalogId, it.metadataNeedsRecovery) }
                            } }
                            val mapSnapshot = remember(loadedSnapshot, beaconNodesKey, preferences.region) {
                                if (beaconNodesKey == null || loadedSnapshot == null) loadedSnapshot
                                else loadedSnapshot.copy(nodes = org.nodescope.android.core.network.beaconMapNodes(
                                    loadedSnapshot.nodes, currentFeed.beacon, preferences.region))
                            }
                            // One map for all regions: it re-frames itself and keeps the chosen map style.
                            // Wide screens add the live packet feed beside it; a tapped packet replays
                            // its routes, or opens its details when none can be drawn.
                            MapPacketsLayout(currentFeed, onReconnect, selectedId = replay?.packetId ?: panelPacket,
                                replayingId = replay?.packetId, lookingUpId = lookingUp,
                                selectedMessage = lookedUpMessage?.takeIf { it.first == (replay?.packetId ?: panelPacket) }?.second,
                                onSelect = { id, hash, routes ->
                                    routeLookup?.cancel(); lookingUp = null
                                    when {
                                        id == null -> { replay = null; panelPacket = null }
                                        routes.isNotEmpty() -> startReplay(routes, org.nodescope.android.feature.map.ALL_ROUTES, id, replayPacket(hash))
                                        // Nothing to draw yet: end any replay so the map doesn't keep an unrelated route.
                                        else -> { replay = null; panelPacket = id }
                                    }
                                    if (id != null && hash != null) completeRoutes(id, hash)
                                }, onDetails = { nav.navigate(PacketDetailRoute(it)) }) { onShowPackets, onShowPacketsSheet, bottomObscuredFraction ->
                            MapScreen(mapSnapshot, focusedNode, ::openNode, feed = { currentFeed }, onRefresh = onRefresh, regionControl = { RegionMenu(preferences, state) { focusedNode = null; focusedPosition = null; onRegion(it) } }, focusedCoordinate = focusedPosition?.let { org.nodescope.android.core.model.Coordinate.gps(it[0], it[1]) }, selectedRegion = preferences.region, sourceViewport = sourceViewport, routeReplay = replay, onExitReplay = { replay = null },
                                host = preferences.host, showActiveNodes = showActiveNodes, onActiveNodesShown = { showActiveNodes = false }, onShowPackets = onShowPackets,
                                onShowPacketsSheet = onShowPacketsSheet, bottomObscuredFraction = bottomObscuredFraction, onLiveFeedDemand = onLiveFeedDemand,
                                resetRequest = tabResets[Destination.MAP.ordinal],
                                browse = browse, savedNodeKeys = library.favorites
                                    .filter { it.kind == org.nodescope.android.core.storage.SavedKind.NODE }
                                    .mapTo(mutableSetOf()) { it.entityId.lowercase(java.util.Locale.ROOT) })
                            }
                        }
                        screen<ExploreRoute> { backStack ->
                            val monitoredList = monitoredChannels()?.channels?.collectAsStateWithLifecycle()?.value.orEmpty()
                            ExploreScreen(browse?.let { repository -> viewModel(backStack) { ExploreViewModel(repository) } }, preferences.host,
                                state.snapshot, currentFeed, library, monitoredList, ExploreActions(
                                    onFavorites = { nav.navigate(FavoritesRoute) },
                                    onNodePlanner = { nav.navigate(NodePlannerRoute) },
                                    onNodeCheck = { nav.navigate(NodeCheckRoute()) },
                                    onNode = ::openNode,
                                    onNodeVisionLinkProfile = { origin, node ->
                                        node.coordinate?.let { target ->
                                            nav.navigate(LinkProfileRoute(
                                                originLatitude = origin.latitude.toString(), originLongitude = origin.longitude.toString(),
                                                targetLatitude = target.latitude.toString(), targetLongitude = target.longitude.toString(),
                                                targetName = node.displayName, targetKey = node.publicKey,
                                            ))
                                        }
                                    },
                                    nodeVisionDetails = { node, dismissDetails ->
                                        val publicKey = node.publicKey
                                        NodeDetailScreen(
                                            browse?.let { repository ->
                                                viewModel(backStack, key = "nodevision-details") { NodeDetailViewModel(repository) }
                                            },
                                            preferences.host, publicKey, node,
                                            favorite = library.isFavorite(SavedKind.NODE, publicKey),
                                            onFavorite = library::toggle, onViewed = library::viewed,
                                            onMap = { shown ->
                                                dismissDetails()
                                                focusedNode = shown.publicKey
                                                focusedPosition = shown.coordinate?.let { listOf(it.latitude, it.longitude) }
                                                selectTab(Destination.MAP)
                                            },
                                            onObserver = { id, name -> nav.navigate(ObserverRoute(id, name)) },
                                            onNode = { navigateToNode(it, watchedNode = false, openedFromNodeVision = true) },
                                            onAnalytics = browse?.let { { nav.navigate(NodeAnalyticsRoute(publicKey)) } },
                                            onNodeCheck = browse?.let { { nav.navigate(NodeCheckRoute(publicKey)) } },
                                            openedFromNodeVision = true,
                                            onWatchNode = if (org.nodescope.android.core.design.LocalBeaconSource.current) null else ({ target ->
                                                nav.navigate(CoreScopeAccountRoute(publicKey, target?.name))
                                            }),
                                        )
                                    },
                                    onObserver = { id, name -> nav.navigate(ObserverRoute(id, name)) },
                                    onChannel = { id, name -> nav.navigate(ChannelRoute(id, name)) },
                                    onPacket = { hash, sender, text -> nav.navigate(MessagePacketRoute(hash, sender, text)) },
                                    onPackets = { nav.navigate(PacketRoute) },
                                    onMap = { selectTab(Destination.MAP) },
                                    onActiveNodes = { showActiveNodes = true; selectTab(Destination.MAP) },
                                    onChannels = { selectTab(Destination.CHANNELS) },
                                    onObservers = { activeOnly -> if (activeOnly) observerActiveRequest = System.nanoTime(); selectTab(Destination.OBSERVERS) },
                                ), selectedRegion = preferences.region,
                                snapshotMatchesSelection = state.selection == AnalyzerSelection(preferences.host, preferences.region),
                                snapshotIsLoading = state.loading, snapshotFailed = state.error != null,
                                nodeVisionRegionControl = { RegionMenu(preferences, state, showsScope = true, onRegion = onRegion) },
                                onNodeVisionShowAllRegions = { onRegion(null) },
                            )
                        }
                        screen<NodeCheckRoute> { backStack ->
                            val initialKey = backStack.toRoute<NodeCheckRoute>().publicKey
                            org.nodescope.android.feature.nodecheck.NodeCheckScreen(
                                browse?.let { repository -> viewModel(backStack) { org.nodescope.android.feature.nodecheck.NodeCheckViewModel(repository) } },
                                preferences.host, initialKey,
                                library.favorites.filter { it.kind == SavedKind.NODE },
                                feed = { currentFeed }, onNodePage = ::openNode)
                        }
                        screen<NodePlannerRoute> {
                            org.nodescope.android.feature.linkprofile.NodePlannerScreen(
                                onLinkProfile = { nav.navigate(LinkProfileRoute()) },
                                onSavedPlans = { nav.navigate(SavedPlansRoute()) },
                                onEstimatedCoverage = { nav.navigate(EstimatedCoverageRoute()) })
                        }
                        screen<SavedPlansRoute> { backStack ->
                            val kind = backStack.toRoute<SavedPlansRoute>().kind?.let { org.nodescope.android.feature.candidatesites.SavedStudy.Kind.valueOf(it) }
                            // Opening a study pushes a fresh tool with its inputs, keeping any draft underneath.
                            org.nodescope.android.feature.candidatesites.SavedPlansScreen(kind, onOpen = { study ->
                                when (study.kind) {
                                    org.nodescope.android.feature.candidatesites.SavedStudy.Kind.LINK_PROFILE -> nav.navigate(LinkProfileRoute(study.id))
                                    org.nodescope.android.feature.candidatesites.SavedStudy.Kind.COVERAGE -> nav.navigate(EstimatedCoverageRoute(study.id))
                                }
                            }, onPlan = { id, filter -> nav.navigate(StudyPlanRoute(id, filter.name)) },
                                onCandidateSites = { nav.navigate(CandidateSitesRoute) },
                                onResumeDraft = { draft -> nav.navigate(resumeRoute(draft)) },
                                onUnfinished = { nav.navigate(UnfinishedStudiesRoute) })
                        }
                        screen<UnfinishedStudiesRoute> {
                            org.nodescope.android.feature.candidatesites.UnfinishedStudiesScreen(onResume = { draft -> nav.navigate(resumeRoute(draft)) })
                        }
                        screen<StudyPlanRoute> { backStack ->
                            val route = backStack.toRoute<StudyPlanRoute>()
                            org.nodescope.android.feature.candidatesites.StudyPlanScreen(route.planId, org.nodescope.android.feature.candidatesites.StudyFilter.valueOf(route.filter),
                                onOpen = { study ->
                                    when (study.kind) {
                                        org.nodescope.android.feature.candidatesites.SavedStudy.Kind.LINK_PROFILE -> nav.navigate(LinkProfileRoute(study.id))
                                        org.nodescope.android.feature.candidatesites.SavedStudy.Kind.COVERAGE -> nav.navigate(EstimatedCoverageRoute(study.id))
                                    }
                                },
                                onNewTool = { kind ->
                                    when (kind) {
                                        org.nodescope.android.feature.candidatesites.SavedStudy.Kind.LINK_PROFILE -> nav.navigate(LinkProfileRoute(planId = route.planId))
                                        org.nodescope.android.feature.candidatesites.SavedStudy.Kind.COVERAGE -> nav.navigate(EstimatedCoverageRoute(planId = route.planId))
                                    }
                                },
                                onDeleted = { nav.popBackStack() })
                        }
                        screen<EstimatedCoverageRoute> { backStack ->
                            val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
                            val library = org.nodescope.android.feature.candidatesites.SavedPlansLibrary.shared(context)
                            val studyId = backStack.toRoute<EstimatedCoverageRoute>().studyId
                            val coverageModel = viewModel<org.nodescope.android.feature.coverage.EstimatedCoverageViewModel>(backStack) {
                                org.nodescope.android.feature.coverage.EstimatedCoverageViewModel(
                                    java.io.File(context.cacheDir, "estimated-coverage-terrain-v1"),
                                    context.getSharedPreferences("estimated-coverage", android.content.Context.MODE_PRIVATE),
                                    distanceUnit = preferences.distanceUnit,
                                    diagnosticsFile = java.io.File(context.filesDir, "CoverageDiagnostics/latest.json"), browse = browse)
                                    .also { model ->
                                        library.studies.firstOrNull { it.id == studyId }?.let(model::restore)
                                        model.suggestedPlanID = backStack.toRoute<EstimatedCoverageRoute>().planId
                                        val linkSeed = backStack.toRoute<EstimatedCoverageRoute>().linkSeed
                                        val draftId = backStack.toRoute<EstimatedCoverageRoute>().draftId
                                        // Opened empty or from a saved study: that's the clean state. Seeded or resumed work is unsaved.
                                        // After process death the entry still names its draft session: resume that work.
                                        val resuming = draftId ?: backStack.savedStateHandle.get<String>("draftID")
                                        val draft = resuming?.let { id -> org.nodescope.android.feature.candidatesites.StudyDraftStore.application(context.filesDir).resume(id, library) }
                                        if (draft != null) model.restoreDraft(draft.draft, draft.study, draft.result)
                                        else if (linkSeed == null) {
                                            if (studyId == null && resuming == null) model.initializeRadio(plannerRadioDefault(currentFeed))
                                            model.markClean()
                                        }
                                        linkSeed?.let { encoded ->
                                            val seed = kotlinx.serialization.json.Json.decodeFromString<org.nodescope.android.feature.coverage.LinkCoverageSeed>(encoded)
                                            model.applyLinkSeed(seed)
                                            model.suggestedPlanID = seed.planID
                                        }
                                    }
                            }
                            org.nodescope.android.feature.candidatesites.StudyDraftAutosave(rememberDraftSession(backStack, org.nodescope.android.feature.candidatesites.SavedStudy.Kind.COVERAGE,
                                backStack.toRoute<EstimatedCoverageRoute>().draftId),
                                coverageModel, preferences.host, preferences.region)
                            org.nodescope.android.feature.coverage.EstimatedCoverageScreen(coverageModel, state.snapshot?.nodes.orEmpty(),
                                preferences.host, state.snapshot, preferences.region, sourceViewport,
                                onOpenSaved = { nav.navigate(SavedPlansRoute(org.nodescope.android.feature.candidatesites.SavedStudy.Kind.COVERAGE.name)) })
                        }
                        screen<CandidateSitesRoute> { backStack ->
                            val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
                            val model = viewModel<org.nodescope.android.feature.candidatesites.CandidatePlansViewModel>(backStack) {
                                org.nodescope.android.feature.candidatesites.CandidatePlansViewModel(
                                    org.nodescope.android.feature.candidatesites.SavedPlansLibrary.shared(context))
                            }
                            org.nodescope.android.feature.candidatesites.CandidateSitesScreen(model,
                                heightInFeet = preferences.distanceUnit.usesFeet,
                                onMoved = { nav.popBackStack() })
                        }
                        screen<LinkProfileRoute> { backStack ->
                            val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
                            val library = org.nodescope.android.feature.candidatesites.SavedPlansLibrary.shared(context)
                            val route = backStack.toRoute<LinkProfileRoute>()
                            val studyId = route.studyId
                            val profileModel = viewModel<org.nodescope.android.feature.linkprofile.LinkProfileViewModel>(backStack) {
                                org.nodescope.android.feature.linkprofile.LinkProfileViewModel(
                                    org.nodescope.android.feature.linkprofile.LinkTerrainProvider(java.io.File(context.cacheDir, "link-profile/elevations.json")),
                                    createSavedStateHandle(), preferences.distanceUnit, browse = browse)
                                    .also { model ->
                                        library.studies.firstOrNull { it.id == studyId }?.let(model::restore)
                                        model.suggestedPlanID = backStack.toRoute<LinkProfileRoute>().planId
                                        // A resumed draft, or after process death the entry's own draft session.
                                        val resuming = backStack.toRoute<LinkProfileRoute>().draftId ?: backStack.savedStateHandle.get<String>("draftID")
                                        val draft = resuming?.let { id -> org.nodescope.android.feature.candidatesites.StudyDraftStore.application(context.filesDir).resume(id, library) }
                                        if (draft != null) {
                                            model.restoreDraft(draft.draft, draft.study, draft.result)
                                        } else {
                                            if (studyId == null && resuming == null) model.initializeRadio(plannerRadioDefault(currentFeed))
                                            val originLatitude = route.originLatitude?.toDoubleOrNull()
                                            val originLongitude = route.originLongitude?.toDoubleOrNull()
                                            val targetLatitude = route.targetLatitude?.toDoubleOrNull()
                                            val targetLongitude = route.targetLongitude?.toDoubleOrNull()
                                            if (originLatitude != null && originLongitude != null &&
                                                targetLatitude != null && targetLongitude != null &&
                                                route.targetName != null && route.targetKey != null) {
                                                model.seedFromNodeVision(
                                                    org.nodescope.android.feature.linkprofile.ProfileCoordinate(originLatitude, originLongitude),
                                                    org.nodescope.android.feature.linkprofile.ProfileCoordinate(targetLatitude, targetLongitude),
                                                    route.targetName,
                                                    org.nodescope.android.core.model.ReportedRepeaterSelection(preferences.host, route.targetKey),
                                                    context.getString(R.string.nodevision_your_location),
                                                )
                                            }
                                            model.markClean()
                                        }
                                    }
                            }
                            org.nodescope.android.feature.candidatesites.StudyDraftAutosave(rememberDraftSession(backStack, org.nodescope.android.feature.candidatesites.SavedStudy.Kind.LINK_PROFILE,
                                backStack.toRoute<LinkProfileRoute>().draftId),
                                profileModel, preferences.host, preferences.region)
                            LaunchedEffect(preferences.host, preferences.region) {
                                profileModel.analyzerOrigin = org.nodescope.android.feature.candidatesites.StudyOrigin(preferences.host, preferences.region, System.currentTimeMillis())
                            }
                            org.nodescope.android.feature.linkprofile.LinkProfileScreen(profileModel, preferences.distanceUnit, state.snapshot?.nodes.orEmpty(),
                                state.snapshot, preferences.region, sourceViewport, analyzerHost = preferences.host,
                                onOpenSaved = { nav.navigate(SavedPlansRoute(org.nodescope.android.feature.candidatesites.SavedStudy.Kind.LINK_PROFILE.name)) },
                                onCoverage = { seed ->
                                    // Coverage is saved where this Link Profile now is, or else where it was opened from.
                                    val current = profileModel.savedStudy?.let { saved -> library.studies.firstOrNull { it.id == saved.id } }
                                    val planned = seed.copy(planID = if (current != null) current.planID else profileModel.suggestedPlanID)
                                    nav.navigate(EstimatedCoverageRoute(linkSeed =
                                        kotlinx.serialization.json.Json.encodeToString(org.nodescope.android.feature.coverage.LinkCoverageSeed.serializer(), planned)))
                                })
                        }
                        screen<PacketRoute> {
                            if (org.nodescope.android.core.design.LocalBeaconSource.current)
                                org.nodescope.android.feature.packets.BeaconPacketScreen(currentFeed, preferences.host, regionControl, { onRegion(null) }) {
                                    nav.navigate(PacketDetailRoute(it))
                                }
                            else PacketScreen(currentFeed, onReconnect, regionControl, { onRegion(null) }, onGroup = { nav.navigate(PacketDetailRoute(it)) })
                        }
                        screen<PacketDetailRoute> { backStack ->
                            val nodes = state.snapshot?.nodes.orEmpty()
                            val groupId = backStack.toRoute<PacketDetailRoute>().groupId
                            // A Beacon packet is opened by its hash, a CoreScope one by its transmission group.
                            if (org.nodescope.android.core.design.LocalBeaconSource.current)
                                org.nodescope.android.feature.packets.BeaconPacketDetailScreen(currentFeed, browse, preferences.host, groupId, nodes) { routes, selected, detail ->
                                    startReplay(routes, selected, groupId, replayPacket(groupId, detail))
                                }
                            else PacketDetailScreen(currentFeed, groupId, nodes, loadRoutes = { fullRoutes(preferences.host, preferences.region, it) }) { routes, selected -> startReplay(routes, selected, groupId, replayPacket(groupHash(groupId))) }
                        }
                        screen<MessagePacketRoute> { backStack ->
                            val route = backStack.toRoute<MessagePacketRoute>()
                            browse?.let { repository ->
                                LaunchedEffect(route.hash) { library.viewedMessage(route.hash, route.sender, route.text) }
                                MessagePacketScreen(viewModel(backStack) { PacketDetailViewModel(repository) }, preferences.host, route.hash,
                                    route.sender, route.text, state.snapshot?.nodes.orEmpty()) { routes, selected -> startReplay(routes, selected, route.hash, replayPacket(route.hash, sender = route.sender, text = route.text)) }
                            }
                        }
                        screen<ChannelsRoute> { backStack ->
                            channelsModel(browse, monitoredChannels, backStack)?.let { channels ->
                                ChannelsListDetailScreen(channels, selection, currentFeed, library, regionControl, { onRegion(null) },
                                    onAdd = { nav.navigate(AddChannelRoute) },
                                    packetContent = { hash, sender, text ->
                                        browse?.let { repository ->
                                            LaunchedEffect(hash) { library.viewedMessage(hash, sender, text) }
                                            MessagePacketScreen(viewModel(backStack) { PacketDetailViewModel(repository) },
                                                preferences.host, hash, sender, text, state.snapshot?.nodes.orEmpty()) { routes, selected -> startReplay(routes, selected, hash, replayPacket(hash, sender = sender, text = text)) }
                                        }
                                    }, resetRequest = tabResets[Destination.CHANNELS.ordinal])
                            } ?: UnavailableScreen(R.string.channels, R.string.channels_unavailable)
                        }
                        screen<ChannelRoute> { backStack ->
                            val route = backStack.toRoute<ChannelRoute>()
                            channelsModel(browse, monitoredChannels, parentEntry<ChannelsRoute>(nav, backStack))?.let { channels ->
                                ChannelsListDetailScreen(channels, selection, currentFeed, library, regionControl, { onRegion(null) },
                                    onAdd = { nav.navigate(AddChannelRoute) },
                                    packetContent = { hash, sender, text ->
                                        browse?.let { repository ->
                                            LaunchedEffect(hash) { library.viewedMessage(hash, sender, text) }
                                            MessagePacketScreen(viewModel(backStack) { PacketDetailViewModel(repository) },
                                                preferences.host, hash, sender, text, state.snapshot?.nodes.orEmpty()) { routes, selected -> startReplay(routes, selected, hash, replayPacket(hash, sender = sender, text = text)) }
                                        }
                                    },
                                    initialId = route.id, initialName = route.name, onExit = { nav.popBackStack() })
                            } ?: UnavailableScreen(R.string.channels, R.string.channels_unavailable)
                        }
                        screen<AddChannelRoute> {
                            monitoredChannels()?.let { store -> AddChannelScreen(store) { nav.popBackStack() } }
                        }
                        screen<ObserversRoute> {
                            observersModel(browse, it)?.let { observers ->
                                ObserversListDetailScreen(observers, selection, currentFeed, library, regionControl, { onRegion(null) },
                                    activeOnlyRequest = observerActiveRequest, resetRequest = tabResets[Destination.OBSERVERS.ordinal])
                            } ?: UnavailableScreen(R.string.observers, R.string.observers_unavailable)
                        }
                        screen<ObserverRoute> { backStack ->
                            observersModel(browse, parentEntry<ObserversRoute>(nav, backStack))?.let { observers ->
                                val id = backStack.toRoute<ObserverRoute>().id
                                ObserversListDetailScreen(observers, selection, currentFeed, library, regionControl, { onRegion(null) },
                                    initialId = id, onExit = { nav.popBackStack() })
                            } ?: UnavailableScreen(R.string.observers, R.string.observers_unavailable)
                        }
                        screen<SettingsRoute> {
                            SettingsScreen(preferences, currentFeed.connection, state.error, sourceChangedAt, onAppearance,
                                onSource = { nav.navigate(SourceRoute) },
                                onRoaming = roamingScreen?.let { { nav.navigate(MeshRoamingRoute) } },
                                onAccount = if (org.nodescope.android.core.design.LocalBeaconSource.current) null else ({ nav.navigate(CoreScopeAccountRoute()) }),
                                accountSourceName = sourceName,
                                onDiagnostics = { if (diagnostics != null) nav.navigate(DiagnosticsRoute) },
                                onStorage = { if (cacheStorage != null) nav.navigate(StorageRoute) },
                                onAbout = { nav.navigate(AboutRoute) }, onGlossary = { nav.navigate(GlossaryRoute) }, onMapLab = { nav.navigate(MapLabRoute) },
                                onSupport = { runCatching { uriHandler.openUri(SUPPORT_URL) } }, onDistanceUnit = onDistanceUnit, onBackgroundTexture = onBackgroundTexture,
                                whatsNewVersion = whatsNewHistory.firstOrNull()?.version,
                                onWhatsNew = {
                                    whatsNewFromSettings = true
                                    whatsNew = whatsNewHistory.map { it.version }
                                })
                        }
                        screen<DiagnosticsRoute> { diagnostics?.let { DiagnosticsScreen(it, preferences.host, currentFeed.connection) } }
                        screen<FavoritesRoute> { backStack ->
                            org.nodescope.android.feature.explore.FavoritesScreen(
                                browse?.let { repository -> viewModel(backStack) { ExploreViewModel(repository) } },
                                preferences.host, state.snapshot, library, ExploreActions(
                                    onActivity = { nav.navigate(MyNodesRoute) },
                                    onAccount = { nav.navigate(CoreScopeAccountRoute()) },
                                    onNode = ::openNode,
                                    onObserver = { id, name -> nav.navigate(ObserverRoute(id, name)) },
                                    onChannel = { id, name -> nav.navigate(ChannelRoute(id, name)) }), sourceName = sourceName,
                                otherSourceNames = otherSourceNames)
                        }
                        screen<CoreScopeAccountRoute> { backStack ->
                            val route = backStack.toRoute<CoreScopeAccountRoute>()
                            org.nodescope.android.feature.explore.CoreScopeAccountScreen(
                                preferences.host, sourceName, library, myNodesRepositories, route.watchKey, route.watchName,
                            )
                        }
                        screen<MyNodesRoute> {
                            myNodesRepositories?.let { acquire ->
                                org.nodescope.android.feature.explore.MyNodesScreen(preferences.host, library, acquire,
                                    ::openNode, { id, name -> nav.navigate(ObserverRoute(id, name)) }, sourceName = sourceName,
                                    sourceSessionId = sourceSessionId)
                            }
                        }
                        screen<StorageRoute> { cacheStorage?.let { StorageScreen(it) { onRefresh() } } }
                        screen<AboutRoute> { AboutScreen() }
                        screen<GlossaryRoute> { GlossaryScreen() }
                        screen<NodeRoute> { backStack ->
                            val route = backStack.toRoute<NodeRoute>()
                            val publicKey = route.publicKey
                            val node = state.snapshot?.nodes?.firstOrNull { it.publicKey == publicKey } ?: library.node(publicKey)
                            NodeDetailScreen(browse?.let { repository -> viewModel(backStack) { NodeDetailViewModel(repository) } },
                                preferences.host, publicKey, node,
                                favorite = library.isFavorite(SavedKind.NODE, publicKey), onFavorite = library::toggle, onViewed = library::viewed,
                                onMap = { shown ->
                                    focusedNode = shown.publicKey
                                    focusedPosition = shown.coordinate?.let { point -> listOf(point.latitude, point.longitude) }
                                    selectTab(Destination.MAP)
                                },
                                onObserver = { id, name -> nav.navigate(ObserverRoute(id, name)) },
                                onNode = { navigateToNode(it, watchedNode = false, openedFromNodeVision = route.openedFromNodeVision) },
                                onAnalytics = browse?.let { { nav.navigate(NodeAnalyticsRoute(publicKey)) } },
                                onNodeCheck = browse?.let { { nav.navigate(NodeCheckRoute(publicKey)) } },
                                refreshOnOpen = route.refreshOnOpen,
                                openedFromNodeVision = route.openedFromNodeVision,
                                onWatchNode = if (org.nodescope.android.core.design.LocalBeaconSource.current) null else ({ target ->
                                    nav.navigate(CoreScopeAccountRoute(publicKey, target?.name))
                                }))
                        }
                        screen<NodeAnalyticsRoute> { backStack ->
                            val publicKey = backStack.toRoute<NodeAnalyticsRoute>().publicKey
                            browse?.let { repository ->
                                NodeAnalyticsScreen(viewModel(backStack) { NodeAnalyticsViewModel(repository) }, preferences.host, publicKey,
                                    state.snapshot?.nodes?.firstOrNull { it.publicKey == publicKey } ?: library.node(publicKey),
                                    onObserver = { id, name -> nav.navigate(ObserverRoute(id, name)) })
                            }
                        }
                        screen<SourceRoute> { sourceScreen { nav.popBackStack() } }
                        screen<MeshRoamingRoute> { roamingScreen?.invoke() }
                        screen<MapLabRoute> {
                            val sample = remember { mapLabSnapshot() }
                            MapScreen(sample, onNode = {}, sampleRoute = sample.nodes.mapNotNull { it.coordinate })
                        }
                    }
                }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RegionMenu(preferences: AppPreferences, state: SessionState, showsScope: Boolean = false, onRegion: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val regions = state.snapshot?.regions.orEmpty()
    // The host's quick picks ("Central Texas", …) select several regions at once.
    val picks = org.nodescope.android.core.model.availablePicks(state.snapshot?.quickPicks.orEmpty(), regions)
    Box {
        val label: @Composable () -> Unit = {
            Text(org.nodescope.android.core.model.regionTitle(picks, preferences.region) ?: stringResource(R.string.all_regions),
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        val enabled = regions.isNotEmpty() || preferences.region != null
        if (showsScope) {
            Button(onClick = { open = true }, enabled = enabled) { label() }
        } else {
            TextButton(onClick = { open = true }, enabled = enabled) { label() }
        }
        val options: @Composable () -> Unit = {
            DropdownMenuItem(text = { Text(stringResource(R.string.all_regions)) }, onClick = { onRegion(null); open = false })
            if (picks.isNotEmpty()) {
                HorizontalDivider()
                org.nodescope.android.feature.map.MenuSectionHeader(stringResource(R.string.app_region_groups))
                picks.forEach { pick ->
                    DropdownMenuItem(text = { Text(pick.name) }, onClick = { onRegion(pick.selection); open = false })
                }
                HorizontalDivider()
                org.nodescope.android.feature.map.MenuSectionHeader(stringResource(R.string.app_regions))
            }
            regions.toSortedMap().forEach { (code, label) ->
                DropdownMenuItem(text = { Text(stringResource(R.string.app_value, label, code)) }, onClick = { onRegion(code); open = false })
            }
        }
        if (showsScope) {
            if (open) {
                ModalBottomSheet(onDismissRequest = { open = false }) {
                    androidx.compose.foundation.lazy.LazyColumn {
                        item {
                            org.nodescope.android.feature.map.MenuSectionHeader(stringResource(R.string.nodevision_region_scope))
                            options()
                        }
                    }
                }
            }
        } else {
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                options()
            }
        }
    }
}

/** List and detail share the list destination's model; a detail opened without its list falls back to its own entry. */
private inline fun <reified T : Any> parentEntry(nav: androidx.navigation.NavHostController, entry: androidx.navigation.NavBackStackEntry) =
    runCatching { nav.getBackStackEntry<T>() }.getOrDefault(entry)

@Composable
private fun channelsModel(browse: BrowseRepository?, store: () -> MonitoredChannelStore?, owner: androidx.lifecycle.ViewModelStoreOwner): ChannelsViewModel? {
    browse ?: return null
    val monitor = store() ?: return null
    val cache = (LocalContext.current.applicationContext as NodeScopeApplication).container.responses
    return viewModel(owner) { ChannelsViewModel(browse, monitor, cache) }
}

@Composable
private fun observersModel(browse: BrowseRepository?, owner: androidx.lifecycle.ViewModelStoreOwner): ObserversViewModel? {
    browse ?: return null
    return viewModel(owner) { ObserversViewModel(browse) }
}

@Composable
private fun UnavailableScreen(title: Int, description: Int) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.Start) {
        Text(stringResource(title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(description))
    }
}

/** The recovery draft session for a tool's back-stack entry; its ID survives process death with the entry. */
@Composable
private fun rememberDraftSession(entry: androidx.navigation.NavBackStackEntry,
                                 kind: org.nodescope.android.feature.candidatesites.SavedStudy.Kind,
                                 /** A resumed draft keeps its own ID, so further edits update it. */
                                 resuming: String? = null): org.nodescope.android.feature.candidatesites.StudyDraftSession {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val session = remember(entry.id) {
        val handle = entry.savedStateHandle
        val id = handle.get<String>("draftID") ?: (resuming ?: java.util.UUID.randomUUID().toString()).also { handle["draftID"] = it }
        org.nodescope.android.feature.candidatesites.StudyDraftSession(
            org.nodescope.android.feature.candidatesites.StudyDraftStore.application(context.filesDir), id, kind)
    }
    // Open for as long as its back-stack entry lives, including while another screen covers it: the
    // observer stays on the entry (not this composition) and removes itself when the entry is destroyed.
    LaunchedEffect(entry, session) {
        org.nodescope.android.feature.candidatesites.StudyDraftRegistry.register(session)
        entry.lifecycle.addObserver(object : androidx.lifecycle.LifecycleEventObserver {
            override fun onStateChanged(source: androidx.lifecycle.LifecycleOwner, event: androidx.lifecycle.Lifecycle.Event) {
                if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) {
                    org.nodescope.android.feature.candidatesites.StudyDraftRegistry.unregister(session)
                    source.lifecycle.removeObserver(this)
                }
            }
        })
    }
    return session
}

/** Where a recovery draft resumes: its tool, with the draft's ID. */
private fun resumeRoute(draft: org.nodescope.android.feature.candidatesites.StudyDraft): Any = when (draft.kind) {
    org.nodescope.android.feature.candidatesites.SavedStudy.Kind.LINK_PROFILE -> LinkProfileRoute(draftId = draft.id)
    org.nodescope.android.feature.candidatesites.SavedStudy.Kind.COVERAGE -> EstimatedCoverageRoute(draftId = draft.id)
}
