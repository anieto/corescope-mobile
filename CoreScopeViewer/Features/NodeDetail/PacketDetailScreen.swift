import SwiftUI
import UIKit

struct PacketDetailScreen: View {
    let message: ChannelMessage
    private let summaryObservationCount: Int?
    private let summaryHops: Int?
    @Environment(AnalyzerSettings.self) private var settings
    @Environment(PacketReplayStore.self) private var replayStore
    @Environment(RecentItemsStore.self) private var recentItemsStore
    @State private var viewModel = PacketDetailViewModel()
    @State private var selectedRouteIndex = PacketReplayStore.allRoutes

    init(message: ChannelMessage) {
        self.message = message
        summaryObservationCount = message.repeats
        summaryHops = message.hops
    }

    init(packetHash: String, timestamp: Date, snr: Double?) {
        message = ChannelMessage(
            sender: "",
            text: "",
            timestamp: timestamp,
            senderTimestamp: nil,
            packetId: nil,
            packetHash: packetHash,
            repeats: 0,
            observers: [],
            hops: 0,
            snr: snr
        )
        summaryObservationCount = nil
        summaryHops = nil
    }

    var body: some View {
        ScrollViewReader { scroller in
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if viewModel.isLoading {
                    LoadingIndicator(title: String(localized: "Loading packet…"))
                        .frame(maxWidth: .infinity, alignment: .leading)
                }

                DataLoadStatusView(
                    lastUpdatedAt: viewModel.lastUpdatedAt,
                    errorMessage: viewModel.errorMessage,
                    hasContent: viewModel.detail != nil,
                    retry: retryPacket
                )

                if !message.text.isEmpty {
                    PacketMessageCard(sender: message.sender, text: message.text)
                }

                PacketIdentityCard(
                    hash: message.packetHash,
                    type: viewModel.detail?.packet.payloadTypeName,
                    observationCount: viewModel.detail?.observationCount ?? summaryObservationCount,
                    hops: summaryHops,
                    snr: message.snr
                )

                if let detail = viewModel.detail {
                    let routes = routeOptions(from: detail)
                    PacketRouteCard(
                        routes: routes,
                        selection: $selectedRouteIndex,
                        replay: {
                            replayStore.replay(
                                routes: routes,
                                selectedIndex: selectedRouteIndex,
                                packetHash: detail.packet.hash,
                                observedAt: detail.packet.timestamp,
                                snr: detail.packet.snr,
                                rssi: detail.packet.rssi,
                                sender: message.sender,
                                messageText: message.text
                            )
                        }
                    )
                    .id(routeCardID)

                    PacketObserversCard(
                        observations: detail.observations,
                        routeIndex: { RouteOptions.index(for: $0.resolvedPath ?? [], in: routes) },
                        selectedRouteIndex: selectedRouteIndex,
                        showRoute: { index in
                            selectedRouteIndex = index
                            withAnimation(.easeInOut(duration: 0.3)) {
                                scroller.scrollTo(routeCardID, anchor: .top)
                            }
                        }
                    )
                    if !detail.brokers.isEmpty {
                        PacketDetailCard(title: "Received via", symbol: "antenna.radiowaves.left.and.right") {
                            Text(detail.brokers.joined(separator: ", "))
                                .font(.monaspace(.subheadline))
                        }
                    }
                    PacketTechnicalCard(packet: detail.packet)
                }
            }
            .padding(16)
            .adaptiveContentWidth()
        }
        }
        .background(MeshBackground(subdued: true).ignoresSafeArea())
        .navigationTitle("Packet")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Menu {
                    Button {
                        UIPasteboard.general.string = message.packetHash
                    } label: {
                        Label("Copy Packet Hash", systemImage: "doc.on.doc")
                    }
                    if let url = NodeScopeDeepLink.packet(message.packetHash).url {
                        ShareLink(item: url) {
                            Label("Share Packet Link", systemImage: "square.and.arrow.up")
                        }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
                .accessibilityLabel("Packet actions")
            }
        }
        .onAppear {
            recentItemsStore.record(
                message: message,
                source: AnalyzerSettings.normalizedHost(settings.host)
            )
        }
        .task {
            viewModel.configure(settings: settings)
            await viewModel.loadPacket(hash: message.packetHash)
            selectedRouteIndex = PacketReplayStore.allRoutes
        }
    }

    private func retryPacket() {
        Task {
            await viewModel.loadPacket(hash: message.packetHash)
            selectedRouteIndex = PacketReplayStore.allRoutes
        }
    }

    private let routeCardID = "packet-route"

    /// The packet's distinct routes, each named by the observers that heard it.
    private func routeOptions(from detail: PacketDetailResponse) -> [RouteOption] {
        RouteOptions.make(from: detail.observations.map { observation in
            HeardPath(
                path: observation.resolvedPath ?? [],
                hearing: observation.observerName.map {
                    RouteHearing(observer: $0, region: observation.observerIata, snr: observation.snr, rssi: observation.rssi)
                }
            )
        })
    }
}

private struct PacketMessageCard: View {
    let sender: String
    let text: String
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        PacketDetailCard(title: "Message", symbol: "message.fill") {
            VStack(alignment: .center, spacing: 6) {
                Text(sender)
                    .font(.monaspace(.subheadline).weight(.semibold))
                    .foregroundStyle(SenderColor.color(for: sender, colorScheme: colorScheme))
                Text(text)
                    .font(.body)
                    .foregroundStyle(.primary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .textSelection(.enabled)
            }
            .frame(maxWidth: .infinity)
            .padding(14)
            .background(
                SenderColor.bubbleFill(for: sender, colorScheme: colorScheme),
                in: RoundedRectangle(cornerRadius: 14, style: .continuous)
            )
            .overlay {
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(SenderColor.bubbleStroke(for: sender, colorScheme: colorScheme), lineWidth: 1)
            }
        }
    }
}

private struct PacketIdentityCard: View {
    let hash: String
    let type: String?
    let observationCount: Int?
    let hops: Int?
    let snr: Double?

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 12) {
                Image(systemName: "waveform.path.ecg.rectangle.fill")
                    .font(.monaspace(.title2))
                    .foregroundStyle(.white)
                    .frame(width: 48, height: 48)
                    .background(NodeScopeStyle.signal, in: RoundedRectangle(cornerRadius: 14))
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 4) {
                        Text(type ?? "Loading packet")
                            .font(.monaspace(.title2).bold())
                        if type == "ADVERT" {
                            LearnButton(term: .advert)
                        }
                    }
                    Text(hash.uppercased())
                        .font(.monaspace(.caption))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .textSelection(.enabled)
                }
            }

            HStack(spacing: 8) {
                PacketMetricTile(value: observationCount?.formatted() ?? "—", label: "Observations", symbol: "ear.fill", learn: .observation)
                PacketMetricTile(value: hops?.formatted() ?? "—", label: "Hops", symbol: "point.3.connected.trianglepath.dotted", learn: .hop)
                PacketMetricTile(
                    value: snr.map { $0.formatted(.number.precision(.fractionLength(1))) } ?? "—",
                    label: "SNR dB",
                    symbol: "waveform",
                    learn: .snr
                )
            }
        }
        .padding(16)
        .instrumentCard()
    }
}

private struct PacketMetricTile: View {
    let value: String
    let label: LocalizedStringKey
    let symbol: String
    var learn: GlossaryTerm?

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            HStack {
                Image(systemName: symbol)
                    .font(.monaspace(.caption).weight(.bold))
                    .foregroundStyle(NodeScopeStyle.signal)
                Spacer(minLength: 0)
                if let learn {
                    LearnButton(term: learn)
                }
            }
            Text(value)
                .font(.monaspace(.headline))
            Text(label)
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(10)
        .background(NodeScopeStyle.signal.opacity(0.08), in: RoundedRectangle(cornerRadius: 12))
    }
}

private struct PacketRouteCard: View {
    let routes: [RouteOption]
    @Binding var selection: Int
    let replay: () -> Void

    var body: some View {
        PacketDetailCard(title: "Route", symbol: "point.topleft.down.curvedto.point.bottomright.up", learn: .route) {
            if routes.isEmpty {
                Text("No mappable route was recorded for this packet.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            } else {
                if routes.count > 1 {
                    RoutePicker(options: routes, selection: $selection, allowsAll: true)
                        .tint(NodeScopeStyle.signal)
                } else {
                    HStack {
                        Text(routes[0].heardBy.isEmpty ? "Resolved Path" : "Route")
                        Spacer()
                        Text("\(routes[0].hops) hops")
                            .foregroundStyle(.secondary)
                    }
                    .font(.subheadline.weight(.semibold))
                }

                if let shown = PacketReplayStore.singleRoute(selection, count: routes.count) {
                    RouteHopPreview(hopCount: routes[shown].hops)
                    RouteHearersView(option: routes[shown])
                } else {
                    AllRoutesNote(count: routes.count)
                }

                Button(action: replay) {
                    Label("Replay on Map", systemImage: "play.fill")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(NodeScopeStyle.activity)
            }
        }
    }
}

private struct RouteHopPreview: View {
    let hopCount: Int

    var body: some View {
        HStack(spacing: 0) {
            ForEach(0..<min(hopCount, 7), id: \.self) { index in
                Circle()
                    .fill(index == 0 || index == min(hopCount, 7) - 1 ? NodeScopeStyle.activity : NodeScopeStyle.signal)
                    .frame(width: 8, height: 8)
                if index < min(hopCount, 7) - 1 {
                    Capsule()
                        .fill(NodeScopeStyle.signal.opacity(0.45))
                        .frame(maxWidth: .infinity, minHeight: 2, maxHeight: 2)
                }
            }
        }
        .frame(height: 20)
        .accessibilityLabel("Route with \(hopCount) hops")
    }
}

private struct PacketObserversCard: View {
    let observations: [PacketObservation]
    /// Which route an observation's path belongs to, if any.
    let routeIndex: (PacketObservation) -> Int?
    let selectedRouteIndex: Int
    let showRoute: (Int) -> Void
    @State private var isExpanded = false

    private var visibleObservations: ArraySlice<PacketObservation> {
        observations.prefix(isExpanded ? observations.count : 3)
    }

    var body: some View {
        PacketDetailCard(title: "Observers", symbol: "antenna.radiowaves.left.and.right", learn: .observer) {
            VStack(spacing: 0) {
                ForEach(visibleObservations) { observation in
                    HStack(spacing: 10) {
                        Image(systemName: "antenna.radiowaves.left.and.right")
                            .font(.caption)
                            .foregroundStyle(NodeScopeStyle.healthy)
                            .frame(width: 32, height: 32)
                            .background(NodeScopeStyle.healthy.opacity(0.13), in: Circle())
                        VStack(alignment: .leading, spacing: 2) {
                            Text(observation.observerName ?? "Unknown observer")
                                .font(.monaspace(.subheadline).weight(.semibold))
                                .lineLimit(1)
                            HStack(spacing: 8) {
                                Text(observation.observerIata ?? "Unknown region")
                                if let rssi = observation.rssi {
                                    Text("\(rssi, specifier: "%.0f") RSSI")
                                }
                            }
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                        }
                        Spacer()
                        VStack(alignment: .trailing, spacing: 3) {
                            if let snr = observation.snr {
                                Text("\(snr, specifier: "%.1f") dB")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(NodeScopeStyle.signal)
                            }
                            if let index = routeIndex(observation) {
                                RouteTag(isShown: index == selectedRouteIndex, shownText: String(localized: "Shown above")) {
                                    showRoute(index)
                                }
                            }
                        }
                    }
                    .padding(.vertical, 9)
                    if observation.id != visibleObservations.last?.id {
                        Divider().opacity(0.3)
                    }
                }
            }

            if observations.count > 3 {
                Button {
                    withAnimation(.easeInOut(duration: 0.22)) {
                        isExpanded.toggle()
                    }
                } label: {
                    HStack {
                        Text(isExpanded ? "Show less" : "Show all \(observations.count) observations")
                        Spacer()
                        Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                    }
                    .font(.monaspace(.caption).weight(.bold))
                    .foregroundStyle(NodeScopeStyle.signal)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 9)
                    .background(NodeScopeStyle.signal.opacity(0.09), in: Capsule())
                }
                .buttonStyle(.plain)
            }
        }
    }
}

private struct PacketTechnicalCard: View {
    let packet: Packet
    @State private var isExpanded = false

    var body: some View {
        PacketDetailCard(title: "Technical Data", symbol: "chevron.left.forwardslash.chevron.right") {
            Button {
                withAnimation(.easeInOut(duration: 0.22)) {
                    isExpanded.toggle()
                }
            } label: {
                HStack {
                    Text(isExpanded ? "Hide raw packet" : "Show raw packet")
                    Spacer()
                    Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                }
                .font(.monaspace(.subheadline).weight(.semibold))
                .foregroundStyle(NodeScopeStyle.signal)
            }
            .buttonStyle(.plain)

            if isExpanded {
                if let decodedJson = packet.decodedJson {
                    Text(decodedJson)
                        .font(.monaspace(.caption2))
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if let rawHex = packet.rawHex {
                    Text(rawHex.uppercased())
                        .font(.monaspace(.caption2))
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
        }
    }
}

private struct PacketDetailCard<Content: View>: View {
    let title: LocalizedStringKey
    let symbol: String
    let learn: GlossaryTerm?
    @ViewBuilder let content: Content

    init(title: LocalizedStringKey, symbol: String, learn: GlossaryTerm? = nil, @ViewBuilder content: () -> Content) {
        self.title = title
        self.symbol = symbol
        self.learn = learn
        self.content = content()
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 4) {
                Label(title, systemImage: symbol)
                    .font(.monaspace(.headline))
                    .foregroundStyle(NodeScopeStyle.signal)
                if let learn {
                    LearnButton(term: learn)
                }
            }
            content
        }
        .padding(16)
        .instrumentCard()
    }
}
