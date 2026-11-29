package org.nodescope.android.feature.channels

import android.os.SystemClock
import androidx.compose.ui.res.stringResource
import org.nodescope.android.R
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.nodescope.android.core.design.AdaptiveListDetail
import org.nodescope.android.core.design.OnTabReset
import org.nodescope.android.core.model.AnalyzerSelection
import org.nodescope.android.core.model.MeshChannel
import org.nodescope.android.core.network.LiveFeedState
import org.nodescope.android.core.storage.NodeLibrary
import org.nodescope.android.core.storage.SavedKind

@Composable
fun ChannelsListDetailScreen(
    model: ChannelsViewModel, selection: AnalyzerSelection, feed: LiveFeedState, library: NodeLibrary,
    regionControl: @Composable () -> Unit, onClearRegion: () -> Unit, onAdd: () -> Unit,
    packetContent: @Composable (hash: String, sender: String, text: String) -> Unit,
    initialId: String? = null, initialName: String = "", onExit: (() -> Unit)? = null,
    resetRequest: Int = 0,
) {
    var selectedId by rememberSaveable(selection.host, initialId) { mutableStateOf(initialId) }
    var selectedName by rememberSaveable(selection.host, initialId) { mutableStateOf(initialName) }
    // A packet is a child of this conversation, even while the window folds/resizes.
    var packet by rememberSaveable(selection.host, selection.region, selectedId) { mutableStateOf<List<String>?>(null) }
    // Reselecting the Channels tab returns to the list (as on iOS).
    OnTabReset(resetRequest) {
        packet = null
        selectedId = null
    }
    val latestChannelTraffic = feed.packets.firstOrNull { it.isLive && (it.payloadType == 5 || it.payloadType == null) }
    LaunchedEffect(model, selection, latestChannelTraffic?.key) {
        model.listLiveRefresh.observe(selection, latestChannelTraffic?.key, SystemClock.elapsedRealtime(),
            latestChannelTraffic?.hash?.takeIf { feed.beacon == null })
    }
    val contentStates = rememberSaveableStateHolder()
    val channels by model.channels.collectAsStateWithLifecycle()
    val messages by model.messages.state.collectAsStateWithLifecycle()
    // A Beacon reset re-matched the open channel: follow it, and move its favorite and recent entry.
    val recovered = messages.value?.recovered?.takeIf { messages.key == selection.host to selectedId }
    LaunchedEffect(recovered) {
        val replacement = recovered ?: return@LaunchedEffect
        selectedId?.let { library.replaceChannel(it, replacement) }
        selectedId = replacement.id
        selectedName = replacement.name
    }
    fun closeDetails() {
        if (packet != null) packet = null
        else if (onExit != null) onExit() else selectedId = null
    }
    AdaptiveListDetail(
        selectedId = selectedId, detailTitle = if (packet != null) stringResource(R.string.channels_packet) else selectedName,
        detailBackLabel = if (packet != null) stringResource(R.string.channels_back_to_channel) else null,
        emptyTitle = stringResource(R.string.channels_select_a_channel), emptyDescription = stringResource(R.string.channels_choose_a_channel_to_read_its_messages_here),
        emptyIcon = Icons.Outlined.Forum, onCloseDetail = ::closeDetails,
        listPane = { showSelection ->
            ChannelsScreen(model, selection, feed, regionControl, onClearRegion,
                onChannel = {
                    if (!showSelection) {
                        model.listLiveRefresh.setVisible(false)
                        model.stopRegionalPreviewRefresh()
                    }
                    packet = null
                    selectedId = it.id
                    selectedName = it.name
                }, onAdd = onAdd,
                selectedId = selectedId.takeIf { showSelection }, resetRequest = resetRequest,
                openChannelId = selectedId, listVisible = isChannelListVisible(showSelection, selectedId),
                favoriteIds = library.favorites.filter { it.kind == SavedKind.CHANNEL }.mapTo(mutableSetOf()) { it.entityId })
        },
        detailPane = { id ->
            val known = channels.value.takeIf { channels.key == selection }?.firstOrNull { it.id == id }
                ?: library.channel(id) ?: MeshChannel(id, selectedName)
            model.remember(known)
            LaunchedEffect(id) { library.viewed(known) }
            val shownPacket = packet
            if (shownPacket == null) {
                contentStates.SaveableStateProvider("conversation:$id") {
                    ChannelDetailScreen(model, id, selectedName, selection, feed, onRemoved = ::closeDetails,
                        onPacket = { hash, sender, text -> packet = listOf(hash, sender, text) },
                        favorite = library.isFavorite(SavedKind.CHANNEL, id), onFavorite = { library.toggle(known) })
                }
            } else {
                // Separate saveable keys keep packet scrolling from replacing the conversation position.
                contentStates.SaveableStateProvider("packet:$id:${shownPacket[0]}") {
                    packetContent(shownPacket[0], shownPacket[1], shownPacket[2])
                }
            }
        },
    )
}

internal fun isChannelListVisible(twoPanes: Boolean, openChannelId: String?): Boolean =
    twoPanes || openChannelId == null
