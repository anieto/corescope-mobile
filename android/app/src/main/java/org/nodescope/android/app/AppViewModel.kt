package org.nodescope.android.app

import org.nodescope.android.BuildConfig
import org.nodescope.android.core.network.analyzerErrorText

import org.nodescope.android.core.design.UiText
import org.nodescope.android.R

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.nodescope.android.core.model.*
import org.nodescope.android.core.network.*
import org.nodescope.android.core.storage.*

data class PendingLink(val id: Long, val link: NodeScopeLink, val watchedNodeSessionId: java.util.UUID? = null)

class AppViewModel(private val container: AppContainer) : ViewModel() {
    val preferences = container.preferences.values.map<AppPreferences, AppPreferences?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val session = AnalyzerSession(container.preferences, container.repository, container.sourceRouter.liveReadiness)
    /** Whether the selected analyzer has been identified as CoreScope or Beacon (iOS `sourceIsReady`). */
    val sourceStatus: StateFlow<AnalyzerSourceRouter.State> get() = container.sourceRouter.state
    private var backgroundedAtMillis: Long? = null

    fun recordBackground() {
        backgroundedAtMillis = android.os.SystemClock.elapsedRealtime()
    }

    fun refreshBeaconAfterBackground() {
        val backgroundedAt = backgroundedAtMillis ?: return
        backgroundedAtMillis = null
        if (preferences.value?.onboarded == true &&
            android.os.SystemClock.elapsedRealtime() - backgroundedAt >= 30 * 60_000L) {
            viewModelScope.launch { container.sourceRouter.refreshBeaconInfo() }
        }
    }

    fun retrySourceDetection() = container.sourceRouter.requestResolution()
    /** iOS "Choose Another Source": back to the source list without forgetting the current one. */
    fun chooseAnotherSource() = persist { container.preferences.setOnboarded(false) }
    val state = session.states.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionState())
    private val feed = LiveFeed(container.preferences, container.packetSource, container.sourceRouter.liveReadiness)
    // Packet bookkeeping runs off the main thread, which only receives each finished state; on a
    // busy network it otherwise competed with the map's animation for every frame. The socket
    // outlives a quick app switch or rotation, then closes in the background (Beacon's guidance).
    val live = feed.states.flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(10_000, 0), LiveFeedState())
    fun reconnectLive() = feed.reconnect()
    fun refreshBeaconObservers() = feed.refreshObservers()
    fun retryBeaconMetadata() = feed.retryMetadataRecovery()
    fun setLiveFeedDemand(consumer: java.util.UUID, host: String, demand: LiveFeedDemand?) =
        feed.setDemand(consumer, host, demand)
    val browse: BrowseRepository get() = container.browse
    val monitoredChannels: MonitoredChannelStore get() = container.monitoredChannels
    val diagnostics: AnalyzerDiagnostics get() = container.diagnostics
    val cacheStorage: CacheStorage get() = container.cacheStorage
    val myNodesSnapshots get() = container.myNodesStorage.snapshots
    fun myNodesRepositories(): MyNodesRepositories {
        val selected = sourceStatus.value
        check(selected.ready)
        selected.session.checkCurrent()
        return selected.beacon?.let { container.myNodesStorage.beacon(it.client, it.serverInfo) }
            ?: container.myNodesStorage.coreScope(checkNotNull(selected.host), container.client, selected.session)
    }
    val sourceIcons: org.nodescope.android.core.storage.SourceIcons get() = container.sourceIcons
    private val linkState = MutableStateFlow<PendingLink?>(null)
    /** A `nodescope://` link waiting to be opened; kept until the app shell is ready (after onboarding). */
    val pendingLink = linkState.asStateFlow()
    fun openLink(data: String?) { NodeScopeLink.parse(data)?.let { linkState.value = PendingLink(System.nanoTime(), it) } }
    fun openWatchedNode(publicKey: String, sourceSessionId: java.util.UUID) {
        linkState.value = PendingLink(
            System.nanoTime(), NodeScopeLink(NodeScopeLink.Kind.NODE, publicKey), watchedNodeSessionId = sourceSessionId,
        )
    }
    fun linkHandled(id: Long) { if (linkState.value?.id == id) linkState.value = null }

    /** A `.nodescope` file opened from another app or shared to NodeScope; the import sheet reads it. */
    private val importState = MutableStateFlow<android.net.Uri?>(null)
    val pendingImport = importState.asStateFlow()
    fun openImport(uri: android.net.Uri?) { if (uri != null) importState.value = uri }
    fun importHandled() { importState.value = null }
    private val sourceChangeState = MutableStateFlow<Long?>(null)
    /** When the analyzer was last changed from Settings; drives the connection banner. */
    val sourceChangedAt = sourceChangeState.asStateFlow()
    private val sourceState = MutableStateFlow(container.bundledSources.sources)
    val sources = sourceState.asStateFlow()
    /** A source switch waiting because unsaved work couldn't be kept: the chosen source and what's affected. */
    class PendingSourceSwitch(val input: String, val affected: List<String>, val onSaved: () -> Unit)
    private val pendingSwitchState = MutableStateFlow<PendingSourceSwitch?>(null)
    val pendingSourceSwitch = pendingSwitchState.asStateFlow()
    fun cancelSourceSwitch() { pendingSwitchState.value = null }

    private val savingState = MutableStateFlow(false)
    val saving = savingState.asStateFlow()
    private val writeErrorState = MutableStateFlow<UiText?>(null)
    val writeError = writeErrorState.asStateFlow()

    init {
        viewModelScope.launch { container.responses.prune() }
        // Identify the source whenever it changes or a retry is requested (iOS app `.task(id:)`).
        viewModelScope.launch {
            container.preferences.values.map { it.onboarded to it.host }.distinctUntilChanged().collectLatest { (onboarded, host) ->
                if (!onboarded) return@collectLatest
                container.sourceRouter.setHost(host)
                container.sourceRouter.state.map { it.resolutionId }.distinctUntilChanged().collectLatest {
                    val normalized = runCatching { normalizeHost(host).lowercase() }.getOrDefault(host.lowercase())
                    val listed = sourceState.value.firstOrNull {
                        runCatching { normalizeHost(it.host).lowercase() }.getOrNull() == normalized
                    }
                    val requiresBeacon = listed?.backendType == AnalyzerSourceType.BEACON
                    val knownCoreScope = !requiresBeacon &&
                        (normalized == DEFAULT_HOST || listed?.backendType == AnalyzerSourceType.CORESCOPE)
                    container.sourceRouter.resolve(knownCoreScope, requiresBeacon)
                }
            }
        }
        viewModelScope.launch {
            val cached = container.preferences.values.first().registry
            cached?.let { parseSources(it)?.let { sourceState.value = withBundledIconPreview(it.sources) } }
            try {
                val raw = container.client.read(SOURCE_REGISTRY_URL.toHttpUrl())
                parseSources(raw)?.let {
                    sourceState.value = withBundledIconPreview(it.sources)
                    container.preferences.cacheRegistry(raw)
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                // The bundled/cached registry stays usable while offline.
            }
        }
    }
    // Preview the bundled artwork without replacing the live directory or changing analyzer selection.
    private fun withBundledIconPreview(sources: List<AnalyzerSource>): List<AnalyzerSource> {
        if (!BuildConfig.DEBUG) return sources
        val preview = container.bundledSources.sources.firstOrNull { it.id == "meshtexas" } ?: return sources
        return sources.map { source ->
            if (source.id == preview.id && source.host.equals(preview.host, ignoreCase = true)) {
                source.copy(
                    iconVariants = source.iconVariants ?: preview.iconVariants,
                    iconAnimation = source.iconAnimation ?: preview.iconAnimation,
                )
            } else source
        }
    }

    private fun parseSources(raw: String): SourceDocument? = runCatching {
        decodeSourceRegistryV2(raw).let { document ->
            document.copy(sources = document.sources.filter {
                it.name.isNotBlank() && runCatching { normalizeHost(it.host) }.isSuccess
            }).takeIf { it.sources.isNotEmpty() }
        }
    }.getOrNull()

    /**
     * Switches analyzer. Open tools' unsaved work is written to recovery drafts first; if that fails, the
     * switch waits in [pendingSourceSwitch] for Retry, Cancel or Switch without saving ([keepDrafts] false).
     */
    fun selectSource(input: String, onSaved: () -> Unit = {}, keepDrafts: Boolean = true) {
        if (savingState.value) return
        savingState.value = true
        viewModelScope.launch {
            writeErrorState.value = null
            if (keepDrafts) {
                val failed = org.nodescope.android.feature.candidatesites.StudyDraftRegistry.flushAll()
                if (failed.isNotEmpty()) {
                    pendingSwitchState.value = PendingSourceSwitch(input, failed, onSaved)
                    savingState.value = false
                    return@launch
                }
            }
            pendingSwitchState.value = null
            try {
                val host = normalizeHost(input)
                val sameHost = container.sourceRouter.state.value.host == host.lowercase()
                container.preferences.selectSource(host)
                // Re-choosing the current source re-identifies it, as on iOS.
                if (sameHost) container.sourceRouter.requestResolution()
                sourceChangeState.value = System.currentTimeMillis()
                onSaved()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                writeErrorState.value = e.analyzerErrorText(R.string.app_unable_to_save_analyzer)
            } finally { savingState.value = false }
        }
    }
    private val roamingErrorState = MutableStateFlow<UiText?>(null)
    val roamingError = roamingErrorState.asStateFlow()
    private val roamingSuggestionState = MutableStateFlow<RoamingSuggestion?>(null)
    val roamingSuggestion = roamingSuggestionState.asStateFlow()

    fun roamingHomeOptions(sources: List<AnalyzerSource>) = container.roaming.homeOptions(sources)
    fun setTravelEnabled(enabled: Boolean) {
        if (!enabled) dismissTravelSuggestion()
        persist { container.preferences.updateRoamingTravel { it.copy(enabled = enabled) } }
    }
    fun setRoamingHome(area: RoamingArea) {
        dismissTravelSuggestion()
        persist { container.preferences.updateRoamingTravel { it.copy(home = area, stay = null) } }
    }
    fun setApproximateRoamingHome(fix: RoamingFix, label: String): Boolean {
        val area = container.roaming.approximateHome(fix, label) ?: return false
        setRoamingHome(area)
        return true
    }
    fun dismissTravelSuggestion() {
        roamingSuggestionState.value = null
        roamingErrorState.value = null
    }

    suspend fun evaluateTravelLocation(fix: RoamingFix) {
        val current = container.preferences.values.first()
        val shown = roamingSuggestionState.value?.takeIf { suggestion ->
            current.roamingTravel.enabled && current.visitingHost == null &&
                fix.accuracy in 0.0..25_000.0 && container.roaming.contains(suggestion.area, fix)
        }
        var next: RoamingSuggestion? = null
        container.preferences.updateRoamingTravel { travel ->
            val result = container.roaming.evaluate(travel, fix, current.homeHost, sources.value,
                visiting = current.visitingHost != null, showingSuggestion = shown != null, now = System.currentTimeMillis())
            next = result.suggestion ?: shown?.takeIf { result.travel.stay?.area?.id == it.area.id }
            result.travel
        }
        roamingSuggestionState.value = next
    }

    fun tryRoamingSource(source: AnalyzerSource, manual: Boolean) {
        if (savingState.value) return
        savingState.value = true
        roamingErrorState.value = null
        viewModelScope.launch {
            try {
                val current = container.preferences.values.first()
                val host = normalizeHost(source.host)
                if (host.equals(current.host, true) || host.equals(current.homeHost, true)) return@launch
                val mapArea = if (manual) null else {
                    roamingSuggestionState.value?.takeIf { suggestion ->
                        suggestion.sources.any { it.id == source.id }
                    }?.area ?: return@launch
                }
                val probe = AnalyzerSourceSession()
                try {
                    if (source.backendType == AnalyzerSourceType.BEACON) {
                        val client = BeaconApiClient("https://$host", probe, container.client)
                        val info = container.beaconCatalog.resolve(client, refreshKnown = true)
                        BeaconBackend(client, info).packetPage(host, 1, null)
                    } else {
                        coreScopePacketPage(BodySource { container.client.read(it) }, endpoint(host, "api", "packets"), 1, null)
                    }
                } finally {
                    probe.invalidate()
                }
                if (container.preferences.values.first().host != current.host) return@launch
                if (!manual && roamingSuggestionState.value?.area?.id != mapArea?.id) return@launch
                if (org.nodescope.android.feature.candidatesites.StudyDraftRegistry.flushAll().isNotEmpty()) {
                    roamingErrorState.value = UiText.Resource(R.string.roaming_save_studies)
                    return@launch
                }
                container.preferences.beginVisit(host, mapArea, openMap = manual)
                dismissTravelSuggestion()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                roamingErrorState.value = e.analyzerErrorText(R.string.roaming_visit_failed)
            } finally {
                savingState.value = false
            }
        }
    }

    fun returnFromRoaming() = persist {
        if (org.nodescope.android.feature.candidatesites.StudyDraftRegistry.flushAll().isNotEmpty()) {
            roamingErrorState.value = UiText.Resource(R.string.roaming_save_studies)
        } else {
            container.preferences.returnHome()
            dismissTravelSuggestion()
        }
    }

    fun setAppearance(mode: Appearance) = persist { container.preferences.setAppearance(mode) }
    fun setBackgroundTexture(enabled: Boolean) = persist { container.preferences.setBackgroundTexture(enabled) }
    fun setDistanceUnit(unit: org.nodescope.android.core.storage.DistanceUnit) = persist { container.preferences.setDistanceUnit(unit) }
    fun setRegion(region: String?) = persist { container.preferences.setRegion(region) }
    fun selectDestination(destination: String) = persist { container.preferences.setDestination(destination) }
    fun refresh() = session.refresh()
    private fun persist(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block(); writeErrorState.value = null }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { writeErrorState.value = UiText.Resource(R.string.app_unable_to_save_settings) }
        }
    }
    companion object {
        fun factory(container: AppContainer) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(container) as T
        }
    }
}
