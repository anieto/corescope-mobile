import Foundation
import Testing
@testable import CoreScopeViewer

struct CoreScopeBackendTests {
    @Test func coreScopeConversationIgnoresUnrelatedFramesAndStopsWhenClosed() throws {
        func frame(_ fields: String) throws -> LiveEnvelope {
            try JSONDecoder().decode(LiveEnvelope.self, from: Data(("{\"type\":\"packet\",\"data\":{" + fields + "}}").utf8))
        }
        let unrelated = try frame(#""id":1,"hash":"advert","payload_type":4,"decoded":{"header":{"payloadTypeName":"ADVERT"}},"observer_id":"A""#)
        let transmission = try frame(##""id":2,"hash":"group","payload_type":5,"decoded":{"header":{"payloadTypeName":"GRP_TXT"},"payload":{"channel":"#test","channelHash":171}},"observer_id":"A""##)
        let observation = try frame(#""id":2,"hash":"group","observer_id":"B""#)
        let unidentified = try frame(#""id":3"#)
        var state = ChannelConversationLiveRefresh()
        state.setVisible(true)
        var events: [LiveEnvelope] = []
        func trigger(_ event: LiveEnvelope) -> Bool {
            events.insert(event, at: 0)
            guard let latest = LiveEnvelope.latestCoreScopeChannelEvent(in: events, name: "#test", channelHash: 171)
            else { return false }
            return state.receive(hash: latest.data?.hash)
        }
        #expect(!trigger(unrelated))
        for index in 4...8 {
            let observerOnly = try frame("\"id\":\(index),\"hash\":\"unrelated-\(index)\",\"observer_id\":\"C\"")
            #expect(!trigger(observerOnly))
        }
        #expect(!observation.matchesCoreScopeChannel(name: "#test", channelHash: 171))
        #expect(observation.matchesCoreScopeChannel(name: "#test", channelHash: 171, earlier: [transmission]))
        #expect(unidentified.matchesCoreScopeChannel(name: "#test", channelHash: 171))
        #expect(trigger(transmission))
        #expect(!trigger(observation))
        state.setVisible(false)
        let next = try frame(##""id":9,"hash":"next","payload_type":5,"decoded":{"payload":{"channel":"#test"}}"##)
        #expect(!trigger(next))
        state.setVisible(true)
        #expect(trigger(next))
    }

    @Test func channelSightingsOverFiveSecondsScheduleOnlyOneReloadPerHash() {
        var history = ChannelPacketHistory()
        let observations = [(0, "a"), (2_500, "a"), (5_000, "a"), (6_000, "b")]
        let reloads = observations.compactMap { time, hash in history.insert(hash) ? time + 1_000 : nil }
        #expect(reloads == [1_000, 7_000])
        let firstUnhashed = history.insert(nil)
        let secondUnhashed = history.insert(nil)
        #expect(firstUnhashed && secondUnhashed)
    }

    @Test @MainActor func openingChannelReusesTheRegionalFirstPage() async throws {
        let id = "open-once-\(UUID())"
        let target = "/api/channels/\(id)/messages?limit=500&offset=0"
        let session = Self.session(target: target, body: #"{"messages":[],"total":0}"#)
        defer { session.invalidateAndCancel() }
        let backend = try Self.backend(session: session)
        _ = try await ChannelsViewModel.fetchRegionalPreview(using: backend, id: id)
        let viewModel = ChannelsViewModel()
        viewModel.configure(backend: backend)
        let channel = MeshChannel(hash: id, name: "#test", lastMessage: nil, lastSender: nil,
                                  messageCount: 0, lastActivity: .now)
        await viewModel.loadMessages(channel: channel)
        #expect(viewModel.lastUpdatedAt != nil)
        #expect(BackendFixtureProtocol.openPageRequests(for: target) == 1)
    }

    @Test func sourceInvalidationCancelsRegisteredWork() async throws {
        let source = AnalyzerSourceSession()
        let task = Task {
            try await Task.sleep(for: .seconds(30))
        }
        let identifier = source.registerCancellation { task.cancel() }
        source.invalidate()
        await #expect(throws: CancellationError.self) { try await task.value }
        source.removeCancellation(identifier)
        #expect(!source.isCurrent)
    }

    @Test func cacheClearDoesNotResurrectAnOldRefresh() async throws {
        let cache = APIResponseCache()
        let started = AsyncStream<Void>.makeStream()
        let release = AsyncStream<Void>.makeStream()
        let task = Task {
            try await cache.refresh(for: "test-clear-\(UUID())") {
                started.continuation.yield(())
                for await _ in release.stream { break }
                return "stale"
            }
        }
        for await _ in started.stream { break }
        await cache.clear()
        release.continuation.yield(())
        release.continuation.finish()
        started.continuation.finish()
        await #expect(throws: CancellationError.self) { _ = try await task.value }
    }
    enum RequestCase: String, CaseIterable, Sendable {
        case nodes, regionalNodes, node, health, paths, reach, neighbors, analytics
        case observers, observerAnalytics, packets, regionalPackets, channelPackets
        case packet, channels, regionalChannels, messages, regions, coordinates, map

        var target: String {
            switch self {
            case .nodes: "/api/nodes?limit=5000"
            case .regionalNodes: "/api/nodes?limit=5000&region=SAT"
            case .node: "/api/nodes/key%2Ftest"
            case .health: "/api/nodes/key%2Ftest/health"
            case .paths: "/api/nodes/key%2Ftest/paths"
            case .reach, .neighbors: "/api/nodes/key%2Ftest/reach"
            case .analytics: "/api/nodes/key%2Ftest/analytics?days=7"
            case .observers: "/api/observers"
            case .observerAnalytics: "/api/observers/observer%2Ftest/analytics"
            case .packets: "/api/packets?limit=1000"
            case .regionalPackets: "/api/packets?limit=200&region=SAT"
            case .channelPackets: "/api/packets?limit=1000&type=5&region=SAT"
            case .packet: "/api/packets/hash%2Ftest"
            case .channels: "/api/channels"
            case .regionalChannels: "/api/channels?region=SAT"
            case .messages: "/api/channels/%23Public%3F%2F/messages?limit=500&offset=500"
            case .regions: "/api/config/regions"
            case .coordinates: "/api/iata-coords"
            case .map: "/api/config/map"
            }
        }

        func perform(using backend: any AnalyzerBackend) async throws {
            switch self {
            case .nodes: _ = try await backend.nodes(region: nil)
            case .regionalNodes: _ = try await backend.nodes(region: "SAT")
            case .node: _ = try await backend.nodeDetail(publicKey: "key/test")
            case .health: _ = try await backend.nodeHealth(publicKey: "key/test")
            case .paths: _ = try await backend.nodePaths(publicKey: "key/test")
            case .reach: _ = try await backend.nodeReach(publicKey: "key/test")
            case .neighbors: _ = try await backend.neighbors(publicKey: "key/test")
            case .analytics: _ = try await backend.nodeAnalytics(publicKey: "key/test", days: 7)
            case .observers: _ = try await backend.observers()
            case .observerAnalytics: _ = try await backend.observerAnalytics(id: "observer/test")
            case .packets: _ = try await backend.packets(region: nil, limit: 1000, payloadType: nil)
            case .regionalPackets: _ = try await backend.packets(region: "SAT", limit: 200, payloadType: nil)
            case .channelPackets: _ = try await backend.packets(region: "SAT", limit: 1000, payloadType: 5)
            case .packet: _ = try await backend.packetDetail(hash: "hash/test")
            case .channels: _ = try await backend.channels(region: nil)
            case .regionalChannels: _ = try await backend.channels(region: "SAT")
            case .messages: _ = try await backend.channelMessages(id: "#Public?/", offset: 500)
            case .regions: _ = try await backend.regions()
            case .coordinates: _ = try await backend.iataCoordinates()
            case .map: _ = try await backend.mapDefaults()
            }
        }
    }

    @Test(arguments: RequestCase.allCases)
    func preservesRequestContract(request: RequestCase) async throws {
        let session = Self.session(target: request.target, status: 418)
        defer { session.invalidateAndCancel() }
        let backend = try Self.backend(session: session)
        do {
            try await request.perform(using: backend)
            Issue.record("Expected the fixture HTTP error")
        } catch APIError.http(let status) {
            #expect(status == 418)
        }
    }

    @Test func preservesDecodedValuesAndCacheIdentity() async throws {
        let session = Self.session(
            target: "/api/config/map",
            body: #"{"center":[29.4,-98.5],"zoom":8}"#
        )
        defer { session.invalidateAndCancel() }
        let backend = try Self.backend(session: session)
        let result = try await backend.mapDefaults()
        #expect(result.center == [29.4, -98.5])
        #expect(result.zoom == 8)
        #expect(backend.cacheIdentifier == "corescope|https://backend.invalid")
        #expect(backend.capabilities == Set(BackendCapability.allCases))
    }

    @Test func neutralNeighborsReuseCoreScopeReachWithoutInventingSignal() async throws {
        let key = String(repeating: "ab", count: 32)
        let body = """
        {
          "node":{"pubkey":"node","name":"Node","role":"repeater","lat":null,"lon":null,"first_seen":"2026-10-01T00:00:00Z"},
          "window":{"days":7,"since":"2026-10-06T00:00:00Z"},
          "reliable_tokens":[],
          "importance":{"neighbor_degree":1,"degree_rank":1,"nodes_with_edges":1,"relay_observations":1,"bidirectional_links":1,"direct_observers":0},
          "direct_observers":[],
          "links":[{"pubkey":"\(key)","name":"Neighbor","role":"repeater","lat":30,"lon":-98,"we_hear":2,"they_hear":3,"bottleneck":2,"bidir":true,"distance_km":4.5}]
        }
        """
        let session = Self.session(
            target: "/api/nodes/key%2Fneutral/reach",
            body: body.replacingOccurrences(of: "\n", with: "")
        )
        defer { session.invalidateAndCancel() }

        let result = try await Self.backend(session: session).neighbors(publicKey: "key/neutral")
        let neighbor = try #require(result.neighbors.first)
        #expect(neighbor.identity.linkablePublicKey == key)
        #expect(neighbor.direction == .bidirectional)
        #expect(neighbor.signal.snr == nil && neighbor.signal.rssi == nil)
        #expect(neighbor.observationCount == nil && neighbor.lastHeard == nil)
    }

    @Test(arguments: ["2026-10-10T12:00:00Z", "2026-10-10T12:00:00.000Z"])
    func preservesObserverDateDecoding(timestamp: String) async throws {
        let session = Self.session(
            target: "/api/observers",
            body: "{\"observers\":[],\"server_time\":\"\(timestamp)\"}"
        )
        defer { session.invalidateAndCancel() }
        let result = try await Self.backend(session: session).observers()
        #expect(result.observers.isEmpty)
        #expect(result.serverTime == Date(timeIntervalSince1970: 1791633600))
    }

    @Test func preservesDecodingFailures() async throws {
        let session = Self.session(target: "/api/config/map", body: "{}")
        defer { session.invalidateAndCancel() }
        do {
            _ = try await Self.backend(session: session).mapDefaults()
            Issue.record("Expected a decoding error")
        } catch APIError.decoding {
        }
    }

    @Test func ignoresHeartbeatAndPreservesLivePacketFields() throws {
        #expect(try CoreScopeLiveFeed.decode(.string(#"{"type":"heartbeat"}"#)) == nil)
        let json = #"{"type":"packet","data":{"id":42,"hash":"abc","observer_id":"observer","observation_count":3,"resolved_path":["key",null]}}"#
        let textEvent = try #require(try CoreScopeLiveFeed.decode(.string(json)))
        let binaryEvent = try #require(try CoreScopeLiveFeed.decode(.data(Data(json.utf8))))
        #expect(textEvent.type == "packet")
        #expect(textEvent.id == 42)
        #expect(textEvent.data?.hash == "abc")
        #expect(textEvent.data?.observerId == "observer")
        #expect(textEvent.data?.observationCount == 3)
        #expect(textEvent.data?.resolvedPath == ["key", nil])
        #expect(binaryEvent.data?.hash == textEvent.data?.hash)
    }

    private static func backend(session: URLSession) throws -> CoreScopeBackend {
        let url = try #require(URL(string: "https://backend.invalid"))
        return CoreScopeBackend(client: APIClient(baseURL: url, session: session))
    }

    @Test func invalidatedSessionRejectsRequests() async throws {
        let session = Self.session(target: "/api/config/map")
        defer { session.invalidateAndCancel() }
        let backend = try Self.backend(session: session)
        backend.sourceSession.invalidate()
        await #expect(throws: CancellationError.self) {
            _ = try await backend.mapDefaults()
        }
    }

    @Test func rejectsInvalidPacketCursor() async throws {
        let session = Self.session(target: "/api/packets?limit=200")
        defer { session.invalidateAndCancel() }
        let backend = try Self.backend(session: session)
        await #expect(throws: AnalyzerPagingError.self) {
            _ = try await backend.packetPage(
                region: nil, pageSize: 200, payloadType: nil,
                cursor: AnalyzerCursor(value: "not-a-cursor")
            )
        }
    }

    @Test func pagingPreservesOrderAndDeduplicatesOverlaps() async throws {
        var requestedCursors: [AnalyzerCursor?] = []
        var requestedSizes: [Int] = []
        let next = AnalyzerCursor(value: "server-generated")
        let result = try await AnalyzerPaging.collect(limit: 4, identity: { $0 }) { cursor, size in
            requestedCursors.append(cursor)
            requestedSizes.append(size)
            return cursor == nil
                ? AnalyzerPage(items: [3, 1], nextCursor: next, total: nil)
                : AnalyzerPage(items: [1, 4, 2], nextCursor: nil, total: nil)
        }
        #expect(result == [3, 1, 4, 2])
        #expect(requestedCursors == [nil, next])
        #expect(requestedSizes == [4, 2])
    }

    @Test func pagingRejectsRepeatedCursor() async throws {
        await #expect(throws: AnalyzerPagingError.self) {
            _ = try await AnalyzerPaging.collect(limit: 3, identity: { $0 }) { _, _ in
                AnalyzerPage(items: [1], nextCursor: AnalyzerCursor(value: "same"), total: nil)
            }
        }
    }

    @Test func pagingEnforcesRequestBudget() async throws {
        var requests = 0
        await #expect(throws: AnalyzerPagingError.self) {
            _ = try await AnalyzerPaging.collect(limit: 10, maximumPages: 2, identity: { $0 }) { _, _ in
                requests += 1
                return AnalyzerPage(items: [requests], nextCursor: AnalyzerCursor(value: String(requests)), total: nil)
            }
        }
        #expect(requests == 2)
    }

    @Test func emptyPagingDoesNotFetch() async throws {
        let result: [Int] = try await AnalyzerPaging.collect(limit: 0, identity: { $0 }) { _, _ in
            Issue.record("Empty requests must not fetch")
            return AnalyzerPage(items: [], nextCursor: nil, total: nil)
        }
        #expect(result.isEmpty)
    }

    @Test func packetCursorRejectsDifferentFiltersAndSessions() async throws {
        let body = #"{"packets":[{"id":1,"hash":"first","first_seen":"2026-10-10T12:00:00Z","timestamp":"2026-10-10T12:00:00Z","route_type":1,"payload_type":5,"observation_count":1}],"total":2}"#
        let session = Self.session(target: "/api/packets?limit=1&region=SAT", body: body)
        defer { session.invalidateAndCancel() }
        let backend = try Self.backend(session: session)
        let page = try await backend.packetPage(region: "SAT", pageSize: 1, payloadType: nil, cursor: nil)
        let cursor = try #require(page.nextCursor)
        #expect(page.items.map(\.hash) == ["first"])
        #expect(page.total == 2)
        await #expect(throws: AnalyzerPagingError.self) {
            _ = try await backend.packetPage(region: "DFW", pageSize: 1, payloadType: nil, cursor: cursor)
        }
        let newSessionBackend = try Self.backend(session: session)
        await #expect(throws: AnalyzerPagingError.self) {
            _ = try await newSessionBackend.packetPage(region: "SAT", pageSize: 1, payloadType: nil, cursor: cursor)
        }
    }

    @Test func emptyPageTerminatesEvenWithNonzeroTotal() async throws {
        let session = Self.session(target: "/api/packets?limit=200", body: #"{"packets":[],"total":42}"#)
        defer { session.invalidateAndCancel() }
        let page = try await Self.backend(session: session).packetPage(
            region: nil, pageSize: 200, payloadType: nil, cursor: nil
        )
        #expect(page.items.isEmpty)
        #expect(page.nextCursor == nil)
    }

    @Test @MainActor
    func liveChannelRefreshUsesFiftyAndPreservesPreviousMessages() async throws {
        let url = try #require(URL(string: "https://backend.invalid"))
        let source = AnalyzerSourceSession()
        let initial = Self.session(target: "/api/channels/ab/messages?limit=500&offset=0", body: """
            {"messages":[{"sender":"A","text":"older","timestamp":"2026-11-01T00:00:01Z",
            "packetHash":"old","repeats":1,"observers":[],"hops":0}],"total":100}
            """)
        let live = Self.session(target: "/api/channels/ab/messages?limit=50&offset=0", body: """
            {"messages":[{"sender":"B","text":"newer","timestamp":"2026-11-01T00:00:02Z",
            "packetHash":"new","repeats":1,"observers":[],"hops":0}],"total":101}
            """)
        defer { initial.invalidateAndCancel(); live.invalidateAndCancel() }
        let channel = MeshChannel(hash: "ab", name: "#team", lastMessage: nil, lastSender: nil,
                                  messageCount: nil, lastActivity: .now)
        let model = ChannelsViewModel()
        model.configure(backend: CoreScopeBackend(client: APIClient(baseURL: url, session: initial), sourceSession: source))
        await model.loadMessages(channel: channel)
        #expect(model.messages.map(\.id) == ["old"])
        model.configure(backend: CoreScopeBackend(client: APIClient(baseURL: url, session: live), sourceSession: source))
        await model.loadMessages(channel: channel, forceRefresh: true, live: true)
        #expect(model.messages.map(\.id) == ["old", "new"])
        #expect(model.hasOlderMessages)
        let cached = try await ChannelMessagesCache.shared.load(
            for: .init(source: CoreScopeBackend(client: APIClient(baseURL: url), sourceSession: source).cacheIdentifier, sessionID: source.id, hash: "ab", requestIdentifier: "ab"),
            using: CoreScopeBackend(client: APIClient(baseURL: url, session: initial), sourceSession: source)
        )
        #expect(cached.messages.map(\.id) == ["old"])
    }

    @Test @MainActor
    func liveChannelMatchesNameFirstAndHashOnlyWithoutName() throws {
        let channel = MeshChannel(hash: "ab", name: "Team", lastMessage: nil, lastSender: nil,
                                  messageCount: nil, lastActivity: .now)
        func matches(_ payload: String) throws -> Bool {
            let json = #"{"type":"packet","data":{"id":1,"decoded":{"header":{"payloadType":5},"payload":"# + payload + "}}}"
            let event = try JSONDecoder().decode(LiveEnvelope.self, from: Data(json.utf8))
            return ChannelDetailScreen.isPossiblyChannelRelevant(event, channel: channel)
        }
        #expect(try matches(##"{"channel":"Team","channelHash":172}"##))
        #expect(try !matches(##"{"channel":"Other","channelHash":171}"##))
        #expect(try matches(#"{"channelHash":171}"#))
        #expect(try !matches(#"{"channelHash":172}"#))
    }

    @Test @MainActor
    func hashtagAndPublicLiveHashesUseExistingKeys() throws {
        let expected = try #require(ChannelCrypto.channelHash(for: ChannelCrypto.derivedKeyHex(for: "#test")))
        #expect(ChannelCrypto.liveChannelHash(name: "#test", id: "ab") == expected)
        #expect(ChannelCrypto.liveChannelHash(name: "Public", id: "ab")
                == ChannelCrypto.channelHash(for: ChannelCrypto.publicKeyHex))
        #expect(ChannelCrypto.liveChannelHash(name: "#test", id: "ab", monitoredKeyHex: ChannelCrypto.publicKeyHex)
                == ChannelCrypto.channelHash(for: ChannelCrypto.publicKeyHex))
        let channel = MeshChannel(hash: "#test", name: "#test", lastMessage: nil, lastSender: nil,
                                  messageCount: nil, lastActivity: .now)
        func matches(_ hash: Int) throws -> Bool {
            let body = """
                {"type":"packet","data":{"id":1,"decoded":{"header":{"payloadType":5},"payload":{"channelHash":\(hash)}}}}
                """
            let event = try JSONDecoder().decode(LiveEnvelope.self, from: Data(body.utf8))
            return ChannelDetailScreen.isPossiblyChannelRelevant(event, channel: channel)
        }
        #expect(try matches(expected))
        #expect(try !matches((expected + 1) % 256))
    }

    @Test func compactConversationBlocksListUntilSidebarReturns() {
        let now = Date(timeIntervalSince1970: 100)
        var refresh = ChannelListLiveRefresh()
        // SwiftUI can leave the sidebar mounted under the detail.
        refresh.setPresentation(sidebarAppeared: true, regularWidth: false, detailAppeared: true)
        refresh.receive(at: now)
        let hiddenReload = refresh.begin(at: now.addingTimeInterval(3))
        #expect(!hiddenReload)
        #expect(refresh.deadline == nil)
        refresh.setPresentation(sidebarAppeared: true, regularWidth: false, detailAppeared: false)
        let catchUp = refresh.begin(at: now.addingTimeInterval(3))
        let duplicate = refresh.begin(at: now.addingTimeInterval(4))
        #expect(catchUp)
        #expect(!duplicate)
        refresh.setPresentation(sidebarAppeared: true, regularWidth: true, detailAppeared: true)
        #expect(refresh.visible)
    }

    @Test func visibleTrafficBurstProducesAtMostThreeReloadsInFortySeconds() {
        var refresh = ChannelListLiveRefresh()
        refresh.setPresentation(sidebarAppeared: true, regularWidth: true, detailAppeared: true)
        let start = Date(timeIntervalSince1970: 100)
        var reloads = 0
        for second in 0...40 {
            let now = start.addingTimeInterval(Double(second))
            if second.isMultiple(of: 3) { refresh.receive(at: now) }
            if refresh.begin(at: now) { reloads += 1 }
        }
        #expect(reloads == 3)
        let trailing = refresh.begin(at: start.addingTimeInterval(46))
        #expect(trailing)
    }

    @Test func liveListHonorsCooldownAfterAnExplicitRequest() async throws {
        let origin = try #require(URL(string: "https://backend.invalid"))
        let session = Self.session(target: "/api/channels?region=SAT", body: #"{"channels":[]}"#)
        defer { session.invalidateAndCancel() }
        let backend = CoreScopeBackend(client: APIClient(baseURL: origin, session: session), sourceSession: AnalyzerSourceSession())
        let key = ChannelListCache.Key(source: backend.cacheIdentifier, sessionID: backend.sourceSession.id, region: "SAT")
        let cache = ChannelListCache()
        await #expect(throws: CancellationError.self) {
            _ = try await cache.load(for: key, using: backend, forceRefresh: true, canStart: { false })
        }
        _ = try await cache.load(for: key, using: backend, forceRefresh: true)
        await #expect(throws: ChannelListCache.LiveCooldown.self) {
            _ = try await cache.load(for: key, using: backend, forceRefresh: true, isLiveRefresh: true)
        }
    }

    @Test func listLiveRefreshKeepsOneTrailingAndOneHiddenCatchUp() {
        let start = Date(timeIntervalSince1970: 0)
        func at(_ seconds: Double) -> Date { start.addingTimeInterval(seconds) }
        var refresh = ChannelListLiveRefresh()
        refresh.setVisible(true)
        refresh.receive(at: at(0))
        let firstReload = refresh.begin(at: at(1))
        #expect(firstReload)
        refresh.receive(at: at(3))
        refresh.receive(at: at(4))
        #expect(refresh.deadline == at(16))
        let duringCooldown = refresh.begin(at: at(15.9))
        #expect(!duringCooldown)
        let trailingReload = refresh.begin(at: at(16))
        #expect(trailingReload)
        refresh.setVisible(false)
        refresh.receive(at: at(19))
        refresh.receive(at: at(20))
        #expect(refresh.deadline == nil)
        #expect(!refresh.visible)
        let whileHidden = refresh.begin(at: at(32))
        #expect(!whileHidden)
        refresh.setVisible(true)
        let catchUp = refresh.begin(at: at(32))
        #expect(catchUp)
        let duplicateCatchUp = refresh.begin(at: at(33))
        #expect(!duplicateCatchUp)
    }

    @MainActor
    @Test func roamingConnectionFailureLeavesActiveSourceUntouched() async throws {
        let suite = "MeshRoamingConnectionTests.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let settings = AnalyzerSettings(defaults: defaults)
        let activeSession = settings.sourceSession
        let destination = AnalyzerSource(
            id: "test", name: "Fixture", host: "backend.invalid", subtitle: "",
            isDefault: false, mapCenter: nil, mapRadiusKm: nil, icon: nil, type: .coreScope
        )
        let session = Self.session(target: "/api/packets?limit=1", status: 401)
        defer { session.invalidateAndCancel() }

        await #expect(throws: APIError.self) {
            try await settings.checkVisitingSource(destination, session: session)
        }
        #expect(settings.host == AnalyzerSettings.defaultHost)
        #expect(settings.visitingHost == nil)
        #expect(settings.sourceSession.id == activeSession.id)
        #expect(activeSession.isCurrent)
    }

    private static func session(target: String, status: Int = 200, body: String = "{}") -> URLSession {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [BackendFixtureProtocol.self]
        configuration.httpAdditionalHeaders = [
            "X-Fixture-Target": "https://backend.invalid" + target,
            "X-Fixture-Status": String(status),
            // Header values must be single-line, even when the fixture JSON spans lines.
            "X-Fixture-Body": Data(body.utf8).base64EncodedString()
        ]
        return URLSession(configuration: configuration)
    }
}

@MainActor
struct MeshRoamingStateTests {
    @Test func visitingMapUsesTheMatchedDestinationAndClearsItOnReturn() throws {
        let suite = "RoamingMapViewport.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let registryJSON = #"""
        {"version":2,"sources":[
          {"id":"visiting","host":"visiting.example","name":"Visiting","subtitle":"","isDefault":false,
           "location":[41.88,-87.63],"mapCenter":[40,-90],"mapRadiusKm":250}
        ]}
        """#
        defaults.set(Data(registryJSON.utf8), forKey: "cachedAnalyzerSourceRegistryTypedV2")
        let registry = AnalyzerSourceRegistry(defaults: defaults)
        let settings = AnalyzerSettings(defaults: defaults)
        let matchedArea = try #require(RoamingArea(
            id: "US:chicago", name: "Chicagoland", center: [41.88, -87.63], radiusMeters: 30_000
        ))

        settings.beginVisit(to: "visiting.example", mapArea: matchedArea)
        let restarted = AnalyzerSettings(defaults: defaults)
        let suggestedViewport = try #require(RegionCameraFraming.roamingViewport(settings: restarted, registry: registry))
        #expect(suggestedViewport.center.latitude == 41.88)
        #expect(suggestedViewport.center.longitude == -87.63)
        #expect(suggestedViewport.radiusKm == 30)

        restarted.returnToHomeSource()
        #expect(restarted.visitingMapArea == nil)
        #expect(RegionCameraFraming.roamingViewport(settings: restarted, registry: registry) == nil)
        restarted.beginVisit(to: "visiting.example")
        let manualViewport = try #require(RegionCameraFraming.roamingViewport(settings: restarted, registry: registry))
        #expect(manualViewport.center.latitude == 40)
        #expect(manualViewport.radiusKm == 250)
    }

    @Test func restoresHomeHostAndRegionAfterMultipleVisitsAndRelaunch() throws {
        let suite = "MeshRoamingStateTests.\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set("home.example", forKey: "analyzerHost")
        defaults.set("AUS", forKey: "selectedRegion")

        let settings = AnalyzerSettings(defaults: defaults)
        let regions = RegionFilterStore(defaults: defaults)
        regions.configure(settings: settings)
        let homeSession = settings.sourceSession

        settings.beginVisit(to: "first.example")
        regions.configure(settings: settings)
        #expect(!homeSession.isCurrent)
        #expect(regions.selectedRegion == nil)
        regions.selectedRegion = "ELP"

        settings.beginVisit(to: "second.example")
        regions.configure(settings: settings)
        regions.selectedRegion = "HOU"

        let restarted = AnalyzerSettings(defaults: defaults)
        let restartedRegions = RegionFilterStore(defaults: defaults)
        restartedRegions.configure(settings: restarted)
        #expect(restarted.host == "second.example")
        #expect(restarted.savedHost == "home.example")
        #expect(restartedRegions.selectedRegion == "HOU")

        restarted.returnToHomeSource()
        restartedRegions.configure(settings: restarted)
        #expect(restarted.host == "home.example")
        #expect(restarted.visitingHost == nil)
        #expect(restartedRegions.selectedRegion == "AUS")
    }
}

@MainActor
struct LiveFeedServiceTests {
    @Test func beaconMetadataReplacesStatusAndResetsWithSourceSession() async throws {
        let settings = AnalyzerSettings()
        let first = FixtureLiveFeed()
        let second = FixtureLiveFeed()
        var connections = 0
        let service = LiveFeedService(settings: settings) { _ in
            connections += 1
            return connections == 1 ? first : second
        }
        defer {
            service.disconnect()
            first.continuation.finish()
            second.continuation.finish()
        }
        let identifier = "00000000-0000-0000-0000-000000000001"
        let key = String(repeating: "ab", count: 32)
        let json = "{\"v\":1,\"type\":\"event\",\"event\":\"nodeUpdate\",\"data\":{\"nodeId\":\"\(identifier)\",\"publicKey\":\"\(key)\",\"nodeType\":2}}"
        guard case .node(let update) = try BeaconLiveProtocol.decode(Data(json.utf8)) else {
            Issue.record("Expected node update")
            return
        }
        let initial = BeaconLiveProtocol.ObserverStatus(observerId: identifier, displayName: "Station", iata: "SAT", online: true,
                                                       batteryMv: 4100, uptimeSeconds: 100, lastStatusAt: Date())
        let replacement = BeaconLiveProtocol.ObserverStatus(observerId: identifier, displayName: nil, iata: nil, online: false,
                                                           batteryMv: nil, uptimeSeconds: nil, lastStatusAt: nil)
        service.connect()
        first.continuation.yield(.nodeUpdated(update))
        first.continuation.yield(.observerStatus(initial))
        try await waitUntil { service.beaconNodes[key] != nil && service.beaconObservers[identifier]?.batteryMv == 4100 }
        first.continuation.yield(.observerStatus(replacement))
        try await waitUntil { service.beaconObservers[identifier]?.online == false }
        #expect(service.beaconObservers[identifier]?.batteryMv == nil)
        #expect(service.beaconObservers[identifier]?.iata == nil)
        #expect(service.beaconObservers[identifier]?.lastStatusAt == nil)
        settings.renewSourceSession()
        service.connect()
        #expect(service.beaconNodes.isEmpty && service.beaconObservers.isEmpty)
        first.continuation.yield(.nodeUpdated(update))
        first.continuation.yield(.observerStatus(initial))
        second.continuation.yield(.connected)
        try await waitUntil { service.isConnected }
        #expect(service.beaconNodes.isEmpty && service.beaconObservers.isEmpty)
    }

    @Test func browsePresentationModeFollowsFeedRatherThanSnapshotArrival() {
        let beacon = FixtureLiveFeed()
        beacon.usesBrowseSnapshots = true
        let coreScope = FixtureLiveFeed()
        var connections = 0
        let service = LiveFeedService(settings: AnalyzerSettings()) { _ in
            connections += 1
            return connections == 1 ? beacon : coreScope
        }
        defer {
            service.disconnect()
            beacon.continuation.finish()
            coreScope.continuation.finish()
        }
        service.connect()
        #expect(service.usesBrowseSnapshots)
        #expect(service.browseSnapshots.isEmpty)
        service.connect()
        #expect(!service.usesBrowseSnapshots)
        #expect(service.browseSnapshots.isEmpty)
    }

    @Test func browseSnapshotsResetOnSameHostSessionChangeAndRejectOldEvents() async throws {
        let settings = AnalyzerSettings()
        let first = FixtureLiveFeed()
        let second = FixtureLiveFeed()
        var connections = 0
        let service = LiveFeedService(settings: settings) { _ in
            connections += 1
            return connections == 1 ? first : second
        }
        defer {
            service.disconnect()
            first.continuation.finish()
            second.continuation.finish()
        }
        let filter = LiveBrowseFilter(region: "SAT", payloadType: nil)
        let snapshot = LiveBrowseSnapshot(filter: filter, rows: [], possiblyIncomplete: true)
        service.connect()
        first.continuation.yield(.browseSnapshot(snapshot))
        first.continuation.yield(.recoveryFailed(filter, "Offline"))
        try await waitUntil { service.browseSnapshots.count == 1 && service.recoveryErrors[filter] != nil }
        first.continuation.yield(.recoveryCompleted(filter))
        try await waitUntil { service.recoveryErrors[filter] == nil }
        settings.renewSourceSession()
        service.connect()
        #expect(service.browseSnapshots.isEmpty)
        first.continuation.yield(.browseSnapshot(snapshot))
        first.continuation.yield(.recoveryFailed(filter, "Stale"))
        second.continuation.yield(.connected)
        try await waitUntil { service.isConnected }
        #expect(service.browseSnapshots.isEmpty && service.recoveryErrors.isEmpty)
    }

    @Test func demandsMergeAcrossWindowsAndSurviveReconnect() async throws {
        let feed = FixtureLiveFeed()
        let service = LiveFeedService(settings: AnalyzerSettings()) { _ in feed }
        defer { service.disconnect() }
        let first = UUID()
        let second = UUID()
        service.connect()
        service.setDemand(LiveFeedDemand(configuration: LiveFeedConfiguration(resolvePath: true)), for: first)
        service.setDemand(LiveFeedDemand(configuration: LiveFeedConfiguration(resolvePath: true, includeObserverKey: true)), for: second)
        #expect(feed.configuration.resolvePath)
        #expect(feed.configuration.includeObserverKey)
        service.setDemand(nil, for: first)
        #expect(feed.configuration.resolvePath)
        feed.configure(LiveFeedConfiguration())
        feed.continuation.yield(.connected)
        try await waitUntil { feed.configuration.resolvePath }
        service.setDemand(nil, for: second)
        #expect(feed.configuration == LiveFeedConfiguration())
        #expect(feed.subscriptions == [LiveFeedSubscription()])
    }
    @Test func boundsEventsAndDiscardsDisconnectedFeedUpdates() async throws {
        let first = FixtureLiveFeed()
        let second = FixtureLiveFeed()
        var connections = 0
        let service = LiveFeedService(settings: AnalyzerSettings()) { _ in
            connections += 1
            return connections == 1 ? first : second
        }
        defer {
            service.disconnect()
            first.continuation.finish()
            second.continuation.finish()
        }
        service.connect()
        first.continuation.yield(.connected)
        for identifier in 1...205 {
            let json = "{\"type\":\"packet\",\"data\":{\"id\":\(identifier)}}"
            let event = try #require(try CoreScopeLiveFeed.decode(.string(json)))
            first.continuation.yield(.packet(event))
        }
        try await waitUntil { service.eventSequence == 205 }
        #expect(service.isConnected)
        #expect(service.recentEvents.count == 200)
        #expect(service.recentEvents.first?.id == 205)
        #expect(service.recentEvents.last?.id == 6)
        service.disconnect()
        #expect(first.disconnected)
        #expect(!service.isConnected)
        service.connect()
        first.continuation.yield(.disconnected("stale connection"))
        second.continuation.yield(.connected)
        try await waitUntil { service.isConnected }
        #expect(service.lastError == nil)
        #expect(service.eventSequence == 205)
        #expect(service.recentEvents.count == 200)
    }

    private func waitUntil(_ predicate: () -> Bool) async throws {
        for _ in 0..<120 {
            if predicate() { return }
            try await Task.sleep(for: .milliseconds(25))
        }
        #expect(predicate())
    }
}

@MainActor
private final class FixtureLiveFeed: AnalyzerLiveFeed {
    var usesBrowseSnapshots = false
    let events: AsyncStream<AnalyzerLiveEvent>
    let continuation: AsyncStream<AnalyzerLiveEvent>.Continuation
    private(set) var disconnected = false
    private(set) var subscriptions: Set<LiveFeedSubscription> = []
    private(set) var configuration = LiveFeedConfiguration()

    func subscribe(_ subscriptions: Set<LiveFeedSubscription>) { self.subscriptions = subscriptions }
    func configure(_ configuration: LiveFeedConfiguration) { self.configuration = configuration }

    init() {
        let stream = AsyncStream<AnalyzerLiveEvent>.makeStream()
        events = stream.stream
        continuation = stream.continuation
    }

    func connect() {}
    func disconnect() { disconnected = true }
}

private final class BackendFixtureProtocol: URLProtocol, @unchecked Sendable {
    private static let requestLock = NSLock()
    nonisolated(unsafe) private static var openPages: [String: Int] = [:]

    static func openPageRequests(for target: String) -> Int {
        requestLock.withLock { openPages.removeValue(forKey: target) ?? 0 }
    }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        guard let url = request.url,
              url.absoluteString == request.value(forHTTPHeaderField: "X-Fixture-Target"),
              let status = request.value(forHTTPHeaderField: "X-Fixture-Status").flatMap(Int.init),
              let encodedBody = request.value(forHTTPHeaderField: "X-Fixture-Body"),
              let body = Data(base64Encoded: encodedBody),
              let response = HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil)
        else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        if url.path.contains("/open-once-"), let query = url.query {
            Self.requestLock.withLock { Self.openPages[url.path + "?" + query, default: 0] += 1 }
        }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: body)
        client?.urlProtocolDidFinishLoading(self)
    }

    override func stopLoading() {}
}

@MainActor
struct RegionalChannelPreviewTests {
    private final class Clock {
        var now = Date()
    }

    private actor Fetches {
        private(set) var count = 0

        func load() -> [ChannelMessage] {
            count += 1
            return [
                ChannelMessage(sender: "SAT", text: "Regional", timestamp: Date(timeIntervalSince1970: 1),
                               senderTimestamp: nil, packetId: 1, packetHash: "sat", repeats: 1,
                               observers: ["SAT"], hops: 0, snr: nil),
                ChannelMessage(sender: "DFW", text: "Statewide", timestamp: Date(timeIntervalSince1970: 2),
                               senderTimestamp: nil, packetId: 2, packetHash: "dfw", repeats: 1,
                               observers: ["DFW"], hops: 0, snr: nil)
            ]
        }
    }

    private func channel(at date: Date) -> MeshChannel {
        MeshChannel(hash: "team", name: "Team", lastMessage: nil, lastSender: nil, messageCount: nil, lastActivity: date)
    }

    private func backend() -> CoreScopeBackend {
        let url = URL(string: "https://\(UUID().uuidString.lowercased()).invalid")!
        return CoreScopeBackend(client: APIClient(baseURL: url), sourceSession: AnalyzerSourceSession())
    }

    @Test func stalePreviewWaitsForCooldownAndRefreshesWithoutAnotherEvent() async throws {
        let clock = Clock()
        let requests = Fetches()
        var scheduledDelay: TimeInterval?
        let release = AsyncStream<Void>.makeStream()
        let model = ChannelsViewModel(previewCache: APIResponseCache(), previewNow: { clock.now },
                                      previewSleep: { delay in
            scheduledDelay = delay
            for await _ in release.stream { break }
        }, fetchPreviewMessages: { _, _ in await requests.load() })
        defer {
            model.stopRegionalPreviewRefresh()
            release.continuation.finish()
        }

        model.configure(backend: backend())
        model.channels = [channel(at: clock.now)]
        model.loadRegionalPreviews(region: "SAT", listVisible: false) { $0 == "SAT" }
        #expect(await requests.count == 0)
        model.loadRegionalPreviews(region: "SAT") { $0 == "SAT" }
        try await until { model.regionalPreviews["team"]?.text == "Regional" }
        clock.now.addTimeInterval(10)
        model.channels = [channel(at: clock.now)]
        model.loadRegionalPreviews(region: "SAT") { $0 == "SAT" }
        try await until { scheduledDelay != nil }
        #expect(scheduledDelay == 50)
        #expect(await requests.count == 1)
        clock.now.addTimeInterval(50)
        release.continuation.yield(())
        try await until { await requests.count == 2 }
    }

    @Test func reopeningUsesSavedPreviewForUnchangedActivity() async throws {
        let clock = Clock()
        let source = backend()
        let cacheKey = "regional-channel-previews-v2|\(source.cacheIdentifier)|SAT"
        let requests = Fetches()
        func makeModel() -> ChannelsViewModel {
            ChannelsViewModel(previewCache: APIResponseCache(), previewNow: { clock.now },
                              fetchPreviewMessages: { _, _ in await requests.load() })
        }
        let first = makeModel()
        first.configure(backend: source)
        first.channels = [channel(at: clock.now)]
        first.loadRegionalPreviews(region: "SAT") { $0 == "SAT" }
        let disk = APIResponseCache()
        try await until { await disk.savedAt(for: cacheKey) != nil }
        first.stopRegionalPreviewRefresh()

        let reopened = makeModel()
        defer { reopened.stopRegionalPreviewRefresh() }
        reopened.configure(backend: source)
        reopened.channels = first.channels
        reopened.loadRegionalPreviews(region: "SAT") { $0 == "SAT" }
        try await until { reopened.regionalPreviews["team"]?.text == "Regional" }
        #expect(await requests.count == 1)
    }

    private func until(_ condition: () async -> Bool) async throws {
        for _ in 0..<200 {
            if await condition() { return }
            try await Task.sleep(for: .milliseconds(5))
        }
        Issue.record("Timed out waiting for a regional preview event")
        throw CancellationError()
    }
}
