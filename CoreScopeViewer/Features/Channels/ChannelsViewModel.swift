import Foundation
import Observation

@Observable
@MainActor
final class ChannelsViewModel {
    var channels: [MeshChannel] = []
    var messages: [ChannelMessage] = []
    var isLoading = false
    var isLoadingOlderMessages = false
    var hasOlderMessages = false
    private var loadedMessageHash: String?
    private var nextMessageOffset = 0
    private var isLoadingConversation = false
    var errorMessage: String?
    var lastUpdatedAt: Date?
    var recoveredChannel: MeshChannel?

    private var apiClient: (any AnalyzerBackend)?
    private var configuredSourceIdentifier: String?
    private(set) var isChannelListVisible = true

    func setChannelListVisible(_ visible: Bool) {
        isChannelListVisible = visible
        if !visible { stopRegionalPreviewRefresh() }
    }

    /// A channel's latest message as heard in the selected region, by the same rule as the channel
    /// screen: the message's listed observer is in the region. The server's own preview counts a
    /// message if any observer in the region heard it, and since channel messages flood the whole
    /// network that was nearly always the statewide latest. `text` is nil when none of the recent
    /// messages were heard there.
    struct RegionalPreview: Codable, Equatable, Sendable {
        let text: String?
        let sender: String?
        let timestamp: Date?
    }

    /// By channel hash, for `regionalPreviewScope` (the region and source they were worked out for).
    private(set) var regionalPreviews: [String: RegionalPreview] = [:]
    private var regionalPreviewScope: String?
    private struct StoredPreview: Codable, Sendable {
        let activity: Date
        let requestedAt: Date
        let preview: RegionalPreview
    }

    private static let previewLifetime: TimeInterval = 24 * 60 * 60
    private static let previewCooldown: TimeInterval = 60
    private let previewCache: APIResponseCache
    private let previewNow: () -> Date
    private let previewSleep: (TimeInterval) async throws -> Void
    private let fetchPreviewMessages: @Sendable (any AnalyzerBackend, String) async throws -> [ChannelMessage]
    @ObservationIgnored private var previewTask: Task<Void, Never>?
    @ObservationIgnored private var previewWake: Task<Void, Never>?
    private var previewGeneration = UUID()
    private var storedPreviews: [String: StoredPreview] = [:]
    private var previewAttempts: [String: Date] = [:]
    private var previewFailures: [String: Date] = [:]
    private var previewObserverFilter: ((String) -> Bool)?
    private var restoredPreviews = false
    private var openPreviewChannelID: String?

    init(previewCache: APIResponseCache = .shared, previewNow: @escaping () -> Date = Date.init,
         previewSleep: @escaping (TimeInterval) async throws -> Void = { try await Task.sleep(for: .seconds($0)) },
         fetchPreviewMessages: @escaping @Sendable (any AnalyzerBackend, String) async throws -> [ChannelMessage] =
            ChannelsViewModel.fetchRegionalPreview) {
        self.previewCache = previewCache
        self.previewNow = previewNow
        self.previewSleep = previewSleep
        self.fetchPreviewMessages = fetchPreviewMessages
    }

    nonisolated static func fetchRegionalPreview(using backend: any AnalyzerBackend, id: String) async throws -> [ChannelMessage] {
        try await ChannelMessagesCache.shared.load(for: .init(
            source: backend.cacheIdentifier, sessionID: backend.sourceSession.id,
            hash: id, requestIdentifier: id
        ), using: backend).messages
    }

    func configure(settings: AnalyzerSettings) {
        configure(backend: AnalyzerBackendFactory.make(settings: settings))
    }

    func configure(backend client: any AnalyzerBackend) {
        if apiClient?.sourceSession.id != client.sourceSession.id {
            channels = []
            resetRegionalPreviews()
            messages = []
            loadedMessageHash = nil
            hasOlderMessages = false
            isLoading = false
            isLoadingOlderMessages = false
            isLoadingConversation = false
            lastUpdatedAt = nil
            errorMessage = nil
            recoveredChannel = nil
            configuredSourceIdentifier = client.cacheIdentifier
        }
        apiClient = client
    }

    func loadChannels(region: String?, forceRefresh: Bool = false, isLiveRefresh: Bool = false,
                      onCooldown: ((Date) -> Void)? = nil) async {
        guard isChannelListVisible, let apiClient else { return }
        guard supports(.serverChannels, using: apiClient) else { return }
        isLoading = channels.isEmpty
        defer { if apiClient.sourceSession.isCurrent { isLoading = false } }
        do {
            let key = ChannelListCache.Key(
                source: apiClient.cacheIdentifier,
                sessionID: apiClient.sourceSession.id,
                region: region
            )
            let result = try await ChannelListCache.shared.load(
                for: key,
                using: apiClient,
                forceRefresh: forceRefresh,
                isLiveRefresh: isLiveRefresh,
                canStart: { [weak self] in self?.isChannelListVisible == true }
            )
            try apiClient.sourceSession.check()
            try Task.checkCancellation()
            channels = result
            lastUpdatedAt = .now
            errorMessage = nil
        } catch let cooldown as ChannelListCache.LiveCooldown {
            if apiClient.sourceSession.isCurrent { onCooldown?(cooldown.until) }
        } catch {
            guard apiClient.sourceSession.isCurrent, !Task.isCancelled, !(error is CancellationError) else { return }
            errorMessage = error.localizedDescription
        }
    }

    /// Works out `regionalPreviews` for CoreScope, using the channel conversation's observer rule.
    func loadRegionalPreviews(region: String?, openChannelID: String? = nil, listVisible: Bool = true,
                              isInRegion: @escaping (String) -> Bool) {
        guard listVisible, isChannelListVisible else {
            stopRegionalPreviewRefresh()
            return
        }
        guard let apiClient, let region, apiClient.capabilities.contains(.serverChannels),
              !(apiClient is BeaconBackend) else {
            resetRegionalPreviews()
            return
        }
        let scope = "\(apiClient.sourceSession.id)|\(region)"
        if scope != regionalPreviewScope {
            resetRegionalPreviews()
            regionalPreviewScope = scope
        }
        openPreviewChannelID = openChannelID
        previewObserverFilter = isInRegion
        previewFailures.removeAll()
        startRegionalPreviewRefresh(using: apiClient, region: region)
    }

    func stopRegionalPreviewRefresh() {
        previewTask?.cancel()
        previewWake?.cancel()
        previewTask = nil
        previewWake = nil
        previewObserverFilter = nil
        previewGeneration = UUID()
    }

    private func resetRegionalPreviews() {
        stopRegionalPreviewRefresh()
        regionalPreviewScope = nil
        regionalPreviews = [:]
        storedPreviews = [:]
        previewAttempts = [:]
        previewFailures = [:]
        restoredPreviews = false
    }

    private func startRegionalPreviewRefresh(using backend: any AnalyzerBackend, region: String) {
        previewWake?.cancel()
        previewWake = nil
        guard previewTask == nil else { return }
        let generation = previewGeneration
        previewTask = Task { [weak self] in
            await self?.refreshRegionalPreviews(using: backend, region: region, generation: generation)
        }
    }

    private func refreshRegionalPreviews(using backend: any AnalyzerBackend, region: String, generation: UUID) async {
        defer { if generation == previewGeneration { previewTask = nil } }
        let cacheKey = "regional-channel-previews-v2|\(backend.cacheIdentifier)|\(region)"
        if !restoredPreviews {
            let cached: [String: StoredPreview]? = await previewCache.value(for: cacheKey, maximumAge: Self.previewLifetime)
            guard !Task.isCancelled, generation == previewGeneration, backend.sourceSession.isCurrent else { return }
            storedPreviews = (cached ?? [:]).filter { isFreshPreview($0.value, at: previewNow()) }
            previewAttempts.merge(storedPreviews.mapValues(\.requestedAt), uniquingKeysWith: max)
            regionalPreviews = storedPreviews.mapValues(\.preview)
            restoredPreviews = true
        }

        while !Task.isCancelled, generation == previewGeneration, backend.sourceSession.isCurrent {
            guard let isInRegion = previewObserverFilter else { return }
            let now = previewNow()
            let fresh = storedPreviews.filter { isFreshPreview($0.value, at: now) }
            if fresh.count != storedPreviews.count {
                storedPreviews = fresh
                regionalPreviews = fresh.mapValues(\.preview)
            }

            let stale = channels.filter {
                $0.id != openPreviewChannelID &&
                    storedPreviews[$0.hash]?.activity != $0.lastActivity && previewFailures[$0.hash] != $0.lastActivity
            }
            let due = stale.filter { channel in
                previewAttempts[channel.hash].map { now.timeIntervalSince($0) >= Self.previewCooldown } ?? true
            }
            let batch = Array(due.prefix(6))
            guard !batch.isEmpty else {
                if let next = stale.compactMap({ previewAttempts[$0.hash] }).min() {
                    let delay = max(0, next.addingTimeInterval(Self.previewCooldown).timeIntervalSince(now))
                    previewWake = Task { [weak self, previewSleep] in
                        do { try await previewSleep(delay) } catch { return }
                        guard !Task.isCancelled, let self, self.previewGeneration == generation else { return }
                        self.startRegionalPreviewRefresh(using: backend, region: region)
                    }
                }
                return
            }

            for channel in batch { previewAttempts[channel.hash] = now }
            let fetch = fetchPreviewMessages
            let results = await withTaskGroup(of: (MeshChannel, [ChannelMessage]?).self) { group in
                for channel in batch {
                    group.addTask {
                        (channel, try? await fetch(backend, channel.requestIdentifier))
                    }
                }
                var results: [(MeshChannel, [ChannelMessage]?)] = []
                for await result in group { results.append(result) }
                return results
            }
            guard !Task.isCancelled, generation == previewGeneration, backend.sourceSession.isCurrent else { return }
            var updated = false
            for (channel, messages) in results {
                guard let messages else {
                    previewFailures[channel.hash] = channel.lastActivity
                    continue
                }
                let latest = messages.filter { $0.observers.contains(where: isInRegion) }.max { $0.timestamp < $1.timestamp }
                storedPreviews[channel.hash] = StoredPreview(
                    activity: channel.lastActivity, requestedAt: now,
                    preview: RegionalPreview(text: latest?.text, sender: latest?.sender, timestamp: latest?.timestamp)
                )
                updated = true
            }
            if updated {
                regionalPreviews = storedPreviews.mapValues(\.preview)
                await previewCache.store(storedPreviews, for: cacheKey)
            }
        }
    }

    private func isFreshPreview(_ preview: StoredPreview, at now: Date) -> Bool {
        (0...Self.previewLifetime).contains(now.timeIntervalSince(preview.requestedAt))
    }

    static func preload(settings: AnalyzerSettings, region: String?) async {
        let apiClient = AnalyzerBackendFactory.make(settings: settings)
        guard apiClient.capabilities.contains(.serverChannels) else { return }
        let key = ChannelListCache.Key(
            source: apiClient.cacheIdentifier,
            sessionID: apiClient.sourceSession.id,
            region: region
        )
        _ = try? await ChannelListCache.shared.load(for: key, using: apiClient)
    }

    func loadMessages(channel: MeshChannel, forceRefresh: Bool = false, live: Bool = false) async {
        await loadMessages(channel: channel, forceRefresh: forceRefresh, live: live, allowsRecovery: true)
    }

    private func loadMessages(
        channel: MeshChannel,
        forceRefresh: Bool,
        live: Bool,
        allowsRecovery: Bool
    ) async {
        let hash = channel.id
        let requestIdentifier = channel.requestIdentifier
        guard let apiClient else { return }
        guard supports(.serverChannels, using: apiClient) else { return }
        if live && (isLoadingConversation || isLoadingOlderMessages ||
                    (!(apiClient is BeaconBackend) && (loadedMessageHash != hash || lastUpdatedAt == nil))) { return }
        if loadedMessageHash != hash {
            messages = []
            hasOlderMessages = false
            loadedMessageHash = hash
            lastUpdatedAt = nil
        }
        isLoading = messages.isEmpty
        isLoadingConversation = true
        defer {
            if apiClient.sourceSession.isCurrent {
                isLoading = false
                isLoadingConversation = false
            }
        }
        do {
            let key = ChannelMessagesCache.Key(
                source: apiClient.cacheIdentifier,
                sessionID: apiClient.sourceSession.id,
                hash: apiClient is BeaconBackend ? hash : requestIdentifier,
                requestIdentifier: requestIdentifier
            )
            let response: ChannelMessagesResponse
            if live, !(apiClient is BeaconBackend), loadedMessageHash == hash, lastUpdatedAt != nil {
                response = try await apiClient.recentChannelMessages(id: requestIdentifier, limit: 50)
            } else {
                response = try await ChannelMessagesCache.shared.load(for: key, using: apiClient, forceRefresh: forceRefresh)
            }
            guard apiClient.sourceSession.isCurrent, !Task.isCancelled,
                  configuredSourceIdentifier == apiClient.cacheIdentifier,
                  loadedMessageHash == hash else { return }
            let existingIDs = Set(messages.map(\.id))
            let incomingIDs = Set(response.messages.map(\.id))
            // A disconnected interval may contain more than one page. Restart
            // pagination at this page's boundary so that interval can be loaded.
            if existingIDs.isDisjoint(with: incomingIDs) {
                nextMessageOffset = response.messages.count
            } else {
                nextMessageOffset += incomingIDs.subtracting(existingIDs).count
            }
            mergeMessages(response.messages)
            hasOlderMessages = nextMessageOffset < response.total
            lastUpdatedAt = .now
            errorMessage = nil
        } catch {
            guard apiClient.sourceSession.isCurrent, !Task.isCancelled, !(error is CancellationError) else { return }
            if allowsRecovery,
               apiClient is BeaconBackend,
               channel.allowsBeaconResetRecovery,
               case BeaconAPIError.server(status: 404, code: _) = error {
                do {
                    let candidates = try await ChannelListCache.shared.load(
                        for: .init(
                            source: apiClient.cacheIdentifier,
                            sessionID: apiClient.sourceSession.id,
                            region: nil
                        ),
                        using: apiClient,
                        forceRefresh: true
                    )
                    try apiClient.sourceSession.check()
                    if let replacement = channel.beaconReplacement(in: candidates), replacement.id != channel.id {
                        recoveredChannel = replacement
                        await loadMessages(channel: replacement, forceRefresh: true, live: false, allowsRecovery: false)
                        return
                    }
                } catch {
                    guard apiClient.sourceSession.isCurrent, !Task.isCancelled,
                          !(error is CancellationError) else { return }
                }
                errorMessage = String(localized: "This saved channel is no longer available on this Beacon server.")
                return
            }
            errorMessage = error.localizedDescription
        }
    }

    func loadOlderMessages(channel: MeshChannel) async {
        let hash = channel.id
        guard let apiClient, hasOlderMessages, !isLoadingOlderMessages, !isLoadingConversation else { return }
        guard supports(.serverChannels, using: apiClient) else { return }
        isLoadingOlderMessages = true
        defer { if apiClient.sourceSession.isCurrent { isLoadingOlderMessages = false } }
        do {
            let response = try await ChannelMessagesCache.shared.load(
                for: .init(
                    source: apiClient.cacheIdentifier,
                    sessionID: apiClient.sourceSession.id,
                    hash: hash,
                    offset: nextMessageOffset,
                    requestIdentifier: channel.requestIdentifier
                ),
                using: apiClient,
                forceRefresh: true
            )
            guard apiClient.sourceSession.isCurrent, !Task.isCancelled,
                  configuredSourceIdentifier == apiClient.cacheIdentifier,
                  loadedMessageHash == hash else { return }
            nextMessageOffset += response.messages.count
            mergeMessages(response.messages)
            hasOlderMessages = !response.messages.isEmpty && nextMessageOffset < response.total
            errorMessage = nil
        } catch {
            guard apiClient.sourceSession.isCurrent, !Task.isCancelled, !(error is CancellationError) else { return }
            errorMessage = error.localizedDescription
        }
    }

    private func mergeMessages(_ incoming: [ChannelMessage]) {
        var byID = Dictionary(messages.map { ($0.id, $0) }, uniquingKeysWith: { _, latest in latest })
        for message in incoming {
            byID[message.id] = message
        }
        messages = byID.values.sorted {
            $0.timestamp == $1.timestamp ? $0.id < $1.id : $0.timestamp < $1.timestamp
        }
    }

    func loadMonitoredMessages(channel: MonitoredChannel, region: String?, forceRefresh: Bool = false) async {
        guard let apiClient,
              let channelHash = ChannelCrypto.channelHash(for: channel.keyHex) else { return }
        guard supports(.channelDecryptOnPhone, using: apiClient) else { return }
        isLoading = messages.isEmpty
        defer { if apiClient.sourceSession.isCurrent { isLoading = false } }

        do {
            let key = PacketFeedCache.Key(source: apiClient.cacheIdentifier, region: region)
            let packets = try await PacketFeedCache.shared.load(
                for: key,
                using: apiClient,
                forceRefresh: forceRefresh
            )
            try apiClient.sourceSession.check()
            messages = packets.compactMap { packet in
                guard let payload = Self.parsePayload(for: packet) else { return nil }
                return Self.message(from: packet, payload: payload, channel: channel, channelHash: channelHash)
            }
            lastUpdatedAt = .now
            errorMessage = nil
        } catch {
            guard apiClient.sourceSession.isCurrent, !Task.isCancelled, !(error is CancellationError) else { return }
            errorMessage = error.localizedDescription
        }
    }

    func refreshMonitoredSummaries(
        channels: [MonitoredChannel],
        region: String?,
        monitorStore: ChannelMonitorStore,
        forceRefresh: Bool = false
    ) async {
        guard isChannelListVisible, let apiClient, !channels.isEmpty else { return }
        guard apiClient.capabilities.contains(.channelDecryptOnPhone) else { return }

        do {
            let key = PacketFeedCache.Key(source: apiClient.cacheIdentifier, region: region)
            let packets = try await PacketFeedCache.shared.load(for: key, using: apiClient, forceRefresh: forceRefresh)
            try apiClient.sourceSession.check()

            // Each packet's payload is independent of which channel is being
            // summarized, so it's parsed once here rather than once per
            // channel — with several monitored channels that previously meant
            // re-decoding the same JSON for every one of them.
            let parsedPackets = packets.compactMap { packet in
                Self.parsePayload(for: packet).map { (packet: packet, payload: $0) }
            }

            for channel in channels {
                guard let channelHash = ChannelCrypto.channelHash(for: channel.keyHex) else { continue }
                let messages = parsedPackets.compactMap {
                    Self.message(from: $0.packet, payload: $0.payload, channel: channel, channelHash: channelHash)
                }
                monitorStore.updateSummary(for: channel.channelName, messages: messages)
            }
        } catch {
            // The monitored channel remains usable; the detail screen will
            // surface a network failure if the person opens it explicitly.
        }
    }

    private func supports(_ capability: BackendCapability, using backend: any AnalyzerBackend) -> Bool {
        guard backend.sourceSession.isCurrent, !Task.isCancelled else { return false }
        guard backend.capabilities.contains(capability) else {
            channels = []
            messages = []
            hasOlderMessages = false
            isLoading = false
            isLoadingOlderMessages = false
            lastUpdatedAt = nil
            errorMessage = backend is BeaconBackend ? capability.beaconExplanation
                : String(localized: "This channel feature is not available on this server.")
            return false
        }
        return true
    }

    private static let payloadDecoder = JSONDecoder()

    private static func parsePayload(for packet: Packet) -> GroupPayload? {
        guard let decodedJSON = packet.decodedJson,
              let data = decodedJSON.data(using: .utf8) else {
            return nil
        }
        return try? payloadDecoder.decode(GroupPayload.self, from: data)
    }

    private static func message(
        from packet: Packet,
        payload: GroupPayload,
        channel: MonitoredChannel,
        channelHash: Int
    ) -> ChannelMessage? {
        if payload.type == "CHAN", payload.channel == channel.channelName {
            return ChannelMessage(
                sender: payload.sender ?? String(localized: "Unknown"),
                text: payload.text ?? "",
                timestamp: packet.firstSeen,
                senderTimestamp: payload.senderTimestamp,
                packetId: packet.serverID,
                packetHash: packet.hash,
                repeats: packet.observationCount,
                observers: packet.observerName.map { [$0] } ?? [],
                hops: payload.pathLength ?? 0,
                snr: packet.snr
            )
        }

        guard payload.type == "GRP_TXT",
              payload.channelHash == channelHash,
              let mac = payload.mac,
              let encryptedData = payload.encryptedData,
              let decrypted = ChannelCrypto.decrypt(
                keyHex: channel.keyHex,
                macHex: mac,
                encryptedHex: encryptedData
              ) else {
            return nil
        }

        return ChannelMessage(
            sender: decrypted.sender,
            text: decrypted.text,
            timestamp: packet.firstSeen,
            senderTimestamp: decrypted.senderTimestamp,
            packetId: packet.serverID,
            packetHash: packet.hash,
            repeats: packet.observationCount,
            observers: packet.observerName.map { [$0] } ?? [],
            hops: 0,
            snr: packet.snr
        )
    }
}

private struct GroupPayload: Decodable {
    let type: String
    let channel: String?
    let channelHash: Int?
    let mac: String?
    let encryptedData: String?
    let sender: String?
    let text: String?
    let senderTimestamp: Double?
    let pathLength: Int?

    enum CodingKeys: String, CodingKey {
        case type, channel, mac, sender, text
        case channelHash
        case encryptedData
        case senderTimestamp = "sender_timestamp"
        case pathLength = "path_len"
    }

    init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        type = try container.decode(String.self, forKey: .type)
        channel = try container.decodeIfPresent(String.self, forKey: .channel)
        mac = try container.decodeIfPresent(String.self, forKey: .mac)
        encryptedData = try container.decodeIfPresent(String.self, forKey: .encryptedData)
        sender = try container.decodeIfPresent(String.self, forKey: .sender)
        text = try container.decodeIfPresent(String.self, forKey: .text)
        senderTimestamp = try container.decodeIfPresent(Double.self, forKey: .senderTimestamp)
        pathLength = try container.decodeIfPresent(Int.self, forKey: .pathLength)

        if let value = try? container.decode(Int.self, forKey: .channelHash) {
            channelHash = value
        } else if let value = try? container.decode(String.self, forKey: .channelHash) {
            channelHash = Int(value) ?? Int(value, radix: 16)
        } else {
            channelHash = nil
        }
    }
}

/// Debounces channel traffic and keeps a trailing refresh pending while the list is hidden.
struct ChannelListLiveRefresh {
    private var latestTraffic: Date?
    private var lastReload: Date?
    private var blockedUntil: Date?
    private(set) var visible = false

    mutating func setVisible(_ visible: Bool) { self.visible = visible }
    mutating func receive(at now: Date) { latestTraffic = now }

    mutating func setPresentation(sidebarAppeared: Bool, regularWidth: Bool, detailAppeared: Bool, tabActive: Bool = true) {
        setVisible(tabActive && sidebarAppeared && (regularWidth || !detailAppeared))
    }

    mutating func deferUntil(_ deadline: Date) {
        blockedUntil = deadline
        lastReload = nil
        if latestTraffic == nil { latestTraffic = deadline.addingTimeInterval(-1) }
    }


    var deadline: Date? {
        guard visible, let latestTraffic else { return nil }
        let quiet = latestTraffic.addingTimeInterval(1)
        let localDeadline = lastReload.map { max(quiet, $0.addingTimeInterval(15)) } ?? quiet
        return max(localDeadline, blockedUntil ?? localDeadline)
    }

    mutating func begin(at now: Date) -> Bool {
        guard let deadline, now >= deadline else { return false }
        latestTraffic = nil
        blockedUntil = nil
        lastReload = now
        return true
    }
}

/// An observation can arrive seconds after the same packet was first heard.
struct ChannelPacketHistory {
    private var hashes: [String] = []
    private var seen: Set<String> = []

    mutating func insert(_ hash: String?) -> Bool {
        guard let hash, !hash.isEmpty else { return true }
        guard seen.insert(hash).inserted else { return false }
        hashes.append(hash)
        if hashes.count > 200 { seen.remove(hashes.removeFirst()) }
        return true
    }
}
