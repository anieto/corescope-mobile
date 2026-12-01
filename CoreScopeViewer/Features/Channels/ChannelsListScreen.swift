import SwiftUI

struct ChannelsListScreen: View {
    let resetID: UUID
    var isTabActive = true

    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @Environment(AnalyzerSettings.self) private var settings
    @Environment(FavoritesStore.self) private var favoritesStore
    @Environment(RegionFilterStore.self) private var regionFilter
    @Environment(ChannelMonitorStore.self) private var monitorStore
    @Environment(LiveFeedService.self) private var liveFeed
    @Environment(ObserverRegionLookup.self) private var observerRegionLookup
    @State private var viewModel = ChannelsViewModel()
    @State private var isShowingAddChannel = false
    @State private var selectedChannelID: MeshChannel.ID?
    @State private var selectedChannelSnapshot: MeshChannel?
    @State private var preferredCompactColumn = NavigationSplitViewColumn.sidebar
    @State private var detailNavigationID = UUID()
    @State private var lastProcessedLiveEventID: Int?
    @State private var liveRefresh = ChannelListLiveRefresh()
    @State private var isLiveRefreshRunning = false
    @State private var sidebarAppeared = false
    @State private var livePacketHistory = ChannelPacketHistory()
    @State private var presentedDetailID: MeshChannel.ID?
    @State private var detailDisappeared = false
    @State private var sidebarReappearedDuringDetail = false
    @State private var requestedListScope: String?
    @State private var observedSourceID: UUID?
    @State private var searchText = ""
    @State private var isSearchPresented = false
    @State private var isFiltersPresented = false
    @State private var visibleServerChannels: [MeshChannel] = []
    @State private var visibleMonitoredChannels: [MeshChannel] = []
    @AnalyzerPreference("channels.sourceFilter") private var sourceFilter = ChannelSourceFilter.all
    @AnalyzerPreference("channels.activityFilter") private var activityFilter = ChannelActivityFilter.all
    @AnalyzerPreference("channels.sortOption") private var sortOption = ChannelSortOption.recent

    var body: some View {
        let source = AnalyzerSettings.normalizedHost(settings.host)
        let favoriteIDs = Set(favoritesStore.deviceItems.lazy
            .filter { $0.kind == .channel && $0.source == source }
            .map(\.entityID))
        let favorites = (visibleMonitoredChannels + visibleServerChannels).filter { favoriteIDs.contains($0.id) }
        let monitored = visibleMonitoredChannels.filter { !favoriteIDs.contains($0.id) }
        let server = visibleServerChannels.filter { !favoriteIDs.contains($0.id) }

        AdaptiveListDetailNavigation(
            preferredCompactColumn: $preferredCompactColumn,
            detailNavigationID: detailNavigationID
        ) {
            List {
                ChannelsHeader(
                    isConnected: liveFeed.isConnected,
                    isSearchPresented: isSearchPresented,
                    toggleSearch: toggleSearch,
                    filterCount: activeFilterCount,
                    filterSummary: filterSummary,
                    showFilters: { isFiltersPresented = true },
                    addChannel: { isShowingAddChannel = true }
                )
                .listRowInsets(EdgeInsets(top: 18, leading: 20, bottom: 8, trailing: 20))
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)

                if isSearchPresented {
                    InstrumentSearchField(text: $searchText, prompt: "Search channels")
                        .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 8, trailing: 20))
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                }

                if viewModel.isLoading {
                    LoadingIndicator(title: String(localized: "Syncing mesh traffic"))
                        .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 8, trailing: 20))
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                }

                if !viewModel.isLoading,
                   viewModel.lastUpdatedAt != nil || viewModel.errorMessage != nil {
                    DataLoadStatusView(
                        lastUpdatedAt: viewModel.lastUpdatedAt,
                        errorMessage: viewModel.errorMessage,
                        hasContent: !viewModel.channels.isEmpty,
                        retry: retryChannelLoad
                    )
                    .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 8, trailing: 20))
                    .listRowBackground(Color.clear)
                    .listRowSeparator(.hidden)
                }

                if settings.beaconBackend != nil {
                    BeaconFeatureNotice(capability: .channelDecryptOnPhone)
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                }

                if !favorites.isEmpty {
                    AdaptiveSidebarSection {
                        ForEach(favorites) { channel in
                            channelRow(channel)
                        }
                    } header: {
                        Text("Favorites")
                            .font(.caption.weight(.bold))
                            .foregroundStyle(.secondary)
                            .textCase(.uppercase)
                    }
                }

                if !monitored.isEmpty {
                    AdaptiveSidebarSection {
                        ForEach(monitored) { channel in
                            channelRow(channel)
                        }
                    } header: {
                        MonitoringSectionHeader(count: monitored.count)
                            .textCase(nil)
                    }
                }

                if viewModel.isLoading && viewModel.channels.isEmpty {
                    Section {
                        ForEach(0..<4, id: \.self) { _ in
                            ChannelSkeletonRow()
                                .listRowInsets(EdgeInsets(top: 6, leading: 20, bottom: 6, trailing: 20))
                                .listRowBackground(Color.clear)
                                .listRowSeparator(.hidden)
                        }
                    }
                } else if !server.isEmpty {
                    AdaptiveSidebarSection {
                        ForEach(server) { channel in
                            channelRow(channel)
                        }
                    } header: {
                        HStack(spacing: 4) {
                            Text("Server Monitored Channels")
                                .font(.caption.weight(.bold))
                                .foregroundStyle(.secondary)
                                .textCase(.uppercase)
                            LearnButton(term: .channel)
                        }
                    }
                }
            }
            .adaptiveSidebarListStyle(meshBackground: true)
            .adaptiveScrollContentWidth()
            .toolbar(.hidden, for: .navigationBar)
            .overlay {
                if visibleServerChannels.isEmpty && visibleMonitoredChannels.isEmpty && !viewModel.isLoading && viewModel.errorMessage == nil {
                    ContentUnavailableView(
                        searchText.isEmpty ? String(localized: "No channels yet") : String(localized: "No matching channels"),
                        systemImage: searchText.isEmpty ? "number" : "magnifyingglass"
                    )
                }
            }
            .onAppear {
                sidebarAppeared = true
                if detailDisappeared {
                    presentedDetailID = nil
                } else if presentedDetailID != nil {
                    sidebarReappearedDuringDetail = true
                }
                updateSidebarVisibility()
            }
            .onDisappear {
                sidebarAppeared = false
                updateSidebarVisibility()
            }
        } detail: {
            if let selectedChannel {
                ChannelDetailScreen(channel: selectedChannel)
                    .onAppear {
                        presentedDetailID = selectedChannel.id
                        detailDisappeared = false
                        sidebarReappearedDuringDetail = false
                        updateSidebarVisibility()
                    }
                    .onDisappear {
                        guard presentedDetailID == selectedChannel.id else { return }
                        detailDisappeared = true
                        if sidebarReappearedDuringDetail || preferredCompactColumn == .sidebar { presentedDetailID = nil }
                        updateSidebarVisibility()
                    }
                    .id(selectedChannel.id)
            } else {
                ContentUnavailableView(
                    String(localized: "Select a Channel"),
                    systemImage: "bubble.left.and.bubble.right",
                    description: Text("Choose a channel to read its messages.")
                )
                .background(MeshBackground(subdued: true).ignoresSafeArea())
            }
        }
        .onChange(of: resetID) {
            selectedChannelID = nil
            presentedDetailID = nil
            detailDisappeared = false
            sidebarReappearedDuringDetail = false
            selectedChannelSnapshot = nil
            detailNavigationID = UUID()
            preferredCompactColumn = .sidebar
            updateSidebarVisibility()
            isShowingAddChannel = false
            searchText = ""
            isSearchPresented = false
            isFiltersPresented = false
        }
        .task(id: "\(listScope)|\(liveRefresh.visible)") {
            guard liveRefresh.visible, requestedListScope != listScope else { return }
            requestedListScope = listScope
            viewModel.configure(settings: settings)
            await viewModel.loadChannels(region: regionFilter.selectedRegion)
            updateVisibleChannels()
        }
        // Again on a region or source change, so previews follow the chosen region.
        .task(id: "\(monitoredChannelIDs)#\(listScope)") {
            guard liveRefresh.visible else { return }
            viewModel.configure(settings: settings)
            await viewModel.refreshMonitoredSummaries(
                channels: monitorStore.channels,
                region: regionFilter.selectedRegion,
                monitorStore: monitorStore
            )
            updateVisibleChannels()
        }
        .refreshable {
            guard liveRefresh.visible else { return }
            await viewModel.loadChannels(region: regionFilter.selectedRegion, forceRefresh: true)
            updateVisibleChannels()
        }
        .keyboardCommand(.refresh, action: retryChannelLoad)
        .keyboardCommand(.search, action: toggleSearch)
        .onChange(of: viewModel.channels) { updateVisibleChannels() }
        // Whenever the channels, region or observer regions change; only channels with new
        // messages are fetched again.
        .task(id: RegionalPreviewKey(
            sourceID: settings.sourceSession.id,
            region: regionFilter.selectedRegion,
            visible: liveRefresh.visible,
            openChannelID: selectedChannelID,
            observersLoaded: observerRegionLookup.isLoaded,
            channels: viewModel.channels
        )) {
            guard liveRefresh.visible else {
                viewModel.loadRegionalPreviews(region: nil, listVisible: false) { _ in false }
                return
            }
            viewModel.configure(settings: settings)
            guard regionFilter.selectedRegion == nil || observerRegionLookup.isLoaded else {
                viewModel.loadRegionalPreviews(region: nil) { _ in false }
                return
            }
            let observerRegions = observerRegionLookup.iataByName
            let selectedCodes = regionFilter.selectedCodes
            viewModel.loadRegionalPreviews(region: regionFilter.selectedRegion, openChannelID: selectedChannelID) { observer in
                guard let selectedCodes else { return true }
                return observerRegions[observer].map { selectedCodes.contains($0.uppercased()) } ?? false
            }
        }
        .onChange(of: viewModel.regionalPreviews) { updateVisibleChannels() }
        .onChange(of: monitoredChannelIDs) { updateVisibleChannels() }
        .onChange(of: searchText) { updateVisibleChannels() }
        .onChange(of: sourceFilter) { updateVisibleChannels() }
        .onChange(of: activityFilter) { updateVisibleChannels() }
        .onChange(of: sortOption) { updateVisibleChannels() }
        .onChange(of: selectedChannelID) { _, selectedID in
            guard let selectedID else {
                selectedChannelSnapshot = nil
                return
            }
            selectedChannelSnapshot = channel(matching: selectedID) ?? selectedChannelSnapshot
        }
        .onChange(of: preferredCompactColumn) {
            if preferredCompactColumn == .sidebar, detailDisappeared { presentedDetailID = nil }
            updateSidebarVisibility()
        }
        .onChange(of: isTabActive) { updateSidebarVisibility() }
        .onChange(of: horizontalSizeClass) { updateSidebarVisibility() }
        .onChange(of: settings.sourceSession.id) { updateSidebarVisibility() }
        .onChange(of: latestChannelTrafficID) { noteLiveTraffic() }
        .task(id: liveRefresh.deadline) {
            guard let deadline = liveRefresh.deadline else { return }
            do { try await Task.sleep(for: .seconds(max(0, deadline.timeIntervalSinceNow))) } catch { return }
            guard !Task.isCancelled, liveRefresh.deadline == deadline else { return }
            startLiveRefresh()
        }
        .sheet(isPresented: $isShowingAddChannel) {
            MonitorChannelSheet()
        }
        .sheet(isPresented: $isFiltersPresented) {
            ChannelFiltersSheet(
                sourceFilter: $sourceFilter,
                activityFilter: $activityFilter,
                sortOption: $sortOption
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
    }

    private var selectedChannel: MeshChannel? {
        guard let selectedChannelID else { return nil }
        if let currentChannel = channel(matching: selectedChannelID) {
            return currentChannel
        }
        guard selectedChannelSnapshot?.id == selectedChannelID else { return nil }
        return selectedChannelSnapshot
    }

    private func channel(matching id: MeshChannel.ID) -> MeshChannel? {
        visibleMonitoredChannels.first { $0.id == id }
            ?? visibleServerChannels.first { $0.id == id }
            ?? viewModel.channels.first { $0.id == id }
    }

    private var listScope: String { "\(settings.sourceSession.id)|\(regionFilter.selectedRegion ?? "")" }

    private var latestChannelTrafficID: Int? {
        liveFeed.recentEvents.first(where: isPossiblyChannelRelevant)?.id
    }

    private func updateSidebarVisibility() {
        if observedSourceID != settings.sourceSession.id {
            observedSourceID = settings.sourceSession.id
            lastProcessedLiveEventID = latestChannelTrafficID
            liveRefresh = ChannelListLiveRefresh()
            livePacketHistory = ChannelPacketHistory()
            let hash = liveFeed.recentEvents.first(where: isPossiblyChannelRelevant)?.data?.hash
            _ = livePacketHistory.insert(hash)
        } else {
            noteLiveTraffic()
        }
        liveRefresh.setPresentation(sidebarAppeared: sidebarAppeared, regularWidth: horizontalSizeClass == .regular,
                                    detailAppeared: presentedDetailID != nil, tabActive: isTabActive)
        viewModel.setChannelListVisible(liveRefresh.visible)
    }

    private func noteLiveTraffic() {
        guard let latestChannelTrafficID, latestChannelTrafficID != lastProcessedLiveEventID else { return }
        lastProcessedLiveEventID = latestChannelTrafficID
        let hash = liveFeed.recentEvents.first(where: { $0.id == latestChannelTrafficID })?.data?.hash
        guard settings.beaconBackend != nil || livePacketHistory.insert(hash) else { return }
        liveRefresh.receive(at: .now)
    }

    private func startLiveRefresh() {
        guard !isLiveRefreshRunning, let deadline = liveRefresh.deadline, deadline <= .now else { return }
        isLiveRefreshRunning = true
        Task {
            defer {
                isLiveRefreshRunning = false
                startLiveRefresh()
            }
            guard liveRefresh.begin(at: .now) else { return }
            await viewModel.loadChannels(region: regionFilter.selectedRegion, forceRefresh: true, isLiveRefresh: true) { deadline in
                liveRefresh.deferUntil(deadline)
            }
            guard liveRefresh.visible, liveRefresh.deadline == nil else { return }
            await viewModel.refreshMonitoredSummaries(
                channels: monitorStore.channels, region: regionFilter.selectedRegion,
                monitorStore: monitorStore, forceRefresh: true
            )
        }
    }

    /// Deliberately permissive: the feed's `"message"` event type is
    /// undocumented and unmodeled here, and a `"packet"` event can arrive
    /// with `decoded` entirely absent (async server-side decode). Rather
    /// than risk silently dropping real channel activity because of an
    /// event shape we haven't verified against live traffic, anything that
    /// isn't confirmed to be an unrelated payload type triggers a refresh.
    private func isPossiblyChannelRelevant(_ event: LiveEnvelope) -> Bool {
        guard event.type == "packet" else { return true }
        let payloadType = event.data?.decoded?.header?.payloadType
        return payloadType == nil || payloadType == PayloadType.grpTxt.rawValue
    }

    /// The phone-monitored channel behind a row; none on Beacon, where server
    /// rows are the server's channels even when a monitored one shares the name.
    private func monitoredChannel(for channel: MeshChannel) -> MonitoredChannel? {
        guard settings.beaconBackend == nil || channel.isLocallyMonitored else { return nil }
        return monitorStore.channel(matching: channel)
    }

    private func updateVisibleChannels() {
        let monitored = monitorStore.channels.map { monitoredChannel in
            MeshChannel(
                hash: "user:\(monitoredChannel.channelName)",
                name: monitoredChannel.title,
                lastMessage: monitoredChannel.lastMessage ?? String(localized: "Monitored locally"),
                lastSender: nil,
                messageCount: monitoredChannel.messageCount ?? 0,
                lastActivity: monitoredChannel.lastActivity ?? .distantPast
            )
        }

        // Beacon never exposes the encrypted payloads a phone-monitored channel
        // needs, so on a Beacon source those channels are hidden (not removed)
        // and never shadow the server-decrypted channel of the same name.
        let showsMonitored = settings.beaconBackend == nil
        visibleMonitoredChannels = sourceFilter == .server || !showsMonitored
            ? []
            : sortChannels(monitored.filter(matchesFilters))

        let monitoredNames = showsMonitored ? Set(monitorStore.channels.map(\.channelName)) : []
        let server = viewModel.channels.map(withRegionalPreview).filter { channel in
            !monitoredNames.contains(channel.name) && matchesFilters(channel)
        }
        visibleServerChannels = sourceFilter == .monitored
            ? []
            : sortChannels(server)
    }

    private struct RegionalPreviewKey: Hashable {
        let sourceID: UUID
        let region: String?
        let visible: Bool
        let openChannelID: String?
        let observersLoaded: Bool
        let channels: [MeshChannel]
    }

    /// With a region chosen, a channel's preview, sender and activity are its latest message heard
    /// in that region (as its channel screen shows), not the server's network-wide latest.
    private func withRegionalPreview(_ channel: MeshChannel) -> MeshChannel {
        guard regionFilter.selectedRegion != nil,
              let preview = viewModel.regionalPreviews[channel.hash] else { return channel }
        return MeshChannel(
            hash: channel.hash,
            name: channel.name,
            lastMessage: preview.text ?? String(localized: "No recent messages from this region"),
            lastSender: preview.text == nil ? nil : preview.sender,
            messageCount: channel.messageCount,
            lastActivity: preview.timestamp ?? channel.lastActivity,
            serverID: channel.serverID,
            isHashtag: channel.isHashtag
        )
    }

    private func matchesFilters(_ channel: MeshChannel) -> Bool {
        let matchesActivity = activityFilter == .all || channel.lastActivity.timeIntervalSinceNow > -3600
        return matchesActivity && matchesSearch(channel)
    }

    private func sortChannels(_ channels: [MeshChannel]) -> [MeshChannel] {
        channels.sorted { lhs, rhs in
            switch sortOption {
            case .recent:
                let lhsIsPublic = lhs.name.caseInsensitiveCompare("Public") == .orderedSame
                let rhsIsPublic = rhs.name.caseInsensitiveCompare("Public") == .orderedSame
                if lhsIsPublic != rhsIsPublic { return lhsIsPublic }
                return lhs.lastActivity > rhs.lastActivity
            case .messageCount:
                return lhs.messageCount == rhs.messageCount
                    ? lhs.lastActivity > rhs.lastActivity
                    : (lhs.messageCount ?? -1) > (rhs.messageCount ?? -1)
            case .name:
                return lhs.name.localizedCaseInsensitiveCompare(rhs.name) == .orderedAscending
            }
        }
    }

    private var monitoredChannelIDs: String {
        monitorStore.channels.map(\.id).sorted().joined(separator: "|")
    }

    private func matchesSearch(_ channel: MeshChannel) -> Bool {
        let query = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return true }
        return channel.name.localizedCaseInsensitiveContains(query)
            || channel.lastMessage?.localizedCaseInsensitiveContains(query) == true
            || channel.lastSender?.localizedCaseInsensitiveContains(query) == true
    }

    private func retryChannelLoad() {
        Task {
            guard liveRefresh.visible else { return }
            await viewModel.loadChannels(region: regionFilter.selectedRegion, forceRefresh: true)
        }
    }

    private func toggleSearch() {
        withAnimation(.easeInOut(duration: 0.2)) {
            isSearchPresented.toggle()
            if !isSearchPresented {
                searchText = ""
            }
        }
    }

    private var activeFilterCount: Int {
        (regionFilter.selectedRegion == nil ? 0 : 1)
            + (sourceFilter == .all ? 0 : 1)
            + (activityFilter == .all ? 0 : 1)
            + (sortOption == .recent ? 0 : 1)
    }

    private var filterSummary: String {
        var values = [regionFilter.selectedRegion.map(regionFilter.label(for:)) ?? String(localized: "Entire network")]
        if sourceFilter != .all {
            values.append(String(localized: sourceFilter.title))
        }
        if activityFilter != .all {
            values.append(String(localized: activityFilter.title))
        }
        if sortOption != .recent {
            values.append(String(localized: sortOption.title))
        }
        return values.formatted(.list(type: .and, width: .narrow))
    }

    private func channelRow(_ channel: MeshChannel) -> some View {
        Button {
            if selectedChannelID != channel.id {
                detailNavigationID = UUID()
            }
            selectedChannelSnapshot = channel
            selectedChannelID = channel.id
            presentedDetailID = channel.id
            detailDisappeared = false
            sidebarReappearedDuringDetail = false
            preferredCompactColumn = .detail
            updateSidebarVisibility()
        } label: {
            ChannelCard(
                name: channel.name,
                lastMessage: channel.lastMessage,
                lastSender: channel.lastSender,
                messageCount: channel.messageCount,
                lastActivity: channel.lastActivity,
                isMonitored: monitoredChannel(for: channel) != nil,
                isSelected: selectedChannelID == channel.id
            )
        }
        .buttonStyle(.plain)
        .listRowInsets(EdgeInsets(top: 6, leading: 20, bottom: 6, trailing: 20))
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .swipeActions {
            if let monitoredChannel = monitoredChannel(for: channel) {
                Button(role: .destructive) {
                    try? monitorStore.remove(monitoredChannel)
                } label: {
                    Label("Stop Monitoring", systemImage: "trash")
                }
            }
        }
    }
}

private enum ChannelSourceFilter: String, Codable, CaseIterable, Identifiable {
    case all
    case monitored
    case server

    var id: String { rawValue }
    var title: LocalizedStringResource {
        switch self {
        case .all: "All Channels"
        case .monitored: "Monitored on This Device"
        case .server: "Server Monitored"
        }
    }
}

private enum ChannelActivityFilter: String, Codable, CaseIterable, Identifiable {
    case all
    case recent

    var id: String { rawValue }
    var title: LocalizedStringResource {
        switch self {
        case .all: "All Activity"
        case .recent: "Active in One Hour"
        }
    }
}

private enum ChannelSortOption: String, Codable, CaseIterable, Identifiable {
    case recent
    case messageCount
    case name

    var id: String { rawValue }
    var title: LocalizedStringResource {
        switch self {
        case .recent: "Recent Activity"
        case .messageCount: "Message Count"
        case .name: "Name"
        }
    }
}

private struct ChannelsHeader: View {
    let isConnected: Bool
    let isSearchPresented: Bool
    let toggleSearch: () -> Void
    let filterCount: Int
    let filterSummary: String
    let showFilters: () -> Void
    let addChannel: () -> Void

    var body: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .top) {
                heading
                    .fixedSize(horizontal: true, vertical: false)
                Spacer()
                actions
            }

            VStack(alignment: .leading, spacing: 12) {
                heading
                actions
            }
        }
    }

    private var heading: some View {
        VStack(alignment: .leading, spacing: 5) {
            Text("Channels")
                .font(.monaspace(.largeTitle).bold())
            HStack(spacing: 6) {
                Circle()
                    .fill(isConnected ? NodeScopeStyle.healthy : NodeScopeStyle.activity)
                    .frame(width: 7, height: 7)
                Text(isConnected ? "Live mesh traffic" : "Reconnecting")
            }
            .font(.caption.weight(.medium))
            .foregroundStyle(.secondary)
            Text(filterSummary)
                .font(.caption2.weight(.medium))
                .foregroundStyle(.secondary)
        }
    }

    private var actions: some View {
        HStack(spacing: 10) {
            Button(action: showFilters) {
                HStack(spacing: 4) {
                    Image(systemName: filterCount == 0
                        ? "line.3.horizontal.decrease.circle"
                        : "line.3.horizontal.decrease.circle.fill")
                    if filterCount > 0 {
                        Text(filterCount, format: .number)
                            .font(.caption.weight(.bold))
                    }
                }
                .font(.body.weight(.semibold))
                .foregroundStyle(.primary)
                .padding(.horizontal, filterCount > 0 ? 10 : 0)
                .frame(minWidth: 40, minHeight: 40)
                .nodeScopeFloatingGlass(cornerRadius: 20)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Filter and sort channels")
            .accessibilityValue(filterCount == 0 ? "No filters active" : "\(filterCount) active")

            Button(action: toggleSearch) {
                Image(systemName: isSearchPresented ? "xmark" : "magnifyingglass")
                    .font(.monaspace(.body).weight(.semibold))
                    .foregroundStyle(NodeScopeStyle.signal)
                    .frame(width: 40, height: 40)
                    .nodeScopeFloatingGlass(cornerRadius: 20)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isSearchPresented ? "Close channel search" : "Search channels")

            Button(action: addChannel) {
                Image(systemName: "plus")
                    .font(.body.weight(.bold))
                    .foregroundStyle(.white)
                    .frame(width: 40, height: 40)
                    .background(NodeScopeStyle.signal, in: Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Add Channel")
        }
    }
}

private struct ChannelFiltersSheet: View {
    @Environment(RegionFilterStore.self) private var regionFilter
    @Environment(\.dismiss) private var dismiss
    @Binding var sourceFilter: ChannelSourceFilter
    @Binding var activityFilter: ChannelActivityFilter
    @Binding var sortOption: ChannelSortOption

    var body: some View {
        NavigationStack {
            Form {
                Section("Scope") {
                    NavigationLink {
                        RegionFilterSelectionScreen()
                    } label: {
                        HStack {
                            Label("Region", systemImage: "globe.americas")
                                .foregroundStyle(.primary)
                            Spacer()
                            Text(regionFilter.selectedRegion.map(regionFilter.label(for:)) ?? "Entire Network")
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .instrumentListRows()

            Section("Source") {
                ForEach(ChannelSourceFilter.allCases) { option in
                    Button {
                        sourceFilter = option
                    } label: {
                        Label(option.title, systemImage: sourceFilter == option ? "checkmark" : "tray.full")
                            .foregroundStyle(.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .instrumentListRows()

            Section("Activity") {
                ForEach(ChannelActivityFilter.allCases) { option in
                    Button {
                        activityFilter = option
                    } label: {
                        Label(option.title, systemImage: activityFilter == option ? "checkmark" : "clock")
                            .foregroundStyle(.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .instrumentListRows()

            Section("Sort By") {
                ForEach(ChannelSortOption.allCases) { option in
                    Button {
                        sortOption = option
                    } label: {
                        Label(option.title, systemImage: sortOption == option ? "checkmark" : "arrow.up.arrow.down")
                            .foregroundStyle(.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
            }
            .instrumentListRows()
            }
            .meshPageBackground()
            .navigationTitle("Channel Filters")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Reset") {
                        regionFilter.selectedRegion = nil
                        sourceFilter = .all
                        activityFilter = .all
                        sortOption = .recent
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                        .fontWeight(.semibold)
                }
            }
        }
    }

}

private struct MonitoringSectionHeader: View {
    let count: Int

    var body: some View {
        HStack(spacing: 9) {
            Image(systemName: "lock.shield.fill")
                .foregroundStyle(NodeScopeStyle.activity)
                .font(.caption.weight(.bold))
            VStack(alignment: .leading, spacing: 2) {
                Text("Monitoring on This Device")
                    .font(.caption.weight(.bold))
                Text("\(count) channels · keys remain local")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }
            Spacer()
        }
    }
}

private struct ChannelCard: View {
    let name: String
    let lastMessage: String?
    let lastSender: String?
    let messageCount: Int?
    let lastActivity: Date
    let isMonitored: Bool
    let isSelected: Bool
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: isMonitored ? "lock.bubble.fill" : "number")
                .font(.callout.weight(.bold))
                .foregroundStyle(isMonitored ? NodeScopeStyle.activity : NodeScopeStyle.signal)
                .frame(width: 38, height: 38)
                .background(
                    (isMonitored ? NodeScopeStyle.activity : NodeScopeStyle.signal).opacity(0.13),
                    in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                )

            VStack(alignment: .leading, spacing: 7) {
                // A long name keeps its line and moves the count and time beneath it, rather
                // than breaking mid-word beside them in a narrow sidebar.
                ViewThatFits(in: .horizontal) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        nameText
                            .fixedSize()
                        Spacer()
                        activityDetails
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        nameText
                            .lineLimit(1)
                            .truncationMode(.tail)
                        HStack(spacing: 8) {
                            activityDetails
                        }
                    }
                }
                if let lastMessage {
                    if let lastSender {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 4) {
                                Image(systemName: "person.wave.2.fill")
                                Text(lastSender)
                            }
                            .font(.monaspace(.caption2).weight(.bold))
                            .foregroundStyle(SenderColor.color(for: lastSender, colorScheme: colorScheme))

                            Text(lastMessage)
                                .font(.subheadline)
                                .foregroundStyle(.primary)
                                .lineLimit(2)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 7)
                        .background(
                            SenderColor.bubbleFill(for: lastSender, colorScheme: colorScheme),
                            in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                        )
                        .overlay {
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(SenderColor.bubbleStroke(for: lastSender, colorScheme: colorScheme), lineWidth: 1)
                        }
                    } else {
                        Text(lastMessage)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                    }
                }
            }
        }
        .padding(14)
        .instrumentCard(isSelected: isSelected)
    }

    private var nameText: some View {
        Text(name)
            .font(.monaspace(.headline))
    }

    @ViewBuilder
    private var activityDetails: some View {
        if let messageCount {
            HStack(spacing: 4) {
                Image(systemName: "bubble.left.fill")
                Text(messageCount, format: .number)
            }
            .font(.caption2.weight(.semibold))
            .foregroundStyle(.secondary)
            .fixedSize()
        }
        if lastActivity != .distantPast {
            Text(RelativeTime.string(from: lastActivity))
                .font(.caption2)
                .foregroundStyle(.tertiary)
                .fixedSize()
        }
    }
}

private struct ChannelSkeletonRow: View {
    var body: some View {
        HStack(spacing: 12) {
            RoundedRectangle(cornerRadius: 12)
                .fill(NodeScopeStyle.signal.opacity(0.12))
                .frame(width: 38, height: 38)
            VStack(alignment: .leading, spacing: 9) {
                Capsule().fill(.quaternary).frame(width: 120, height: 12)
                Capsule().fill(.quaternary).frame(height: 10)
                Capsule().fill(.quaternary).frame(width: 72, height: 8)
            }
        }
        .padding(14)
        .instrumentCard()
        .redacted(reason: .placeholder)
        .modifier(SkeletonPulseModifier())
        .accessibilityLabel("Loading channel")
    }
}

private struct SkeletonPulseModifier: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var isDimmed = false

    func body(content: Content) -> some View {
        content
            .opacity(isDimmed && !reduceMotion ? 0.58 : 1)
            .onAppear {
                guard !reduceMotion else { return }
                isDimmed = true
            }
            .onChange(of: reduceMotion) {
                isDimmed = !reduceMotion
            }
            .animation(
                reduceMotion ? nil : .easeInOut(duration: 0.9).repeatForever(autoreverses: true),
                value: isDimmed
            )
    }
}
