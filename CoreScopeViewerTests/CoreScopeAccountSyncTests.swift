import Foundation
import Testing
@testable import CoreScopeViewer

@Suite(.serialized)
struct CoreScopeAccountSyncTests {
    private let a = String(repeating: "a", count: 64)
    private let b = String(repeating: "b", count: 64)
    private let c = String(repeating: "c", count: 64)
    private let d = String(repeating: "d", count: 64)

    @Test func simultaneousAccountChecksShareOneRequest() async throws {
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        fixture.beforeResponse = { _ in try? await Task.sleep(for: .milliseconds(100)) }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let origin = try #require(URL(string: "https://account-share.fixture"))
        let first = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "shared")
        let second = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "shared")
        async let a = first.me()
        async let b = second.me()
        let users = try await [a, b]
        #expect(users.map(\.id) == [7, 7])
        #expect(fixture.requests.map { $0.url?.path } == ["/api/auth/me"])
    }

    @Test func notificationsDecodePushRelayWithLegacyFallback() throws {
        let current = #"{"relayOrigin":"https://push.nodescope.app","analyzerId":"current","contractVersion":1,"platforms":["ios"]}"#
        let legacy = #"{"relayOrigin":"https://push.nodescope.app","analyzerId":"legacy","contractVersion":1,"platforms":["ios"]}"#
        let cases: [(String, String?)] = [
            (#","pushRelay":"# + current, "current"),
            (#","nodeScopePush":"# + legacy, "legacy"),
            (#","pushRelay":"# + current + #","nodeScopePush":"# + legacy, "current"),
            ("", nil),
            (#","pushRelay":null,"nodeScopePush":"# + legacy, nil),
        ]
        for (fields, expected) in cases {
            let body = #"{"enabled":true,"watches":[{"pubkey":"abc","name":"Roof"}]"# + fields + "}"
            let notifications = try JSONDecoder().decode(CoreScopeAccountNotifications.self, from: Data(body.utf8))
            #expect(notifications.enabled)
            #expect(notifications.watches.map(\.name) == ["Roof"])
            #expect(notifications.pushRelay?.analyzerId == expected, "Fields: \(fields)")
        }
    }

    private func settings(_ keys: [String], claimed: [String] = []) throws -> CoreScopeAccountSettings {
        let own = claimed.map { ["pubkey": $0, "name": "Roof", "future": "preserve"] }
        return CoreScopeAccountSettings(revision: 1, generation: "g", doc: .init(v: 1, keys: [
            "meshcore-favorites": String(decoding: try JSONEncoder().encode(keys), as: UTF8.self),
            "meshcore-my-nodes": String(decoding: try JSONEncoder().encode(own), as: UTF8.self),
            "meshcore-theme": "dark"
        ]), allowlist: [.init(key: "meshcore-favorites", kind: "set", id: nil),
                        .init(key: "meshcore-my-nodes", kind: "set", id: "pubkey")])
    }

    @Test @MainActor func accountStorageSeparatesUsersAndSourcesAndPurgesOnlySignedOutAccount() throws {
        let suite = "account-isolation-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = CoreScopeAccountSelectionStore(defaults: defaults)
        let first = try CoreScopeAccountSelectionState(remote: settings([a]))
        let second = try CoreScopeAccountSelectionState(remote: settings([b]))
        try store.save(first, origin: "https://one/", userID: 1)
        try store.save(second, origin: "https://one/", userID: 2)
        #expect(try store.load(origin: "https://two/", userID: 1) == nil)
        #expect(try store.load(origin: "https://one/", userID: 1)?.favorites == [a])
        #expect(try store.load(origin: "https://one/", userID: 2)?.favorites == [b])
        store.remove(origin: "https://one/", userID: 1)
        #expect(try store.load(origin: "https://one/", userID: 1) == nil)
        #expect(try store.load(origin: "https://one/", userID: 2)?.favorites == [b])
    }

    @Test func resetRequiresExplicitResolutionAndKeepsPendingEdits() throws {
        var state = try CoreScopeAccountSelectionState(remote: settings([a]))
        state.favorites.insert(b)
        let original = try settings([c])
        let reset = CoreScopeAccountSettings(revision: 1, generation: "new-generation", doc: original.doc, allowlist: original.allowlist)
        #expect(throws: CoreScopeAccountError.self) { try state.refresh(reset) }
        #expect(state.favorites == [a, b])
        #expect(state.baseline.generation == "g")
        #expect(throws: CoreScopeAccountError.self) {
            try CoreScopeFavoriteMerge.document(base: state.baseline, local: state.favorites, remote: reset)
        }
        var restored = state
        try restored.restore(onto: reset)
        #expect(restored.favorites == [a, b, c])
        #expect(restored.baseline.generation == "new-generation")
        let accepted = try CoreScopeAccountSelectionState(remote: reset)
        #expect(accepted.favorites == [c])
    }

    @Test func refreshPreservesPendingEditsAndDoesNotResurrectRemoteDeletions() throws {
        var state = try CoreScopeAccountSelectionState(remote: settings([a, b]))
        state.favorites.remove(a)
        state.favorites.insert(d)
        try state.refresh(settings([a, c]))
        #expect(state.favorites == [c, d])
        try state.refresh(settings([a, c]))
        #expect(state.favorites == [c, d])
    }

    @Test func removingAFavoriteFiltersBothKeysAndPreservesOtherMyNodeFields() throws {
        let remote = try settings([a, c], claimed: [a, b])
        var state = try CoreScopeAccountSelectionState(remote: remote)
        #expect(state.favoriteKeys == [a, b, c])
        #expect(state.myNodeNames[b] == "Roof")
        state.removeFavorite(a.uppercased())
        #expect(state.favoriteKeys == [b, c])
        #expect(state.hasPendingEdits)
        try state.refresh(remote)
        let (document, selection) = try CoreScopeFavoriteMerge.document(base: state.baseline, local: state.favorites,
            remote: remote, removingMyNodes: state.removedMyNodes ?? [])
        #expect(selection.favorites == [c])
        #expect(selection.myNodes == [b: "Roof"])
        let kept = try #require(document.keys["meshcore-my-nodes"])
        let rows = try JSONDecoder().decode([[String: String]].self, from: Data(kept.utf8))
        #expect(rows == [["pubkey": b, "name": "Roof", "future": "preserve"]])
        #expect(document.keys["meshcore-theme"] == "dark")
        let accepted = CoreScopeAccountSettings(revision: 2, generation: remote.generation,
            doc: document, allowlist: remote.allowlist)
        try state.acknowledge(accepted, sentFavorites: state.favorites)
        #expect(!state.hasPendingEdits)
    }

    @Test func writesAreThrottledAcrossClientsIncludingFailedAttempts() async throws {
        let gate = CoreScopeAccountWriteGate()
        let now = Date(timeIntervalSince1970: 1_000)
        try await gate.reserve(origin: "https://one/", now: now)
        await #expect(throws: CoreScopeAccountError.self) {
            try await gate.reserve(origin: "https://one/", now: now.addingTimeInterval(59))
        }
        try await gate.reserve(origin: "https://two/", now: now)
        try await gate.reserve(origin: "https://one/", now: now.addingTimeInterval(60))
    }

    @Test @MainActor func controllerRejectsChangedAccountBeforeReadingOrUploadingSelections() async throws {
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let origin = try #require(URL(string: "https://switched-account.fixture/"))
        let client = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "synthetic")
        let staleUser = CoreScopeAccountUser(id: 8, email: "other@example.test", displayName: "Other", csrfToken: "old")
        let model = CoreScopeAccountModel(client: client, origin: origin.absoluteString, user: staleUser)
        await model.sync(upload: true)
        #expect(model.user == nil)
        #expect(model.selection == nil)
        #expect(fixture.requests.map { $0.url?.path } == ["/api/auth/me"])
    }

    @Test @MainActor func controllerPausesResetAndRetainsPendingEditsAfterConflict() async throws {
        let suite = "account-controller-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = CoreScopeAccountSelectionStore(defaults: defaults)
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let origin = try #require(URL(string: "https://controller-\(UUID().uuidString.lowercased()).fixture/"))
        let client = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "synthetic")
        let user = CoreScopeAccountUser(id: 7, email: "fixture@example.test", displayName: "Test", csrfToken: "csrf-fixture")
        var state = try CoreScopeAccountSelectionState(remote: settings([a]))
        state.favorites.insert(b)
        try store.save(state, origin: origin.absoluteString, userID: 7)
        let remote = try settings([c])
        fixture.response = try JSONEncoder().encode(CoreScopeAccountSettings(revision: 1, generation: "reset",
            doc: remote.doc, allowlist: remote.allowlist))
        let model = CoreScopeAccountModel(store: store, client: client, origin: origin.absoluteString, user: user)
        await model.sync(upload: true)
        #expect(model.resetDocument != nil)
        #expect(model.selection?.favorites == [a, b])
        #expect(!fixture.requests.contains { $0.httpMethod == "PUT" })
        await model.resolveReset(restore: true)
        #expect(model.selection?.favorites == [a, b, c])
        fixture.putCode = 409
        await model.sync(upload: true)
        #expect(fixture.requests.filter { $0.httpMethod == "PUT" }.count == 1)
        #expect(try store.load(origin: origin.absoluteString, userID: 7)?.favorites == [a, b, c])
        await model.sync(upload: true)
        #expect(fixture.requests.filter { $0.httpMethod == "PUT" }.count == 1)
        await model.logout()
        #expect(try store.load(origin: origin.absoluteString, userID: 7) == nil)
        #expect(model.user == nil)
    }

    @Test @MainActor func accountFavoritesReplaceDeviceMembershipAndStayOnSignOut() async throws {
        let suite = "unified-favorites-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let accounts = CoreScopeAccountSelectionStore(defaults: defaults)
        let favorites = FavoritesStore(defaults: defaults, accountStore: accounts)
        let origin = try #require(URL(string: "https://unified-\(UUID().uuidString.lowercased()).fixture/"))
        let source = try #require(origin.host)
        favorites.applyAccountNodes([a], names: [a: "Device node"], source: source)
        favorites.applyAccountNodes([a], names: [:], source: "another.fixture")
        try accounts.save(CoreScopeAccountSelectionState(remote: settings([b], claimed: [b, c])),
            origin: origin.absoluteString, userID: 7)
        accounts.activate(origin: origin.absoluteString, userID: 7)
        #expect(Set(favorites.items.filter { $0.source == source }.map(\.entityID)) == [b, c])
        #expect(favorites.items.first { $0.entityID == c }?.title == "Roof")
        let shared = try #require(favorites.items.first { $0.entityID == b })
        favorites.remove(shared)
        #expect(!favorites.contains(kind: .node, entityID: b, source: source))
        let added = MeshNode(publicKey: d, name: "Added in app", role: "unknown", lat: nil, lon: nil,
            lastSeen: nil, firstSeen: nil, advertCount: nil, hashSize: nil, hashSizeInconsistent: nil,
            lastHeard: nil, defaultScope: nil)
        favorites.toggle(node: added, source: source)
        #expect(try accounts.load(origin: origin.absoluteString, userID: 7)?.favorites == [d])
        #expect(favorites.nodeKeys(source: source) == [a])

        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [AccountFixtureProtocol.self]
        let client = try CoreScopeAccountClient(origin: origin, configuration: config, cookie: "synthetic")
        let user = CoreScopeAccountUser(id: 7, email: "fixture@example.test", displayName: "Test", csrfToken: "csrf-fixture")
        let model = CoreScopeAccountModel(store: accounts, client: client, origin: origin.absoluteString,
            source: source, user: user, favorites: favorites)
        await model.logout()

        #expect(model.user == nil)
        #expect(favorites.nodeKeys(source: source) == [c, d])
        #expect(favorites.nodeKeys(source: "another.fixture") == [a])
        let restarted = FavoritesStore(defaults: defaults, accountStore: CoreScopeAccountSelectionStore(defaults: defaults))
        #expect(restarted.nodeKeys(source: source) == [c, d])
        #expect(restarted.items.first { $0.entityID == c }?.title == "Roof")
    }

    @Test @MainActor func roamingPreservesHomeAccountAndFavoritesAcrossRelaunch() throws {
        let suite = "roaming-favorites-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }

        let analyzer = AnalyzerSettings(defaults: defaults)
        analyzer.host = "home.fixture"
        let home = analyzer.baseURL.absoluteString
        let accounts = CoreScopeAccountSelectionStore(defaults: defaults)
        try accounts.save(CoreScopeAccountSelectionState(remote: settings([a])), origin: home, userID: 7)
        accounts.activate(origin: home, userID: 7)
        let favorites = FavoritesStore(defaults: defaults, accountStore: accounts)

        analyzer.beginVisit(to: "visiting.fixture")
        favorites.applyAccountNodes([b], names: [b: "Visited node"], source: analyzer.host)
        #expect(accounts.isActive(source: "home.fixture"))
        #expect(!accounts.isActive(source: "visiting.fixture"))
        #expect(favorites.contains(kind: .node, entityID: a, source: "home.fixture"))

        let restarted = AnalyzerSettings(defaults: defaults)
        let restartedAccounts = CoreScopeAccountSelectionStore(defaults: defaults)
        let restartedFavorites = FavoritesStore(defaults: defaults, accountStore: restartedAccounts)
        #expect(restarted.host == "visiting.fixture")
        restarted.returnToHomeSource()
        #expect(restarted.host == "home.fixture")
        #expect(restartedAccounts.isActive(source: "home.fixture"))
        #expect(restartedFavorites.contains(kind: .node, entityID: a, source: "home.fixture"))
        #expect(restartedFavorites.contains(kind: .node, entityID: b, source: "visiting.fixture"))
    }

    @Test @MainActor func signInOfferIsRememberedPerAccountAndSource() throws {
        let suite = "favorites-offer-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let accounts = CoreScopeAccountSelectionStore(defaults: defaults)
        let origin = "https://offer.fixture/"
        var state = try CoreScopeAccountSelectionState(remote: settings([a], claimed: [b]))
        let device: Set<String> = [a, b, c]
        let offer = accounts.offeredDeviceFavorites(device, state: state, origin: origin, userID: 7)
        #expect(offer == [c])
        state.favorites.formUnion(offer)
        #expect(state.favorites == [a, c])
        #expect(state.myNodeNames == [b: "Roof"])
        accounts.finishDeviceFavoritesOffer(origin: origin, userID: 7)
        accounts.finishDeviceFavoritesOffer(origin: origin, userID: 8)
        let restarted = CoreScopeAccountSelectionStore(defaults: defaults)
        #expect(restarted.offeredDeviceFavorites([d], state: state, origin: origin, userID: 7).isEmpty)
        #expect(restarted.offeredDeviceFavorites([d], state: state, origin: origin, userID: 8).isEmpty)
        #expect(restarted.offeredDeviceFavorites([d], state: state, origin: origin, userID: 9) == [d])
        #expect(restarted.offeredDeviceFavorites([d], state: state, origin: "https://other.fixture/", userID: 7) == [d])
    }

    @Test @MainActor func editsDuringSettingsReadAndWriteRemainPending() async throws {
        let suite = "inflight-edits-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = CoreScopeAccountSelectionStore(defaults: defaults)
        let origin = try #require(URL(string: "https://inflight-\(UUID().uuidString.lowercased()).fixture/"))
        let source = AnalyzerSettings.normalizedHost(origin.absoluteString)
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        fixture.response = try JSONEncoder().encode(settings([a, b]))
        fixture.putResponse = Data(#"{"revision":2,"generation":"g"}"#.utf8)
        var initial = try CoreScopeAccountSelectionState(remote: settings([a, b]))
        initial.favorites.insert(c)
        try store.save(initial, origin: origin.absoluteString, userID: 7)
        fixture.beforeResponse = { request in
            guard request.url?.path == "/api/account/settings" else { return }
            await MainActor.run {
                try? store.removeFavorite(request.httpMethod == "PUT" ? b : a, source: source)
            }
        }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let client = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "synthetic")
        let user = CoreScopeAccountUser(id: 7, email: "fixture@example.test", displayName: "Test", csrfToken: "csrf-fixture")
        let model = CoreScopeAccountModel(store: store, client: client, origin: origin.absoluteString, user: user)
        await model.sync(upload: true)
        let saved = try #require(try store.load(origin: origin.absoluteString, userID: 7))
        #expect(saved.favorites == [c])
        #expect(Set(try CoreScopeFavoriteMerge.selection(saved.baseline).favorites) == [b, c])
        #expect(saved.hasPendingEdits)
        #expect(model.message?.contains("Newer edits") == true)
        #expect(fixture.requests.filter { $0.httpMethod == "PUT" }.count == 1)
    }

    @Test @MainActor func expiryHidesAccountButPreservesPendingEditsAndOfflineLogoutPurgesThem() async throws {
        let suite = "expired-account-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = CoreScopeAccountSelectionStore(defaults: defaults)
        let origin = try #require(URL(string: "https://expiry.fixture/"))
        var state = try CoreScopeAccountSelectionState(remote: settings([a]))
        state.favorites.insert(b)
        try store.save(state, origin: origin.absoluteString, userID: 7)
        store.activate(origin: origin.absoluteString, userID: 7)
        let fixture = AccountFixture()
        fixture.meCode = 401
        AccountFixtureProtocol.fixture = fixture
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let client = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "synthetic", save: { fixture.save($0) })
        let user = CoreScopeAccountUser(id: 7, email: "fixture@example.test", displayName: "Test", csrfToken: "csrf-fixture")
        let model = CoreScopeAccountModel(store: store, client: client, origin: origin.absoluteString, user: user)
        await model.sync(upload: true)
        #expect(model.user == nil)
        #expect(store.visibleState(source: "expiry.fixture") == nil)
        #expect(try store.load(origin: origin.absoluteString, userID: 7)?.favorites == [a, b])
        #expect(fixture.token == nil)
        fixture.meCode = nil
        fixture.code = 503
        let restoredClient = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "restored", save: { fixture.save($0) })
        let restored = CoreScopeAccountModel(store: store, client: restoredClient, origin: origin.absoluteString, user: user)
        await restored.logout()
        #expect(restored.user == nil)
        #expect(try store.load(origin: origin.absoluteString, userID: 7) == nil)
        #expect(fixture.token == nil)
        #expect(restored.message?.contains("revocation was not confirmed") == true)
    }

    @Test @MainActor func unchangedFavoritesDoNotWriteToNormalizeServerJSON() async throws {
        let suite = "no-op-sync-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let original = try settings([a])
        var keys = try #require(original.doc).keys
        keys["meshcore-favorites"] = #"[ "\#(a)" ]"#
        let remote = CoreScopeAccountSettings(revision: original.revision, generation: original.generation,
            doc: .init(v: 1, keys: keys), allowlist: original.allowlist)
        fixture.response = try JSONEncoder().encode(remote)
        let origin = try #require(URL(string: "https://no-op.fixture/"))
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let client = try CoreScopeAccountClient(origin: origin, configuration: configuration, cookie: "synthetic")
        let user = CoreScopeAccountUser(id: 7, email: "fixture@example.test", displayName: "Test", csrfToken: "csrf-fixture")
        let model = CoreScopeAccountModel(store: CoreScopeAccountSelectionStore(defaults: defaults), client: client,
            origin: origin.absoluteString, user: user)
        await model.sync(upload: true)
        #expect(model.selection?.favorites == [a])
        #expect(model.selection?.hasPendingEdits == false)
        #expect(!fixture.requests.contains { $0.httpMethod == "PUT" })
    }

    @Test func independentAdditionsAndDeletionsPreserveClaimsAndOtherSettings() throws {
        let base = try settings([a, b], claimed: [d])
        let remote = try settings([a, c], claimed: [d])
        let (document, selection) = try CoreScopeFavoriteMerge.document(base: base, local: [b], remote: remote)
        #expect(selection.keys == [c, d])
        #expect(document.keys["meshcore-theme"] == "dark")
        #expect(document.keys["meshcore-my-nodes"] == remote.doc?.keys["meshcore-my-nodes"])
        #expect(!selection.favorites.contains(d))
    }

    @Test func firstSyncUnionsAndDeduplicatesCaseWithoutRewritingRemoteSpelling() throws {
        let remote = try settings([a.uppercased()], claimed: [b])
        let (_, selection) = try CoreScopeFavoriteMerge.document(base: nil, local: [a, c], remote: remote)
        #expect(selection.keys == [a, b, c])
        #expect(selection.favorites == [a.uppercased(), c])
        #expect(throws: (any Error).self) { try CoreScopeFavoriteMerge.selection(settings(["invalid"])) }
    }

    @Test func sessionRenewalOriginCSRFAndConflictAreHandledWithoutLeakingPublicCookies() async throws {
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let origin = try #require(URL(string: "https://account.fixture"))
        let client = try CoreScopeAccountClient(origin: origin, configuration: configuration,
            save: { fixture.save($0) })
        #expect(try await client.supportsAccounts())
        let user = try await client.login(email: "fixture@example.test", password: "synthetic-only")
        #expect(user.id == 7)
        _ = try await client.me()
        #expect(fixture.token == "renewed")
        let remote = try settings([a])
        fixture.response = try JSONEncoder().encode(remote)
        _ = try await client.settings()
        fixture.code = 409
        await #expect(throws: CoreScopeAccountError.self) {
            try await client.put(try #require(remote.doc), base: remote, csrf: user.csrfToken)
        }
        let write = try #require(fixture.requests.last)
        #expect(write.value(forHTTPHeaderField: "Cookie") == "cs_session=renewed")
        #expect(write.value(forHTTPHeaderField: "X-CS-CSRF") == "csrf-fixture")
        #expect(write.value(forHTTPHeaderField: "Origin") == "https://account.fixture")
        #expect(fixture.requests.first?.value(forHTTPHeaderField: "Cookie") == nil)
        fixture.code = 200
        try await client.logout()
        #expect(fixture.token == nil)
    }

    @Test func invalidatedSourceCannotMakeAuthenticatedRequests() async throws {
        let lifetime = AnalyzerSourceSession()
        let client = try CoreScopeAccountClient(origin: #require(URL(string: "https://account.fixture")),
            cookie: "synthetic", lifetime: lifetime)
        lifetime.invalidate()
        await #expect(throws: CancellationError.self) { try await client.me() }
    }
    @Test func repeaterManagementUsesCurrentAccountAndRejectsStaleEdits() async throws {
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let client = try CoreScopeAccountClient(origin: #require(URL(string: "https://repeater.fixture")),
            configuration: configuration, cookie: "session")
        #expect(try await client.supportsRepeaterManagement() == false)
        fixture.repeaterTokens = true
        #expect(try await client.supportsRepeaterManagement())
        fixture.response = Data("""
            {"repeaters":[{"pubkey":"\(a)","name":"Roof","known":true,"inactive":true,
            "lastHeard":"2026-11-20T05:00:00Z","comaintainers":["Operator"]}]}
            """.utf8)
        let repeater = try #require(try await client.repeaters().repeaters.first)
        #expect(repeater.inactive == true)
        #expect(repeater.lastHeard != nil)
        try await client.removeRepeaterClaim(a)
        let removal = try #require(fixture.requests.last)
        #expect(removal.httpMethod == "DELETE")
        #expect(removal.url?.path == "/api/repeaters/\(a)/claim")
        #expect(removal.value(forHTTPHeaderField: "X-CS-CSRF") == "csrf-fixture")
        fixture.putCode = 409
        await #expect(throws: AccountRepeaterError.staleRevision) {
            try await client.saveRepeater(a, edit: .init(baseRevision: 3, heightM: nil, gainDbi: 4, status: "", power: "", notes: ""))
        }
        #expect(fixture.requests.last?.httpMethod == "PUT")
    }

    @Test func repeaterClaimRequestsDecodeAndDoNotStartCooldown() async throws {
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let client = try CoreScopeAccountClient(origin: #require(URL(string: "https://claim-request.fixture")),
            configuration: configuration, cookie: "session")
        let details = """
            {"pubkey":"\(a)","revision":1,"gainDbi":4,"notes":"","claimedByMe":false,
            "canEdit":false,"claimers":[]
            """
        fixture.response = Data((details + "}").utf8)
        let legacy = try await client.repeaterDetails(a)
        #expect(!legacy.isClaimPending && !legacy.needsClaimApproval)
        fixture.response = Data((details + #","claimPending":true,"claimNeedsApproval":true}"#).utf8)
        let current = try await client.repeaterDetails(a)
        #expect(current.isClaimPending && current.needsClaimApproval)

        guard case .claimed = try await client.claimRepeater(a) else {
            Issue.record("Expected an immediate claim"); return
        }
        fixture.code = 202
        guard case .requested = try await client.claimRepeater(a) else {
            Issue.record("Expected a pending request"); return
        }
        fixture.code = 409
        fixture.headers = ["Retry-After": "3600"]
        fixture.response = Data(#"{"error":"declined","retryAt":"2026-12-10T15:00:00.123Z"}"#.utf8)
        guard case .declined(let date) = try await client.claimRepeater(a) else {
            Issue.record("Expected a decline with a retry date"); return
        }
        let retryAt = try Date.ISO8601FormatStyle(includingFractionalSeconds: true).parse("2026-12-10T15:00:00.123Z")
        #expect(date == retryAt)

        fixture.code = 200
        fixture.response = Data(#"{"repeaters":[]}"#.utf8)
        let empty = try await client.repeaters()
        #expect(empty.pendingRequests.isEmpty && empty.isEmpty)

        fixture.response = Data("""
            {"repeaters":[],"requested":[
              {"pubkey":"\(a)","name":"Roof","requestedAt":"2026-12-04T12:00:00Z"},
              {"pubkey":"\(b)","requestedAt":"2026-12-03T12:00:00Z"}]}
            """.utf8)
        let requests = try await client.repeaters()
        #expect(requests.repeaters.isEmpty && !requests.isEmpty)
        #expect(requests.pendingRequests.map(\.title) == ["Roof", String(b.prefix(12))])
        #expect(requests.pendingRequests[0].requestedAt > requests.pendingRequests[1].requestedAt)
        try await client.removeRepeaterClaim(a)
        #expect(fixture.requests.last?.httpMethod == "DELETE")
    }

    @Test func reviewsRepeaterClaimRequestsWithoutStartingAnOriginCooldown() async throws {
        let fixture = AccountFixture()
        AccountFixtureProtocol.fixture = fixture
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [AccountFixtureProtocol.self]
        let client = try CoreScopeAccountClient(origin: #require(URL(string: "https://claim-review.fixture")),
            configuration: configuration, cookie: "session")
        let details = """
            {"pubkey":"\(a)","revision":1,"gainDbi":4,"notes":"","claimedByMe":true,"canEdit":true,"claimers":[]
            """
        let row = """
            {"pubkey":"\(a)","name":"Roof","known":true,"comaintainers":[]
            """
        let requests = #","claimRequests":[{"userId":42,"displayName":"Pat","requestedAt":"2026-12-04T12:00:00Z"}]"#

        fixture.response = Data((details + "}").utf8)
        #expect(try await client.repeaterDetails(a).pendingClaimReviews.isEmpty)
        fixture.response = Data((details + requests + "}").utf8)
        let review = try #require(try await client.repeaterDetails(a).pendingClaimReviews.first)
        #expect(review.userId == 42)
        #expect(review.displayName == "Pat")
        let expectedDate = try Date.ISO8601FormatStyle().parse("2026-12-04T12:00:00Z")
        #expect(review.requestedAt == expectedDate)

        fixture.response = Data(("{\"repeaters\":[" + row + "}]}").utf8)
        #expect(try await client.repeaters().repeaters.first?.pendingClaimReviews.isEmpty == true)
        fixture.response = Data(("{\"repeaters\":[" + row + requests + "}]}").utf8)
        #expect(try await client.repeaters().repeaters.first?.pendingClaimReviews.first?.userId == 42)

        fixture.response = Data((details + "}").utf8)
        for action in [AccountClaimReviewAction.approve, .decline] {
            func submit() async throws -> AccountClaimReviewOutcome {
                switch action {
                case .approve: try await client.approveClaimRequest(a.uppercased(), userID: 42)
                case .decline: try await client.declineClaimRequest(a.uppercased(), userID: 42)
                }
            }
            fixture.code = 200
            guard case .done(let updated) = try await submit() else {
                Issue.record("Expected updated repeater details"); return
            }
            #expect(updated.pubkey == a)
            #expect(fixture.requests.last?.httpMethod == "POST")
            #expect(fixture.requests.last?.url?.path == "/api/repeaters/\(a)/claim-requests/42/\(action.rawValue)")
            fixture.code = 404
            guard case .gone = try await submit() else {
                Issue.record("Expected a gone request"); return
            }
            fixture.code = 403
            guard case .reviewInBrowser = try await submit() else {
                Issue.record("Expected browser fallback"); return
            }
            fixture.code = 429
            fixture.headers = ["Retry-After": "3600"]
            do {
                _ = try await submit()
                Issue.record("Expected rate limiting")
            } catch BeaconAPIError.rateLimited(let until) {
                #expect(until > .now)
            }
            fixture.code = 200
            #expect(try await client.repeaterDetails(a).pubkey == a)
        }
    }

}

private final class AccountFixture: @unchecked Sendable {
    private let lock = NSLock()
    private var saved: String?
    var token: String? { lock.withLock { saved } }
    var requests: [URLRequest] = []
    var code = 200
    var headers: [String: String] = [:]
    var putCode: Int?
    var repeaterTokens = false
    var meCode: Int?
    var putResponse: Data?
    var beforeResponse: (@Sendable (URLRequest) async -> Void)?
    var response = Data()
    func save(_ token: String?) { lock.withLock { saved = token } }
    func answer(_ request: URLRequest) -> (Int, [String: String], Data) {
        lock.withLock {
            requests.append(request)
            if request.url?.path == "/api/config/client" {
                return (200, [:], Data(
                    "{\"userManagement\":{\"enabled\":true,\"repeaterTokens\":\(repeaterTokens)}}".utf8
                ))
            }
            if request.url?.path == "/api/auth/me", let meCode { return (meCode, [:], Data()) }
            if request.url?.path == "/api/auth/login" || request.url?.path == "/api/auth/me" {
                let token = request.url?.path == "/api/auth/login" ? "initial" : "renewed"
                return (200, ["Set-Cookie": "cs_session=\(token); Path=/; Secure; HttpOnly"],
                    Data(#"{"id":7,"email":"fixture@example.test","displayName":"Test","csrfToken":"csrf-fixture"}"#.utf8))
            }
            return (request.httpMethod == "PUT" ? (putCode ?? code) : code, headers, request.httpMethod == "PUT" ? (putResponse ?? response) : response)
        }
    }
}

private final class AccountFixtureProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var fixture = AccountFixture()
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    private var responseTask: Task<Void, Never>?
    override func startLoading() {
        let fixture = Self.fixture
        responseTask = Task {
        await fixture.beforeResponse?(request)
        guard !Task.isCancelled else { return }
        let (code, headers, data) = fixture.answer(request)
        guard let url = request.url, let response = HTTPURLResponse(url: url, statusCode: code,
            httpVersion: nil, headerFields: headers) else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: data)
        client?.urlProtocolDidFinishLoading(self)
        }
    }
    override func stopLoading() { responseTask?.cancel() }
}
