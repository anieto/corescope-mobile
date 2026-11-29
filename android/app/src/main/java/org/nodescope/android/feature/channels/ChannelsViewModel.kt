package org.nodescope.android.feature.channels

import org.nodescope.android.core.network.Cached
import org.nodescope.android.core.network.analyzerErrorText

import org.nodescope.android.core.design.UiText
import org.nodescope.android.R
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import org.nodescope.android.core.model.AnalyzerSelection
import org.nodescope.android.core.model.ChannelMessage
import org.nodescope.android.core.model.ChannelMessagesResponse
import org.nodescope.android.core.model.MeshChannel
import org.nodescope.android.core.model.MeshObserver
import org.nodescope.android.core.network.BeaconApiException
import org.nodescope.android.core.network.BeaconChannelUnavailableException
import org.nodescope.android.core.network.BrowseRepository
import org.nodescope.android.core.network.KeyedLoader
import org.nodescope.android.core.network.ResponseCache
import org.nodescope.android.core.network.endpoint
import org.nodescope.android.core.network.protocolJson
import org.nodescope.android.core.storage.MonitoredChannelStore

/** The newest page of a conversation, plus the replacement channel when a Beacon reset forced a re-match. */
data class ChannelConversation(val messages: List<ChannelMessage>, val total: Int? = null, val recovered: MeshChannel? = null)

/** Older pages loaded on request for one conversation ([key] = host to channel id). */
data class OlderMessages(
    val key: Pair<String, String>? = null,
    val messages: List<ChannelMessage> = emptyList(),
    val total: Int? = null,
    val loading: Boolean = false,
    val error: UiText? = null,
    val nextOffset: Int? = null,
)

/** Shared by the Channels list and its conversations, so one packet download serves both. */
class ChannelsViewModel(
    private val repository: BrowseRepository,
    val monitor: MonitoredChannelStore,
    private val previewCache: ResponseCache? = null,
    private val previewNow: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    internal val listLiveRefresh = ChannelListLiveRefresh()
    private val channelLoader = KeyedLoader(viewModelScope, 90_000) { selection: AnalyzerSelection ->
        listLiveRefresh.recordRequest(selection.host, SystemClock.elapsedRealtime())
        repository.channels(selection)
    }
    val channels = channelLoader.state

    fun loadChannelList(selection: AnalyzerSelection, force: Boolean = false) {
        if (listLiveRefresh.isVisible) channelLoader.load(selection, force)
    }
    /** Recent GRP_TXT/CHAN packets for decrypting locally monitored channels. */
    val packets = KeyedLoader(viewModelScope, 30_000) { selection: AnalyzerSelection -> repository.channelPackets(selection) }
    /** Snapshots of open channels, so a Beacon 404 can be re-matched by name (iOS reset recovery). */
    private val known = ConcurrentHashMap<String, MeshChannel>()
    val messages = KeyedLoader<Pair<String, String>, ChannelConversation>(viewModelScope, 30_000,
        restore = { key ->
            // An already-running regional preview has the same first page. A failed preview
            // must not prevent the conversation's own load.
            val page = runCatching { repository.cachedChannelPreview(key.first, key.second) }.getOrNull()
            currentCoroutineContext().ensureActive()
            page?.let { Cached(ChannelConversation(it.value.messages, it.value.total), it.savedAt) }
        },
    ) { key ->
        try {
            repository.channelMessages(key.first, key.second).let { ChannelConversation(it.messages, it.total) }
        } catch (e: BeaconApiException.Server) {
            val saved = known[key.second]
            if (e.status != 404 || saved == null || !saved.allowsBeaconResetRecovery) throw e
            // One forced list refresh on the same source; only a unique exact-name Public or hashtag match counts.
            val replacement = saved.beaconReplacement(repository.channels(AnalyzerSelection(key.first, null)))
                ?.takeIf { it.id != saved.id } ?: throw BeaconChannelUnavailableException()
            known[replacement.id] = replacement
            repository.channelMessages(key.first, replacement.id).let { ChannelConversation(it.messages, it.total, replacement) }
        }
    }

    private val olderState = MutableStateFlow(OlderMessages())
    val older: StateFlow<OlderMessages> = olderState.asStateFlow()

    /**
     * Loads the page before everything shown for [key] (iOS "Load older messages"). The offset is
     * what's already shown, so a newer page arriving meanwhile can repeat messages; the screen
     * de-duplicates them.
     */
    fun loadMessages(key: Pair<String, String>, force: Boolean, beacon: Boolean) {
        if (!force || beacon || messages.state.value.let { it.key != key || it.value == null }) {
            messages.load(key, force)
        } else {
            refreshConversation(key, live = false)
        }
    }

    fun loadLiveMessages(key: Pair<String, String>) = refreshConversation(key, live = true)

    fun cancelLiveMessages(key: Pair<String, String>) = messages.cancelLiveRefresh(key)

    private fun refreshConversation(key: Pair<String, String>, live: Boolean) {
        if (olderState.value.takeIf { it.key == key }?.loading == true) return
        messages.refreshInPlace(key, keepCachedTimestamp = live) { current ->
            val page = if (live) repository.liveChannelMessages(key.first, key.second)
                else repository.channelMessages(key.first, key.second)
            currentCoroutineContext().ensureActive()
            val older = olderState.value.takeIf { it.key == key } ?: OlderMessages(key)
            val merged = mergeLiveChannelPage(current, older, page)
            olderState.value = older.copy(total = page.total, nextOffset = merged.nextOffset)
            merged.conversation
        }
    }

    fun loadOlder(key: Pair<String, String>) {
        val shown = messages.state.value.takeIf { it.key == key }?.value ?: return
        val base = olderState.value.takeIf { it.key == key } ?: OlderMessages(key)
        if (base.loading || messages.state.value.loading) return
        val offset = base.nextOffset ?: (shown.messages.size + base.messages.size)
        olderState.value = base.copy(loading = true, error = null)
        viewModelScope.launch {
            olderState.value = try {
                val page = repository.channelMessages(key.first, key.second, offset)
                // An empty page means there is nothing older, whatever total was reported.
                base.copy(messages = base.messages + page.messages, total = if (page.messages.isEmpty()) offset else page.total,
                    nextOffset = base.nextOffset?.let { offset + page.messages.size })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                base.copy(error = e.analyzerErrorText(R.string.channels_unable_to_load_older_messages))
            }.takeIf { olderState.value.key == key } ?: return@launch
        }
    }

    fun remember(channel: MeshChannel) { known[channel.id] = channel }

    /**
     * A channel's latest message as heard in the selected region, by the same rule as its
     * conversation (the message's listed observer is in the region). The server's own preview
     * counts a message if any observer in the region heard it, and since channel messages flood
     * the network that was nearly always the network-wide latest. [message] is null when none of
     * the channel's newest page was heard there.
     */
    data class RegionalPreview(val message: ConversationMessage?)

    private val previewState = MutableStateFlow<Map<String, RegionalPreview>>(emptyMap())
    /** By channel id, for [previewScope] (the source and region they were worked out for). */
    val regionalPreviews: StateFlow<Map<String, RegionalPreview>> = previewState.asStateFlow()
    private var previewScope: AnalyzerSelection? = null
    private var previewChannels = emptyList<MeshChannel>()
    private var openPreviewChannelId: String? = null
    private var previewObservers = emptyList<MeshObserver>()
    private var previewJob: Job? = null
    private var previewWake: Job? = null
    private var restoredPreviews = false
    private val storedPreviews = mutableMapOf<String, StoredPreview>()
    private val previewAttempts = mutableMapOf<String, Long>()
    private val previewFailures = mutableMapOf<String, String?>()

    @Serializable
    private data class StoredPreview(val activity: String?, val requestedAt: Long, val message: ChannelMessage?)

    /** Works out [regionalPreviews] for CoreScope channels with a region chosen. */
    fun loadRegionalPreviews(selection: AnalyzerSelection, channels: List<MeshChannel>, observers: List<MeshObserver>,
        openChannelId: String? = null, listVisible: Boolean = true) {
        if (!listVisible) {
            stopRegionalPreviewRefresh()
            return
        }
        if (selection.region == null || observers.isEmpty() || channels.any { it.serverId != null }) {
            clearRegionalPreviews()
            return
        }
        if (selection != previewScope) {
            clearRegionalPreviews()
            previewScope = selection
        }
        openPreviewChannelId = openChannelId
        previewChannels = channels
        previewObservers = observers
        previewFailures.clear()
        startRegionalPreviewRefresh(selection, selection.region)
    }

    fun stopRegionalPreviewRefresh() {
        previewJob?.cancel()
        previewWake?.cancel()
        previewJob = null
        previewWake = null
    }

    fun clearRegionalPreviews() {
        stopRegionalPreviewRefresh()
        previewScope = null
        storedPreviews.clear()
        previewAttempts.clear()
        previewFailures.clear()
        previewState.value = emptyMap()
        restoredPreviews = false
    }

    private fun startRegionalPreviewRefresh(selection: AnalyzerSelection, region: String) {
        previewWake?.cancel()
        previewWake = null
        if (previewJob?.isActive == true) return
        previewJob = viewModelScope.launch {
            val cacheKey = endpoint(selection.host, "_nodescope", "regional-channel-previews-v2", region)
            if (!restoredPreviews) {
                val saved = previewCache?.read(cacheKey, ResponseCache.DETAIL_LIFETIME)
                val cached = saved?.let {
                    runCatching { protocolJson.decodeFromString<Map<String, StoredPreview>>(it.value) }.getOrNull()
                }.orEmpty()
                ensureActive()
                val now = previewNow()
                storedPreviews.putAll(cached.filterValues { isFreshPreview(it, now) })
                storedPreviews.forEach { (key, record) ->
                    previewAttempts[key] = maxOf(previewAttempts[key] ?: record.requestedAt, record.requestedAt)
                }
                publishPreviews()
                restoredPreviews = true
            }

            while (true) {
                ensureActive()
                val now = previewNow()
                if (storedPreviews.values.removeAll { !isFreshPreview(it, now) }) publishPreviews()
                val stale = previewChannels.filter {
                    it.id != openPreviewChannelId &&
                        (!storedPreviews.containsKey(it.id) || storedPreviews[it.id]?.activity != it.lastActivity) &&
                        (!previewFailures.containsKey(it.id) || previewFailures[it.id] != it.lastActivity)
                }
                val batch = stale.filter { channel ->
                    previewAttempts[channel.id]?.let { now - it >= PREVIEW_COOLDOWN } ?: true
                }.take(6)
                if (batch.isEmpty()) {
                    stale.mapNotNull { previewAttempts[it.id] }.minOrNull()?.let { oldest ->
                        previewWake = viewModelScope.launch {
                            delay((oldest + PREVIEW_COOLDOWN - now).coerceAtLeast(0))
                            previewWake = null
                            startRegionalPreviewRefresh(selection, region)
                        }
                    }
                    return@launch
                }

                batch.forEach { previewAttempts[it.id] = now }
                val results = coroutineScope {
                    batch.map { channel ->
                        async {
                            val messages = try {
                                repository.regionalChannelPreviewMessages(selection.host, channel.id).messages
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                null
                            }
                            channel to messages
                        }
                    }.awaitAll()
                }
                ensureActive()
                var updated = false
                for ((channel, messages) in results) {
                    if (messages == null) {
                        previewFailures[channel.id] = channel.lastActivity
                        continue
                    }
                    val conversations = messages.map { it.toConversation() }
                    val latest = regionFiltered(conversations, region, previewObservers)
                        .orEmpty().maxByOrNull { it.timestamp ?: java.time.Instant.EPOCH }
                    val message = latest?.let { messages[conversations.indexOf(it)] }
                    storedPreviews[channel.id] = StoredPreview(channel.lastActivity, now, message)
                    updated = true
                }
                if (updated) {
                    publishPreviews()
                    previewCache?.write(cacheKey, protocolJson.encodeToString(storedPreviews))
                }
            }
        }
    }

    private fun publishPreviews() {
        previewState.value = storedPreviews.mapValues { RegionalPreview(it.value.message?.toConversation()) }
    }

    private fun isFreshPreview(preview: StoredPreview, now: Long): Boolean =
        now - preview.requestedAt in 0..ResponseCache.DETAIL_LIFETIME

    private companion object {
        const val PREVIEW_COOLDOWN = 60_000L
    }
}

internal data class LiveChannelMerge(val conversation: ChannelConversation, val nextOffset: Int)

internal fun mergeLiveChannelPage(
    current: ChannelConversation, older: OlderMessages, page: ChannelMessagesResponse,
): LiveChannelMerge {
    val shown = (current.messages + older.messages).map { it.toConversation().id }.toSet()
    val incoming = page.messages.map { it.toConversation().id }.toSet()
    val offset = if (shown.intersect(incoming).isEmpty()) {
        page.messages.size
    } else {
        (older.nextOffset ?: (current.messages.size + older.messages.size)) + (incoming - shown).size
    }
    val retained = (page.messages + current.messages).distinctBy { it.toConversation().id }
    return LiveChannelMerge(current.copy(messages = retained, total = page.total), offset)
}

/** Retains an unserved burst across list visibility changes. */
internal class ChannelListLiveRefresh {
    private var scope: AnalyzerSelection? = null
    private var latestTraffic: Long? = null
    private val lastRequest = mutableMapOf<String, Long>()
    private var lastTrigger: String? = null
    private var packetHistory = ChannelPacketHistory()
    var isVisible = false
        private set

    private val scheduled = MutableStateFlow<Long?>(null)
    val deadlines = scheduled.asStateFlow()

    fun observe(selection: AnalyzerSelection, trigger: String?, now: Long, hash: String? = null) {
        if (selection != scope) {
            scope = selection
            lastTrigger = trigger
            packetHistory = ChannelPacketHistory()
            packetHistory.insert(hash)
            latestTraffic = null
        } else if (trigger != null && trigger != lastTrigger) {
            lastTrigger = trigger
            if (packetHistory.insert(hash)) latestTraffic = now
        }
        updateDeadline()
    }

    fun setVisible(value: Boolean) {
        isVisible = value
        updateDeadline()
    }

    fun recordRequest(host: String, now: Long) {
        lastRequest[host] = now
        updateDeadline()
    }

    val deadline: Long? get() = scheduled.value

    private fun updateDeadline() {
        scheduled.value = latestTraffic?.takeIf { isVisible }?.let {
            val quiet = it + 1_000
            maxOf(quiet, lastRequest[scope?.host]?.plus(15_000) ?: quiet)
        }
    }

    fun begin(now: Long): Boolean {
        if (now < (deadline ?: return false)) return false
        latestTraffic = null
        scope?.host?.let { recordRequest(it, now) }
        updateDeadline()
        return true
    }
}

internal class ChannelPacketHistory {
    private val hashes = linkedSetOf<String>()

    fun insert(hash: String?): Boolean {
        if (hash.isNullOrEmpty()) return true
        if (!hashes.add(hash)) return false
        if (hashes.size > 200) hashes.remove(hashes.first())
        return true
    }
}
