import SwiftUI

struct ObserversListScreen: View {
    let resetID: UUID

    @Environment(AnalyzerSettings.self) private var settings
    @Environment(RegionFilterStore.self) private var regionFilter
    @Environment(LiveFeedService.self) private var liveFeed
    @Environment(AppNavigationStore.self) private var appNavigationStore
    @Environment(\.scenePhase) private var scenePhase
    @State private var liveConsumer = UUID()
    @State private var isVisible = false
    @State private var viewModel = ObserversViewModel()
    @State private var selectedObserverID: MeshObserver.ID?
    @State private var selectedObserverSnapshot: MeshObserver?
    @State private var preferredCompactColumn = NavigationSplitViewColumn.sidebar
    @State private var searchText = ""
    @State private var isSearchPresented = false
    @State private var isFiltersPresented = false
    @State private var visibleObservers: [MeshObserver] = []
    @State private var availableModels: [String] = []
    @AnalyzerPreference("observers.activityFilter") private var activityFilter = ObserverActivityFilter.all
    @AnalyzerPreference("observers.selectedModel") private var selectedModel: String? = nil
    @AnalyzerPreference("observers.sortOption") private var sortOption = ObserverSortOption.recent
    @State private var lastHandledNavigationRequestID: UUID?

    var body: some View {
        AdaptiveListDetailNavigation(preferredCompactColumn: $preferredCompactColumn) {
            List {
                ObserversHeader(
                    isConnected: liveFeed.isConnected,
                    isSearchPresented: isSearchPresented,
                    toggleSearch: toggleSearch,
                    filterCount: activeFilterCount,
                    filterSummary: filterSummary,
                    showFilters: { isFiltersPresented = true }
                )
                .instrumentListRow(top: 18, bottom: 10)

                if isSearchPresented {
                    InstrumentSearchField(text: $searchText, prompt: "Search observer nodes")
                        .instrumentListRow(top: 0, bottom: 8)
                }

                if liveFeed.usesBrowseSnapshots, liveFeed.observerNeedsRecovery {
                    HStack {
                        Text("Observer status may be outdated.")
                        if liveFeed.observerRecoveryError != nil {
                            Button("Retry") { liveFeed.refreshObservers() }
                        }
                    }
                    .font(.caption)
                    .instrumentListRow(top: 0, bottom: 8)
                }

                if viewModel.isLoading {
                    LoadingIndicator(title: String(localized: "Polling observer network"))
                        .instrumentListRow(top: 0, bottom: 8)
                }

                if !viewModel.isLoading,
                   viewModel.lastUpdatedAt != nil || viewModel.errorMessage != nil {
                    DataLoadStatusView(
                        lastUpdatedAt: viewModel.lastUpdatedAt,
                        errorMessage: viewModel.errorMessage,
                        hasContent: !viewModel.observers.isEmpty,
                        retry: retryObserverLoad
                    )
                    .instrumentListRow(top: 0, bottom: 8)
                }

                if !visibleObservers.isEmpty {
                    ObserverSummaryGrid(
                        observerCount: visibleObservers.count,
                        packetCount: MeshObserver.total(visibleObservers.map(\.packetCount)),
                        hourlyCount: MeshObserver.total(visibleObservers.map(\.packetsLastHour))
                    )
                    .instrumentListRow(top: 2, bottom: 12)
                }

                AdaptiveSidebarSection {
                    if viewModel.isLoading && viewModel.observers.isEmpty {
                        ForEach(0..<4, id: \.self) { _ in
                            ObserverSkeletonCard()
                                .instrumentListRow()
                        }
                    } else {
                        ForEach(visibleObservers) { observer in
                            Button {
                                selectedObserverSnapshot = observerBaseline.first { $0.id == observer.id }
                                selectedObserverID = observer.id
                                preferredCompactColumn = .detail
                            } label: {
                                ObserverStatusCard(
                                    name: observer.name ?? observer.id,
                                    iata: observer.iata,
                                    model: observer.model,
                                    lastSeen: observer.lastSeen,
                                    online: observer.online,
                                    packetCount: observer.packetCount,
                                    packetsLastHour: observer.packetsLastHour,
                                    batteryMv: observer.batteryMv,
                                    noiseFloor: observer.noiseFloor,
                                    isSelected: selectedObserverID == observer.id
                                )
                            }
                            .buttonStyle(.plain)
                            .instrumentListRow()
                        }
                    }
                } header: {
                    Text("Observer Nodes")
                        .font(.caption.weight(.bold))
                        .foregroundStyle(.secondary)
                        .textCase(.uppercase)
                }
            }
            .adaptiveSidebarListStyle(meshBackground: true)
            .adaptiveScrollContentWidth()
            .toolbar(.hidden, for: .navigationBar)
            .overlay {
                if visibleObservers.isEmpty && !viewModel.isLoading
                    && !(liveFeed.usesBrowseSnapshots && liveFeed.observerNeedsRecovery) {
                    ObserverEmptyState()
                }
            }
        } detail: {
            if let selectedObserver {
                ObserverDetailScreen(observer: selectedObserver)
                    .id(selectedObserver.id)
            } else {
                ContentUnavailableView(
                    String(localized: "Select an Observer"),
                    systemImage: "antenna.radiowaves.left.and.right",
                    description: Text("Choose an observer to see its activity and signal data.")
                )
                .background(MeshBackground(subdued: true).ignoresSafeArea())
            }
        }
        .sheet(isPresented: $isFiltersPresented) {
            ObserverFiltersSheet(
                activityFilter: $activityFilter,
                selectedModel: $selectedModel,
                sortOption: $sortOption,
                availableModels: availableModels
            )
            .presentationDetents([.medium, .large])
            .presentationDragIndicator(.visible)
        }
        .onChange(of: resetID) {
            selectedObserverID = nil
            selectedObserverSnapshot = nil
            preferredCompactColumn = .sidebar
            searchText = ""
            isSearchPresented = false
            isFiltersPresented = false
        }
        .task(id: settings.sourceSession.id) {
            selectedObserverID = nil
            selectedObserverSnapshot = nil
            viewModel.configure(settings: settings)
            updateObserverDemand()
            if !liveFeed.usesBrowseSnapshots { await viewModel.loadObservers() }
            updateVisibleObservers()
            openRequestedObserverIfAvailable()
        }
        .refreshable {
            if liveFeed.usesBrowseSnapshots {
                liveFeed.refreshObservers()
            } else {
                await viewModel.loadObservers(forceRefresh: true)
            }
            updateVisibleObservers()
        }
        .keyboardCommand(.refresh, action: retryObserverLoad)
        .keyboardCommand(.search, action: toggleSearch)
        .onChange(of: viewModel.observers) { updateVisibleObservers() }
        .onChange(of: liveFeed.beaconObserverSequence) {
            updateVisibleObservers()
            openRequestedObserverIfAvailable()
        }
        .onAppear { isVisible = true; updateObserverDemand() }
        .onDisappear { isVisible = false; liveFeed.setDemand(nil, for: liveConsumer) }
        .onChange(of: scenePhase) { updateObserverDemand() }
        .onChange(of: regionFilter.selectedRegion) { updateVisibleObservers() }
        .onChange(of: searchText) { updateVisibleObservers() }
        .onChange(of: activityFilter) { updateVisibleObservers() }
        .onChange(of: selectedModel) { updateVisibleObservers() }
        .onChange(of: sortOption) { updateVisibleObservers() }
        .onChange(of: selectedObserverID) { _, selectedID in
            guard let selectedID else {
                selectedObserverSnapshot = nil
                return
            }
            selectedObserverSnapshot = observerBaseline.first { $0.id == selectedID } ?? selectedObserverSnapshot
        }
        .onChange(of: appNavigationStore.requestID) { openRequestedObserverIfAvailable() }
    }

    private var selectedObserver: MeshObserver? {
        guard let selectedObserverID else { return nil }
        if let currentObserver = observer(matching: selectedObserverID) {
            return currentObserver
        }
        guard !liveFeed.usesBrowseSnapshots, selectedObserverSnapshot?.id == selectedObserverID else { return nil }
        return selectedObserverSnapshot.map(applyingLiveStatus)
    }

    private func observer(matching id: MeshObserver.ID) -> MeshObserver? {
        observerBaseline.first { $0.id == id }.map(applyingLiveStatus)
    }

    private var observerBaseline: [MeshObserver] {
        if liveFeed.usesBrowseSnapshots {
            return liveFeed.recoveredObservers(sourceSessionID: settings.sourceSession.id) ?? []
        }
        return viewModel.observers
    }

    private func updateObserverDemand() {
        liveFeed.setDemand(isVisible && scenePhase == .active
                           ? .init(configuration: .init(recoverObservers: true)) : nil, for: liveConsumer)
    }

    private func applyingLiveStatus(_ observer: MeshObserver) -> MeshObserver {
        let statuses = liveFeed.beaconObserverStatuses(sourceSessionID: settings.sourceSession.id)
        return statuses[observer.id.lowercased()]?.applying(to: observer) ?? observer
    }

    private func retryObserverLoad() {
        Task {
            if liveFeed.usesBrowseSnapshots {
                liveFeed.refreshObservers()
            } else {
                await viewModel.loadObservers(forceRefresh: true)
            }
            updateVisibleObservers()
        }
    }

    private func openRequestedObserverIfAvailable() {
        guard lastHandledNavigationRequestID != appNavigationStore.requestID else { return }
        if case .activeObservers = appNavigationStore.destination {
            lastHandledNavigationRequestID = appNavigationStore.requestID
            activityFilter = .recent
            updateVisibleObservers()
            return
        }
        guard case .observer(let observerID) = appNavigationStore.destination,
              let observer = observerBaseline.first(where: { $0.id == observerID }) else { return }
        lastHandledNavigationRequestID = appNavigationStore.requestID
        selectedObserverSnapshot = observer
        selectedObserverID = observer.id
        preferredCompactColumn = .detail
    }

    private func toggleSearch() {
        withAnimation(.easeInOut(duration: 0.2)) {
            isSearchPresented.toggle()
            if !isSearchPresented {
                searchText = ""
            }
        }
    }

    private func updateVisibleObservers() {
        let query = searchText.trimmingCharacters(in: .whitespacesAndNewlines)
        availableModels = Array(Set(observerBaseline.compactMap(\.model))).sorted()

        let filtered = observerBaseline.map(applyingLiveStatus).filter { observer in
            let matchesRegion = regionFilter.includes(observer.iata)
            let matchesActivity = activityFilter == .all || observer.isRecentlySeen
            let matchesModel = selectedModel == nil || observer.model == selectedModel
            let matchesQuery = query.isEmpty
                || observer.name?.localizedCaseInsensitiveContains(query) == true
                || observer.id.localizedCaseInsensitiveContains(query)
                || observer.iata?.localizedCaseInsensitiveContains(query) == true
                || observer.model?.localizedCaseInsensitiveContains(query) == true
            return matchesRegion && matchesActivity && matchesModel && matchesQuery
        }

        visibleObservers = filtered.sorted { lhs, rhs in
            switch sortOption {
            case .recent:
                MeshObserver.moreRecentlySeen(lhs, than: rhs)
            case .hourlyPackets:
                lhs.packetsLastHour == rhs.packetsLastHour
                    ? MeshObserver.moreRecentlySeen(lhs, than: rhs)
                    : (lhs.packetsLastHour ?? -1) > (rhs.packetsLastHour ?? -1)
            case .totalPackets:
                lhs.packetCount == rhs.packetCount
                    ? MeshObserver.moreRecentlySeen(lhs, than: rhs)
                    : (lhs.packetCount ?? -1) > (rhs.packetCount ?? -1)
            case .name:
                (lhs.name ?? lhs.id).localizedCaseInsensitiveCompare(rhs.name ?? rhs.id) == .orderedAscending
            }
        }
    }

    private var activeFilterCount: Int {
        (regionFilter.selectedRegion == nil ? 0 : 1)
            + (activityFilter == .all ? 0 : 1)
            + (selectedModel == nil ? 0 : 1)
            + (sortOption == .recent ? 0 : 1)
    }

    private var filterSummary: String {
        var values = [regionFilter.selectedRegion.map(regionFilter.label(for:)) ?? String(localized: "Entire network")]
        if activityFilter != .all {
            values.append(String(localized: activityFilter.title))
        }
        if let selectedModel {
            values.append(selectedModel)
        }
        if sortOption != .recent {
            values.append(String(localized: sortOption.title))
        }
        return values.formatted(.list(type: .and, width: .narrow))
    }
}

private enum ObserverActivityFilter: String, Codable, CaseIterable, Identifiable {
    case all
    case recent

    var id: String { rawValue }
    var title: LocalizedStringResource {
        switch self {
        case .all: "All Activity"
        case .recent: "Active in 15 Minutes"
        }
    }
}

private enum ObserverSortOption: String, Codable, CaseIterable, Identifiable {
    case recent
    case hourlyPackets
    case totalPackets
    case name

    var id: String { rawValue }
    var title: LocalizedStringResource {
        switch self {
        case .recent: "Recently Seen"
        case .hourlyPackets: "Packets per Hour"
        case .totalPackets: "Total Packets"
        case .name: "Name"
        }
    }
}

private struct ObserversHeader: View {
    let isConnected: Bool
    let isSearchPresented: Bool
    let toggleSearch: () -> Void
    let filterCount: Int
    let filterSummary: String
    let showFilters: () -> Void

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
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("Observers")
                    .font(.monaspace(.largeTitle).bold())
                LearnButton(term: .observer)
            }
            HStack(spacing: 6) {
                Circle()
                    .fill(isConnected ? NodeScopeStyle.healthy : NodeScopeStyle.activity)
                    .frame(width: 7, height: 7)
                Text(isConnected ? "Network telemetry live" : "Reconnecting")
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
            .accessibilityLabel("Filter and sort observers")
            .accessibilityValue(filterCount == 0 ? "No filters active" : "\(filterCount) active")

            Button(action: toggleSearch) {
                Image(systemName: isSearchPresented ? "xmark" : "magnifyingglass")
                    .font(.monaspace(.body).weight(.semibold))
                    .foregroundStyle(NodeScopeStyle.signal)
                    .frame(width: 40, height: 40)
                    .nodeScopeFloatingGlass(cornerRadius: 20)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isSearchPresented ? "Close observer search" : "Search observers")
        }
    }
}

private struct ObserverFiltersSheet: View {
    @Environment(RegionFilterStore.self) private var regionFilter
    @Environment(\.dismiss) private var dismiss
    @Binding var activityFilter: ObserverActivityFilter
    @Binding var selectedModel: String?
    @Binding var sortOption: ObserverSortOption
    let availableModels: [String]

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

                Section("Activity") {
                    ForEach(ObserverActivityFilter.allCases) { option in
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

                Section("Hardware") {
                    Button {
                        selectedModel = nil
                    } label: {
                        Label("All Models", systemImage: selectedModel == nil ? "checkmark" : "cpu")
                            .foregroundStyle(.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    ForEach(availableModels, id: \.self) { model in
                        Button {
                            selectedModel = model
                        } label: {
                            Label(model, systemImage: selectedModel == model ? "checkmark" : "cpu")
                                .foregroundStyle(.primary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .instrumentListRows()

                Section("Sort By") {
                    ForEach(ObserverSortOption.allCases) { option in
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
            .navigationTitle("Observer Filters")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Reset") {
                        regionFilter.selectedRegion = nil
                        activityFilter = .all
                        selectedModel = nil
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

private struct ObserverSummaryGrid: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let observerCount: Int
    let packetCount: Int?
    let hourlyCount: Int?

    var body: some View {
        let layout = dynamicTypeSize.isAccessibilitySize
            ? AnyLayout(VStackLayout(spacing: 8))
            : AnyLayout(HStackLayout(spacing: 8))

        layout {
            ObserverMetric(value: observerCount.formatted(), label: "Nodes", symbol: "antenna.radiowaves.left.and.right")
            ObserverMetric(value: hourlyCount?.formatted() ?? String(localized: "Unknown"), label: "Packets / Hr", symbol: "waveform.path.ecg")
            ObserverMetric(value: packetCount?.formatted(.number.notation(.compactName)) ?? String(localized: "Unknown"), label: "Packets", symbol: "shippingbox.fill")
        }
    }
}

private struct ObserverMetric: View {
    let value: String
    let label: LocalizedStringKey
    let symbol: String

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Image(systemName: symbol)
                .font(.monaspace(.caption).weight(.bold))
                .foregroundStyle(NodeScopeStyle.signal)
            Text(value)
                .font(.monaspace(.headline))
            Text(label)
                .font(.caption2.weight(.medium))
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(12)
        .instrumentCard()
    }
}

private struct ObserverStatusCard: View {
    let name: String
    let iata: String?
    let model: String?
    let lastSeen: Date?
    let online: Bool?
    let packetCount: Int?
    let packetsLastHour: Int?
    let batteryMv: Int?
    let noiseFloor: Double?
    let isSelected: Bool

    private var isRecent: Bool {
        online ?? (lastSeen.map { $0.timeIntervalSinceNow > -900 } ?? false)
    }

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            ZStack {
                Circle()
                    .fill((isRecent ? NodeScopeStyle.healthy : NodeScopeStyle.activity).opacity(0.14))
                    .frame(width: 42, height: 42)
                Image(systemName: "antenna.radiowaves.left.and.right")
                    .foregroundStyle(isRecent ? NodeScopeStyle.healthy : NodeScopeStyle.activity)
            }

            VStack(alignment: .leading, spacing: 9) {
                HStack(alignment: .firstTextBaseline) {
                    Text(name)
                        .font(.monaspace(.headline))
                        .lineLimit(1)
                    Spacer()
                    if let online {
                        if online { Text("Online") } else { Text("Offline") }
                    } else if let lastSeen {
                        Text(lastSeen, style: .relative)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    } else {
                        Text("Unknown")
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                }

                HStack(spacing: 6) {
                    if let iata {
                        ObserverChip(text: iata, symbol: "mappin.and.ellipse", color: NodeScopeStyle.signal)
                    }
                    if let model {
                        ObserverChip(text: model, symbol: "cpu", color: .secondary)
                    }
                }

                VStack(alignment: .leading, spacing: 6) {
                    HStack(spacing: 16) {
                        Label(packetsLastHour.map { "\($0.formatted())/hr" } ?? String(localized: "Unknown"), systemImage: "waveform")
                        Label(packetCount?.formatted(.number.notation(.compactName)) ?? String(localized: "Unknown"), systemImage: "shippingbox")
                    }
                    HStack(spacing: 16) {
                        if let batteryMv {
                            Label("\(batteryMv) mV", systemImage: "battery.75percent")
                        }
                        if let noiseFloor {
                            Label("\(noiseFloor, specifier: "%.0f") dB", systemImage: "speaker.wave.1")
                        }
                    }
                }
                .font(.caption2.weight(.semibold))
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(14)
        .instrumentCard(isSelected: isSelected)
    }
}

private struct ObserverChip: View {
    let text: String
    let symbol: String
    let color: Color

    var body: some View {
        Label(text, systemImage: symbol)
            .font(.caption2.weight(.semibold))
            .foregroundStyle(color)
            .padding(.horizontal, 8)
            .padding(.vertical, 4)
            .background(color.opacity(0.1), in: Capsule())
            .lineLimit(1)
    }
}

private struct ObserverSkeletonCard: View {
    var body: some View {
        HStack(spacing: 12) {
            Circle().fill(NodeScopeStyle.signal.opacity(0.12)).frame(width: 42, height: 42)
            VStack(alignment: .leading, spacing: 9) {
                Capsule().fill(.quaternary).frame(width: 150, height: 12)
                Capsule().fill(.quaternary).frame(width: 100, height: 9)
                Capsule().fill(.quaternary).frame(height: 8)
            }
        }
        .padding(14)
        .instrumentCard()
        .redacted(reason: .placeholder)
        .accessibilityLabel("Loading observer")
    }
}

private struct ObserverEmptyState: View {
    var body: some View {
        VStack(spacing: 12) {
            MeshNodeMotif(color: NodeScopeStyle.signal)
            Text("No observers in range")
                .font(.headline)
            Text("Try another region or pull to refresh the network.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(24)
    }
}

private extension View {
    func instrumentListRow(top: CGFloat = 6, bottom: CGFloat = 6) -> some View {
        listRowInsets(EdgeInsets(top: top, leading: 20, bottom: bottom, trailing: 20))
            .listRowBackground(Color.clear)
            .listRowSeparator(.hidden)
    }
}
