import Foundation
import Observation
import SwiftUI

/// Holds the single configurable CoreScope host the app talks to. Defaults
/// to MeshTexas's analyzer, but any CoreScope-hosting community's host can
/// be substituted here without any other code change, since every screen
/// derives its region/area/map config from that host's own /api/config/*
/// endpoints rather than assuming Texas-specific values.
@Observable
final class AnalyzerSettings {
    static let defaultHost = "analyzer.meshtexas.org"

    private static let hostDefaultsKey = "analyzerHost"
    private static let visitingHostDefaultsKey = "meshRoamingVisitingHost"
    private static let visitingAreaDefaultsKey = "meshRoamingVisitingMapArea"

    private let defaults: UserDefaults
    private(set) var homeHost: String
    private(set) var visitingHost: String?
    private(set) var visitingMapArea: RoamingArea?
    private(set) var sourceSession = AnalyzerSourceSession()
    private(set) var beaconBackend: BeaconBackend?
    private(set) var backendSelectionError: String?
    private(set) var sourceIsReady = false
    private(set) var sourceResolutionID = UUID()
    private var resolvingID: UUID?
    private var refreshingBeaconSessionID: UUID?
    private(set) var sourcePresentationID = UUID()

    var host: String {
        get { visitingHost ?? homeHost }
        set {
            let previousHost = host
            homeHost = newValue
            defaults.set(newValue, forKey: Self.hostDefaultsKey)
            setVisitingHost(nil)
            activeHostDidChange(from: previousHost)
        }
    }

    var savedHost: String? { defaults.string(forKey: Self.hostDefaultsKey) }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        homeHost = defaults.string(forKey: Self.hostDefaultsKey) ?? Self.defaultHost
        visitingHost = defaults.string(forKey: Self.visitingHostDefaultsKey)
        if visitingHost != nil, let data = defaults.data(forKey: Self.visitingAreaDefaultsKey) {
            visitingMapArea = try? JSONDecoder().decode(RoamingArea.self, from: data)
        }
    }

    /// Check the destination with an independent session while the current feed stays active.
    @MainActor
    func checkVisitingSource(
        _ source: AnalyzerSource, catalog: BeaconServerCatalog = .shared,
        session: URLSession = .shared
    ) async throws {
        let host = Self.normalizedHost(source.host)
        guard let baseURL = URL(string: "https://\(host)"), baseURL.host != nil else {
            throw URLError(.badURL)
        }
        let probe = AnalyzerSourceSession()
        defer { probe.invalidate() }
        let backend: any AnalyzerBackend
        switch source.backendType {
        case .coreScope:
            backend = CoreScopeBackend(client: APIClient(baseURL: baseURL, session: session), sourceSession: probe)
        case .beacon:
            let client = try BeaconAPIClient(baseURL: baseURL, sourceSession: probe, session: session)
            let info = try await catalog.resolve(using: client, refreshKnown: true)
            backend = try BeaconBackend(client: client, verifiedServerInfo: info)
        }
        _ = try await backend.packetPage(region: nil, pageSize: 1, payloadType: nil, cursor: nil)
        try Task.checkCancellation()
    }

    /// Call after the destination has passed its connection check.
    func beginVisit(to destination: String, mapArea: RoamingArea? = nil) {
        let destination = Self.normalizedHost(destination)
        let previousHost = host
        guard !destination.isEmpty,
              destination.lowercased() != Self.normalizedHost(homeHost).lowercased(),
              destination.lowercased() != Self.normalizedHost(previousHost).lowercased() else { return }
        setVisitingHost(destination, mapArea: mapArea)
        activeHostDidChange(from: previousHost)
    }

    func returnToHomeSource() {
        guard let visitingHost else { return }
        setVisitingHost(nil)
        activeHostDidChange(from: visitingHost)
    }

    private func setVisitingHost(_ value: String?, mapArea: RoamingArea? = nil) {
        defaults.set(value, forKey: Self.visitingHostDefaultsKey)
        defaults.set(mapArea.flatMap { try? JSONEncoder().encode($0) }, forKey: Self.visitingAreaDefaultsKey)
        visitingMapArea = mapArea
        visitingHost = value
    }

    private func activeHostDidChange(from previousHost: String) {
        guard Self.normalizedHost(previousHost).lowercased() != Self.normalizedHost(host).lowercased() else { return }
        beaconBackend = nil
        backendSelectionError = nil
        renewSourceSession()
        requestSourceResolution()
    }

    func requestSourceResolution() {
        sourceIsReady = false
        backendSelectionError = nil
        sourceResolutionID = UUID()
    }

    @MainActor
    func resolveSource(
        knownCoreScope: Bool, requiresBeacon: Bool = false,
        catalog: BeaconServerCatalog = .shared, session: URLSession = .shared
    ) async {
        let resolutionID = sourceResolutionID
        guard !sourceIsReady, resolvingID != resolutionID else { return }
        resolvingID = resolutionID
        defer { if resolvingID == resolutionID { resolvingID = nil } }
        let capturedSession = sourceSession
        var hasRememberedBeacon = false
        do {
            let client = try BeaconAPIClient(baseURL: baseURL, sourceSession: capturedSession, session: session)
            let remembered = await catalog.knownInfo(for: client)
            try capturedSession.check()
            guard sourceResolutionID == resolutionID else { return }
            if let remembered {
                hasRememberedBeacon = true
                try selectBeacon(verifiedServerInfo: remembered, expectedSessionID: capturedSession.id, session: session)
            } else if beaconBackend != nil {
                try beaconBackend?.serverInfo.requireSupported()
            } else if requiresBeacon || !knownCoreScope {
                do {
                    let info = try await catalog.resolve(using: client)
                    try capturedSession.check()
                    guard sourceResolutionID == resolutionID else { return }
                    try selectBeacon(verifiedServerInfo: info, expectedSessionID: capturedSession.id, session: session)
                } catch BeaconAPIError.server(let status, _) where status == 404 && !requiresBeacon {
                    // An absent Beacon endpoint permits a positive CoreScope compatibility check.
                    try await Self.confirmCoreScope(baseURL: client.baseURL, session: session, sourceSession: capturedSession)
                } catch is DecodingError where !requiresBeacon {
                    // So does a successful answer that isn't Beacon JSON: CoreScope serves its web
                    // page (200, HTML) for every unknown path, /api/v1/info included. Errors,
                    // timeouts and throttling still never count as evidence of CoreScope.
                    try await Self.confirmCoreScope(baseURL: client.baseURL, session: session, sourceSession: capturedSession)
                }
            }
            guard sourceResolutionID == resolutionID, sourceSession.isCurrent, !Task.isCancelled else { return }
            backendSelectionError = nil
            sourceIsReady = true
        } catch {
            guard sourceResolutionID == resolutionID, sourceSession.id == capturedSession.id else { return }
            backendSelectionError = error is CancellationError
                ? String(localized: "Source detection was interrupted. Retry to continue.") : error.localizedDescription
        }
        if hasRememberedBeacon && sourceResolutionID == resolutionID && !Task.isCancelled {
            await refreshBeaconInfo(catalog: catalog, session: session)
        }
    }

    @MainActor
    func refreshBeaconInfo(catalog: BeaconServerCatalog = .shared, session: URLSession = .shared) async {
        let captured = sourceSession
        let resolutionID = sourceResolutionID
        guard captured.isCurrent, refreshingBeaconSessionID != captured.id,
              let client = try? BeaconAPIClient(baseURL: baseURL, sourceSession: captured, session: session) else { return }
        refreshingBeaconSessionID = captured.id
        defer { if refreshingBeaconSessionID == captured.id { refreshingBeaconSessionID = nil } }
        guard await catalog.knownInfo(for: client) != nil, isCurrentRefresh(captured, resolutionID) else { return }
        do {
            let info = try await catalog.resolve(using: client, refreshKnown: true)
            guard isCurrentRefresh(captured, resolutionID) else { return }
            try selectBeacon(verifiedServerInfo: info, expectedSessionID: captured.id, session: session,
                             preservePresentation: true)
            backendSelectionError = nil
            sourceIsReady = true
        } catch let error as BeaconAPIError {
            guard case .unsupportedVersion = error, isCurrentRefresh(captured, resolutionID) else { return }
            sourceIsReady = false
            backendSelectionError = error.localizedDescription
            if beaconBackend != nil {
                beaconBackend = nil
                renewSourceSession()
            }
        } catch {
            // The verified backend remains usable when a refresh fails.
        }
    }

    private func isCurrentRefresh(_ captured: AnalyzerSourceSession, _ resolutionID: UUID) -> Bool {
        !Task.isCancelled && sourceResolutionID == resolutionID && sourceSession.id == captured.id && captured.isCurrent
    }

    /// The positive CoreScope check required before a custom host is treated as CoreScope.
    private static func confirmCoreScope(baseURL: URL, session: URLSession, sourceSession: AnalyzerSourceSession) async throws {
        let backend = CoreScopeBackend(client: APIClient(baseURL: baseURL, session: session), sourceSession: sourceSession)
        _ = try await backend.mapDefaults()
        try sourceSession.check()
    }

    // Detection must also call this if the backend kind changes without a host change.
    func renewSourceSession() {
        sourceSession.invalidate()
        sourceSession = AnalyzerSourceSession()
        sourcePresentationID = UUID()
        if let previous = beaconBackend {
            do {
                beaconBackend = try BeaconBackend(client: previous.client.replacingSourceSession(sourceSession),
                                                   verifiedServerInfo: previous.serverInfo)
                backendSelectionError = nil
            } catch {
                // Fail closed: an invalid Beacon selection must never route requests to CoreScope.
                sourceSession.invalidate()
                backendSelectionError = error.localizedDescription
            }
        }
    }

    func selectBeacon(
        verifiedServerInfo: BeaconServerInfo, expectedSessionID: UUID, session: URLSession = .shared,
        preservePresentation: Bool = false
    ) throws {
        try sourceSession.check()
        guard sourceSession.id == expectedSessionID else { throw CancellationError() }
        try verifiedServerInfo.requireSupported()
        if beaconBackend?.serverInfo == verifiedServerInfo { return }
        let nextSession = AnalyzerSourceSession()
        let client = try BeaconAPIClient(baseURL: baseURL, sourceSession: nextSession, session: session)
        let backend = try BeaconBackend(client: client, verifiedServerInfo: verifiedServerInfo)
        sourceSession.invalidate()
        beaconBackend = backend
        backendSelectionError = nil
        sourceSession = nextSession
        if !preservePresentation { sourcePresentationID = UUID() }
    }

    var baseURL: URL {
        URL(string: "https://\(normalizedHost)")!
    }

    var webSocketURL: URL {
        URL(string: "wss://\(normalizedHost)")!
    }

    static func normalizedHost(_ value: String) -> String {
        var candidate = value.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !candidate.isEmpty else { return "" }

        if !candidate.contains("://") {
            candidate = "https://\(candidate)"
        }

        guard let components = URLComponents(string: candidate),
              let host = components.host else {
            return value
                .replacingOccurrences(of: "https://", with: "")
                .replacingOccurrences(of: "wss://", with: "")
                .replacingOccurrences(of: "http://", with: "")
                .replacingOccurrences(of: "ws://", with: "")
                .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        }

        if let port = components.port {
            return "\(host):\(port)"
        }
        return host
    }

    private var normalizedHost: String {
        Self.normalizedHost(host)
    }
}


/// A view preference backed by local storage for the analyzer currently in use.
@propertyWrapper
struct AnalyzerPreference<Value: Codable>: DynamicProperty {
    @Environment(AnalyzerSettings.self) private var settings
    @AppStorage private var stored: Data
    private let defaultValue: Value

    init(wrappedValue: Value, _ key: String) {
        defaultValue = wrappedValue
        _stored = AppStorage(wrappedValue: Data(), "analyzerPreference." + key)
    }

    var wrappedValue: Value {
        get { value(for: sourceKey) }
        nonmutating set { setValue(newValue, for: sourceKey) }
    }

    var projectedValue: Binding<Value> {
        let source = sourceKey
        return Binding(get: { value(for: source) }, set: { setValue($0, for: source) })
    }

    private var sourceKey: String {
        AnalyzerSettings.normalizedHost(settings.host).lowercased()
    }

    private var values: [String: Value] {
        (try? JSONDecoder().decode([String: Value].self, from: stored)) ?? [:]
    }

    private func value(for source: String) -> Value {
        values[source] ?? defaultValue
    }

    private func setValue(_ value: Value, for source: String) {
        var updated = values
        updated.updateValue(value, forKey: source)
        if let data = try? JSONEncoder().encode(updated) {
            stored = data
        }
    }
}
