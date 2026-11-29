import SwiftUI
import UIKit

struct ChannelDetailScreen: View {
    let channel: MeshChannel
    @Environment(AnalyzerSettings.self) private var settings
    @Environment(RegionFilterStore.self) private var regionFilter
    @Environment(ObserverRegionLookup.self) private var observerRegionLookup
    @Environment(ChannelMonitorStore.self) private var monitorStore
    @Environment(LiveFeedService.self) private var liveFeed
    @Environment(FavoritesStore.self) private var favoritesStore
    @Environment(RecentItemsStore.self) private var recentItemsStore
    @State private var viewModel = ChannelsViewModel()
    @State private var lastProcessedLiveEventID: Int?
    @State private var conversationLiveRefresh = ChannelConversationLiveRefresh()
    @State private var liveRefreshTask: Task<Void, Never>?
    @State private var liveLoadTask: Task<Void, Never>?
    @State private var hasShownLatest = false

    private let scrollBottomID = "channel-conversation-bottom"

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 14) {
                    if viewModel.hasOlderMessages {
                        Button {
                            Task { await viewModel.loadOlderMessages(channel: effectiveChannel) }
                        } label: {
                            Text(viewModel.isLoadingOlderMessages ? "Loading older messages…" : "Load older messages")
                                .frame(maxWidth: .infinity)
                        }
                        .disabled(viewModel.isLoadingOlderMessages)
                    }

                    ForEach(orderedMessages) { message in
                        ChatBubbleRow(
                            message: message,
                            isTrailing: messageSides[message.id] ?? false
                        )
                            .id(message.id)
                    }

                    Color.clear
                        .frame(height: 0)
                        .id(scrollBottomID)
                        .accessibilityHidden(true)
                }
                .padding(.horizontal)
                .padding(.vertical, 12)
                .adaptiveContentWidth(760)
            }
            .defaultScrollAnchor(.bottom, for: .alignment)
            // Folding or resizing the pane keeps the newest messages in view.
            .defaultScrollAnchor(.bottom, for: .sizeChanges)
            .onChange(of: orderedMessages.last?.id) {
                if hasShownLatest {
                    scrollToBottom(proxy: proxy)
                } else {
                    showLatest(proxy: proxy)
                }
            }
            .onChange(of: regionFilter.selectedRegion) {
                hasShownLatest = false
            }
            .onAppear {
                showLatest(proxy: proxy)
            }
        }
        .meshPageBackground()
        .navigationTitle(channel.name)
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            recentItemsStore.record(channel: effectiveChannel, source: favoriteSource)
            conversationLiveRefresh.setVisible(true)
            let latest = latestRelevantEvent
            lastProcessedLiveEventID = latest?.id
            conversationLiveRefresh.resetHistory(covering: latest?.data?.hash)
        }
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                favoriteButton
            }
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button {
                        UIPasteboard.general.string = channel.name
                    } label: {
                        Label("Copy Channel Name", systemImage: "doc.on.doc")
                    }
                    if let url = NodeScopeDeepLink.channel(effectiveChannel.id).url {
                        ShareLink(item: url) {
                            Label("Share Channel Link", systemImage: "square.and.arrow.up")
                        }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
                .accessibilityLabel("Channel actions")
            }
            ToolbarItem(placement: .topBarTrailing) {
                RegionFilterMenu()
            }
        }
        .safeAreaInset(edge: .top) {
            if settings.beaconBackend != nil && channel.isLocallyMonitored {
                BeaconFeatureNotice(capability: .channelDecryptOnPhone)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 6)
            } else {
                DataLoadStatusView(
                    lastUpdatedAt: viewModel.lastUpdatedAt,
                    errorMessage: viewModel.errorMessage,
                    hasContent: !orderedMessages.isEmpty,
                    retry: { Task { await loadMessages(forceRefresh: true) } }
                )
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
            }
        }
        .overlay {
            if orderedMessages.isEmpty && !viewModel.hasOlderMessages && !viewModel.isLoading && viewModel.errorMessage == nil {
                ContentUnavailableView(
                    regionFilter.selectedRegion == nil ? String(localized: "No messages yet") : String(localized: "No messages from this region"),
                    systemImage: "message"
                )
            }
        }
        .overlay(alignment: .top) {
            if viewModel.isLoading {
                LoadingIndicator(title: String(localized: "Loading messages…"))
                    .padding(.top, 8)
            }
        }
        .task(id: "\(channel.id)|\(regionFilter.selectedRegion ?? "")") {
            let latest = latestRelevantEvent
            lastProcessedLiveEventID = latest?.id
            conversationLiveRefresh.resetHistory(covering: latest?.data?.hash)
            viewModel.configure(settings: settings)
            // SwiftUI can cancel this task while the conversation stays on screen,
            // and a cancelled load is discarded without an error, leaving "No
            // messages yet" until a manual refresh. The load runs in its own task
            // (as pull-to-refresh does) so cancelling this one can't discard it.
            await Task { await loadMessages() }.value
        }
        .navigationDestination(for: ChannelMessage.self) { message in
            PacketDetailScreen(message: message)
        }
        .refreshable {
            await loadMessages(forceRefresh: true)
        }
        .onChange(of: settings.beaconBackend == nil ? liveFeed.eventSequence : liveFeed.recentEvents.first?.id) {
            scheduleLiveRefreshIfNeeded()
        }
        // Beacon announces each decrypted message on its channel, so only that channel reloads.
        .onChange(of: liveFeed.beaconChannelActivity) { _, activity in
            guard usesBeaconChannelEvents, let activity,
                  activity.concerns(channelID: effectiveChannel.id) else { return }
            scheduleLiveRefresh()
        }
        .onChange(of: viewModel.recoveredChannel) { _, recoveredChannel in
            guard let recoveredChannel else { return }
            favoritesStore.replaceChannel(from: channel.id, with: recoveredChannel, source: favoriteSource)
            recentItemsStore.replaceChannel(from: channel.id, with: recoveredChannel, source: favoriteSource)
        }
        .onDisappear {
            conversationLiveRefresh.setVisible(false)
            liveRefreshTask?.cancel()
            liveLoadTask?.cancel()
            liveLoadTask = nil
        }
    }

    private var favoriteButton: some View {
        let isFavorite = favoritesStore.contains(
            kind: .channel,
            entityID: effectiveChannel.id,
            source: favoriteSource
        )
        return Button {
            favoritesStore.toggle(channel: effectiveChannel, source: favoriteSource)
        } label: {
            Image(systemName: isFavorite ? "star.fill" : "star")
        }
        .tint(NodeScopeStyle.signal)
        .accessibilityLabel(isFavorite ? "Remove channel from favorites" : "Add channel to favorites")
    }

    private var favoriteSource: String {
        AnalyzerSettings.normalizedHost(settings.host)
    }

    private var effectiveChannel: MeshChannel {
        viewModel.recoveredChannel ?? channel
    }

    private var latestRelevantEvent: LiveEnvelope? {
        let keyHash = liveChannelHash
        if settings.beaconBackend != nil {
            return liveFeed.recentEvents.first {
                Self.matchesLegacyEvent($0, name: effectiveChannel.name, hash: keyHash)
            }
        }
        return LiveEnvelope.latestCoreScopeChannelEvent(in: liveFeed.recentEvents,
            name: effectiveChannel.name, channelHash: keyHash)
    }

    private func scheduleLiveRefreshIfNeeded() {
        // Beacon channels follow its channel-message events instead of every packet.
        guard conversationLiveRefresh.isVisible, !usesBeaconChannelEvents,
              let latestEvent = latestRelevantEvent, latestEvent.id != lastProcessedLiveEventID else { return }
        lastProcessedLiveEventID = latestEvent.id
        guard conversationLiveRefresh.receive(hash: latestEvent.data?.hash,
                                               deduplicate: settings.beaconBackend == nil) else { return }
        scheduleLiveRefresh()
    }

    /// Server-decrypted Beacon channels; channels decrypted on the phone aren't available there.
    private var usesBeaconChannelEvents: Bool {
        settings.beaconBackend != nil && !channel.isLocallyMonitored
    }

    private func scheduleLiveRefresh() {
        guard conversationLiveRefresh.isVisible else { return }
        // A newer event restarts only the quiet-period wait. The refresh itself
        // runs in its own task: cancelling it mid-request discards the response,
        // and on Beacon, where events arrive almost continuously, no refresh
        // would ever finish.
        liveRefreshTask?.cancel()
        liveRefreshTask = Task {
            try? await Task.sleep(for: .seconds(1))
            guard !Task.isCancelled else { return }
            startLiveLoad()
        }
    }

    /// Starts a forced refresh unless one is already in flight.
    private func startLiveLoad() {
        guard conversationLiveRefresh.isVisible, liveLoadTask == nil else { return }
        liveLoadTask = Task {
            guard conversationLiveRefresh.isVisible, !Task.isCancelled else { return }
            await loadMessages(forceRefresh: true, live: !usesBeaconChannelEvents)
            if !Task.isCancelled { liveLoadTask = nil }
        }
    }

    private var liveChannelHash: Int? {
        ChannelCrypto.liveChannelHash(name: effectiveChannel.name, id: effectiveChannel.hash,
                                      monitoredKeyHex: monitorStore.channel(matching: channel)?.keyHex)
    }

    static func isPossiblyChannelRelevant(_ event: LiveEnvelope, channel: MeshChannel, knownHash: Int? = nil) -> Bool {
        event.matchesCoreScopeChannel(name: channel.name,
            channelHash: knownHash ?? ChannelCrypto.liveChannelHash(name: channel.name, id: channel.hash))
    }

    private static func matchesLegacyEvent(_ event: LiveEnvelope, name: String, hash: Int?) -> Bool {
        guard let type = event.data?.decoded?.header?.payloadType else { return true }
        guard type == PayloadType.grpTxt.rawValue else { return false }
        let payload = event.data?.decoded?.payload
        if let channel = payload?.channel, !channel.isEmpty { return channel == name }
        return hash.map { $0 == payload?.channelHash } ?? true
    }

    /// /api/channels/:hash/messages has no region query parameter, unlike
    /// nodes/channels/packets — so this filters client-side using each
    /// message's `observers` (names) cross-referenced against
    /// ObserverRegionLookup, built from /api/observers. The API's sort
    /// order for this endpoint isn't documented either, so timestamps are
    /// sorted defensively to guarantee the chat reads oldest-to-newest
    /// top-to-bottom regardless of what the server returns.
    private var orderedMessages: [ChannelMessage] {
        var messages = viewModel.messages
        if !channel.isLocallyMonitored,
           settings.beaconBackend == nil,
           regionFilter.selectedRegion != nil {
            messages = messages.filter { message in
                message.observers.contains { regionFilter.includes(observerRegionLookup.iataByName[$0]) }
            }
        }
        return messages.sorted {
            $0.timestamp == $1.timestamp ? $0.id < $1.id : $0.timestamp < $1.timestamp
        }
    }

    /// Alternates speakers across the conversation, while preserving a
    /// sender's side for an uninterrupted run of their own messages.
    private var messageSides: [String: Bool] {
        var sides: [String: Bool] = [:]
        var previousSender: String?
        var isTrailing = false

        for message in orderedMessages {
            if let previousSender, previousSender != message.sender {
                isTrailing.toggle()
            }
            sides[message.id] = isTrailing
            previousSender = message.sender
        }
        return sides
    }

    private func loadMessages(forceRefresh: Bool = false, live: Bool = false) async {
        if channel.isLocallyMonitored,
           let monitoredChannel = monitorStore.channel(matching: channel) {
            await viewModel.loadMonitoredMessages(
                channel: monitoredChannel,
                region: regionFilter.selectedRegion,
                forceRefresh: forceRefresh
            )
            monitorStore.updateSummary(for: monitoredChannel.channelName, messages: viewModel.messages)
        } else {
            await viewModel.loadMessages(channel: effectiveChannel, forceRefresh: forceRefresh, live: live)
        }
    }

    /// Opens the conversation at its newest message. Messages arrive after the
    /// screen appears, so the bottom scroll anchor applies to an empty list; and
    /// the lazy stack only estimates rows it hasn't drawn, so a single (or
    /// animated) scroll can stop short. Jump without animation, then repeat once
    /// the rows near the bottom have been measured.
    private func showLatest(proxy: ScrollViewProxy) {
        guard !orderedMessages.isEmpty else { return }
        hasShownLatest = true
        proxy.scrollTo(scrollBottomID, anchor: .bottom)
        Task { @MainActor in
            for _ in 0..<2 {
                try? await Task.sleep(for: .milliseconds(60))
                proxy.scrollTo(scrollBottomID, anchor: .bottom)
            }
        }
    }

    private func scrollToBottom(proxy: ScrollViewProxy, animated: Bool = true) {
        guard !orderedMessages.isEmpty else { return }
        if animated {
            withAnimation {
                proxy.scrollTo(scrollBottomID, anchor: .bottom)
            }
        } else {
            proxy.scrollTo(scrollBottomID, anchor: .bottom)
        }
    }
}

private struct ChatBubbleRow: View {
    let message: ChannelMessage
    let isTrailing: Bool
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        HStack(spacing: 0) {
            if isTrailing {
                Spacer(minLength: 0)
            }

            VStack(alignment: isTrailing ? .trailing : .leading, spacing: 3) {
                Text(message.sender)
                    .font(.monaspace(.caption).bold())
                    .foregroundStyle(SenderColor.color(for: message.sender, colorScheme: colorScheme))
                    .padding(isTrailing ? .trailing : .leading, 4)

                VStack(alignment: .leading, spacing: 4) {
                    MessageLinkText(text: message.text)
                        .font(.body)
                        .foregroundStyle(.primary)
                        .fixedSize(horizontal: false, vertical: true)

                    Text(message.timestamp.formatted(date: .abbreviated, time: .shortened))
                        .font(.caption2)
                        .foregroundStyle(.secondary)

                    HStack(spacing: 6) {
                        if message.repeats > 1 {
                            MessageMetricChip(
                                text: String(localized: "Heard \(message.repeats)×"),
                                symbol: "ear.fill",
                                color: NodeScopeStyle.signal
                            )
                        }
                        MessageMetricChip(
                            text: String(localized: "\(message.hops) hops"),
                            symbol: "point.3.connected.trianglepath.dotted",
                            color: NodeScopeStyle.activity
                        )
                        if let snr = message.snr {
                            MessageMetricChip(
                                text: "\(snr.formatted(.number.precision(.fractionLength(1)))) dB",
                                symbol: "waveform",
                                color: .secondary
                            )
                        }
                    }

                    NavigationLink(value: message) {
                        Label("View Packet", systemImage: "point.topleft.down.curvedto.point.bottomright.up")
                            .font(.caption.weight(.semibold))
                    }
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .background(
                    SenderColor.bubbleFill(for: message.sender, colorScheme: colorScheme),
                    in: RoundedRectangle(cornerRadius: 16, style: .continuous)
                )
                .overlay {
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(SenderColor.bubbleStroke(for: message.sender, colorScheme: colorScheme), lineWidth: 1)
                }
            }

            if !isTrailing {
                Spacer(minLength: 0)
            }
        }
        .frame(maxWidth: .infinity)
    }
}

private struct MessageLinkText: View {
    let text: String

    var body: some View {
        Text(linkifiedText)
    }

    private var linkifiedText: AttributedString {
        var attributed = AttributedString(text)
        guard let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.link.rawValue) else {
            return attributed
        }

        let fullRange = NSRange(text.startIndex..<text.endIndex, in: text)
        for match in detector.matches(in: text, range: fullRange) {
            guard let url = match.url,
                  Self.isWebURL(url),
                  let stringRange = Range(match.range, in: text),
                  let lower = AttributedString.Index(stringRange.lowerBound, within: attributed),
                  let upper = AttributedString.Index(stringRange.upperBound, within: attributed) else {
                continue
            }
            attributed[lower..<upper].link = url
            attributed[lower..<upper].foregroundColor = NodeScopeStyle.signal
            attributed[lower..<upper].underlineStyle = .single
        }
        return attributed
    }

    private static func isWebURL(_ url: URL) -> Bool {
        guard let scheme = url.scheme?.lowercased() else { return false }
        return scheme == "http" || scheme == "https"
    }
}

private struct MessageMetricChip: View {
    let text: String
    let symbol: String
    let color: Color
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        // NodeScopeStyle.activity (and any similarly bright accent color) is
        // too light to read as text against this bubble's light-mode
        // background at full saturation — readableForeground keeps its
        // orange identity but pulls the brightness into a legible range.
        let readableColor = color.readableForeground(for: colorScheme)
        Label(text, systemImage: symbol)
            .font(.caption2.weight(.semibold))
            .foregroundStyle(readableColor)
            .padding(.horizontal, 7)
            .padding(.vertical, 4)
            .background(readableColor.opacity(0.11), in: Capsule())
    }
}
