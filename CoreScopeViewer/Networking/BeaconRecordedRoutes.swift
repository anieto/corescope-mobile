import Foundation

struct BeaconRecordedRoute: Sendable {
    struct Hop: Decodable, Sendable {
        struct Node: Decodable, Sendable {
            let publicKey: String?
            let name: String?
            let latitude: Double?
            let longitude: Double?
            let lat: Double?
            let lng: Double?
        }

        let hashBytes: String
        let node: Node?
        var label: String { node?.name.flatMap { $0.isEmpty ? nil : $0 } ?? hashBytes.uppercased() }
    }

    struct WithinRegion: Decodable, Sendable {
        let hopCount: Int
        let hops: [Hop]
        let lastSeen: Date

        var route: BeaconRecordedRoute {
            BeaconRecordedRoute(hopCount: hopCount, hops: hops, lastSeen: lastSeen)
        }
    }

    struct CrossRegion: Decodable, Sendable {
        struct Boundary: Decodable, Sendable { let lastSeen: Date }
        let sourceSegment: [Hop]
        let targetSegment: [Hop]
        let crossHop: Boundary
        let totalHops: Int

        var route: BeaconRecordedRoute {
            BeaconRecordedRoute(hopCount: totalHops, hops: sourceSegment + targetSegment, lastSeen: crossHop.lastSeen)
        }
    }

    let hopCount: Int
    let hops: [Hop]
    let lastSeen: Date

    func matchesEndpoints(source: String, target: String) -> Bool {
        func matches(_ hop: Hop?, _ key: String) -> Bool {
            guard let resolved = hop?.node?.publicKey, !resolved.isEmpty else { return true }
            return resolved.lowercased() == key.lowercased()
        }
        return matches(hops.first, source) && matches(hops.last, target)
    }
}

extension BeaconBackend {
    func recordedRoutes(from source: String, to target: String, region: String?) async throws -> [BeaconRecordedRoute]? {
        async let fromNode = nodeReader.nodeSummary(publicKey: source)
        async let toNode = nodeReader.nodeSummary(publicKey: target)
        let (a, b) = try await (fromNode, toNode)
        func prefix(_ key: String, node: BeaconNodeReader.Node?) -> String {
            // Beacon can match a longer query prefix to a route recorded with shorter hops.
            // With no advertised width, narrow the search before the server applies its result limit.
            let width = node?.hashSize.flatMap { (1...4).contains($0) ? $0 : nil } ?? 4
            return String(key.lowercased().prefix(width * 2))
        }
        let from = prefix(source, node: a)
        let to = prefix(target, node: b)
        let areaA = a?.iatas?.max { ($0.lastHeard ?? .distantPast) < ($1.lastHeard ?? .distantPast) }?.iata
        let areaB = b?.iatas?.max { ($0.lastHeard ?? .distantPast) < ($1.lastHeard ?? .distantPast) }?.iata
        let selected = region?.split(separator: ",").map(String.init) ?? []
        func filter(_ codes: [String]) -> [URLQueryItem] {
            let codes = Set(codes.map { $0.uppercased() }).sorted()
            return (1...100).contains(codes.count) ? [.init(name: "iatas", value: codes.joined(separator: ","))] : []
        }
        let within: [BeaconRecordedRoute.WithinRegion]
        do {
            within = try await client.get(["routes", "search"], query: [
                .init(name: "from", value: from), .init(name: "to", value: to)
            ] + filter(selected))
        } catch BeaconAPIError.server(status: 404, code: _) {
            return nil
        }
        var routes = within.map(\.route)
        if let areaA, let areaB, areaA != areaB {
            // A recorded crossing can use any region where either endpoint was heard.
            // With no region selected, leave Beacon's cross-region search unscoped.
            let heardAreas = (a?.iatas ?? []).map(\.iata) + (b?.iatas ?? []).map(\.iata)
            let crossFilter = selected.isEmpty ? [] : filter(selected + heardAreas)
            do {
                let cross: [BeaconRecordedRoute.CrossRegion] = try await client.get(["routes", "cross"], query: [
                    .init(name: "fromHash", value: from), .init(name: "toHash", value: to)
                ] + crossFilter)
                routes += cross.map(\.route)
            } catch BeaconAPIError.server(status: 404, code: _) {
                // A server can support within-region searches only.
            }
        }
        return routes.filter { $0.matchesEndpoints(source: source, target: target) }.sorted { ($0.hopCount, -$0.lastSeen.timeIntervalSince1970) <
            ($1.hopCount, -$1.lastSeen.timeIntervalSince1970) }
    }
}
