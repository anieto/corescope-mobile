import CoreLocation
import Foundation
import Observation

struct RoamingArea: Codable, Hashable {
    let id: String
    let name: String
    let latitude: Double
    let longitude: Double
    let radiusMeters: Double?
    let subdivisionCode: String?

    var center: CLLocation { CLLocation(latitude: latitude, longitude: longitude) }

    init?(id: String, name: String, center: [Double], radiusMeters: Double? = nil, subdivisionCode: String? = nil) {
        guard center.count == 2,
              CLLocationCoordinate2DIsValid(.init(latitude: center[0], longitude: center[1])) else { return nil }
        if subdivisionCode == nil {
            guard let radiusMeters, radiusMeters.isFinite, radiusMeters > 0 else { return nil }
        }
        self.id = id
        self.name = name
        latitude = center[0]
        longitude = center[1]
        self.radiusMeters = radiusMeters
        self.subdivisionCode = subdivisionCode
    }

    func contains(_ fix: CLLocation) -> Bool {
        if let subdivisionCode {
            return (RoamingSubdivisionBoundaries.clearance(in: subdivisionCode, at: fix.coordinate) ?? -.infinity)
                >= fix.horizontalAccuracy + 2_000
        }
        guard let radiusMeters else { return false }
        return center.distance(from: fix) + fix.horizontalAccuracy <= radiusMeters
    }

    func isOutside(_ fix: CLLocation, margin: Double = 0) -> Bool {
        if let subdivisionCode {
            guard let clearance = RoamingSubdivisionBoundaries.clearance(in: subdivisionCode, at: fix.coordinate) else {
                return false
            }
            return -clearance > fix.horizontalAccuracy + margin + 2_000
        }
        guard let radiusMeters else { return false }
        return center.distance(from: fix) - fix.horizontalAccuracy > radiusMeters + margin
    }
}

/// Simplified Census state boundaries, bundled for offline matching.
private enum RoamingSubdivisionBoundaries {
    private static let polygons: [String: [[[[Double]]]]] = {
        guard let url = Bundle.main.url(forResource: "us-state-boundaries", withExtension: "json"),
              let data = try? Data(contentsOf: url) else { return [:] }
        return (try? JSONDecoder().decode([String: [[[[Double]]]]].self, from: data)) ?? [:]
    }()

    static func referenceCenter(for code: String) -> [Double]? {
        guard let point = polygons[code]?.first?.first?.first, point.count == 2 else { return nil }
        return [point[1], point[0]]
    }

    /// Distance in meters to the nearest boundary, positive on land inside the subdivision.
    static func clearance(in code: String, at fix: CLLocationCoordinate2D) -> Double? {
        guard let polygons = polygons[code] else { return nil }
        let latitudeScale = 111_195.0
        let longitudeScale = latitudeScale * cos(fix.latitude * .pi / 180)
        var distance = Double.infinity
        var isInside = false

        for polygon in polygons {
            guard let reference = polygon.first?.first?.first else { continue }
            var insidePolygon = false
            for ring in polygon {
                let fixLongitude = wrappedLongitude(fix.longitude - reference)
                let points = ring.map { point in
                    SIMD2((wrappedLongitude(point[0] - reference) - fixLongitude) * longitudeScale,
                          (point[1] - fix.latitude) * latitudeScale)
                }
                for (a, b) in zip(points, points.dropFirst()) {
                    let segment = b - a
                    let lengthSquared = segment.x * segment.x + segment.y * segment.y
                    if lengthSquared > 0 {
                        let fraction = min(1, max(0, -(a.x * segment.x + a.y * segment.y) / lengthSquared))
                        let nearest = a + segment * fraction
                        distance = min(distance, hypot(nearest.x, nearest.y))
                    }
                    if (a.y > 0) != (b.y > 0), a.x - a.y * segment.x / segment.y > 0 {
                        insidePolygon.toggle()
                    }
                }
            }
            isInside = isInside || insidePolygon
        }
        return isInside ? distance : -distance
    }

    private static func wrappedLongitude(_ delta: Double) -> Double {
        if delta > 180 { return delta - 360 }
        if delta < -180 { return delta + 360 }
        return delta
    }
}

@Observable
@MainActor
final class MeshRoamingTravel {
    struct Suggestion {
        let area: RoamingArea
        let sources: [AnalyzerSource]
    }

    private struct PromptedStay: Codable {
        let area: RoamingArea
        let firstPromptAt: Date
        var reminderShown = false
        var triedSource = false
    }

    private struct Match {
        let area: RoamingArea
        let source: AnalyzerSource
        let subdivision: String?
        let metroID: String?
    }

    private let defaults: UserDefaults
    private static let enabledKey = "meshRoamingTravelEnabled"
    private static let homeKey = "meshRoamingHomeArea"
    private static let stayKey = "meshRoamingPromptedStay"
    private static let reminderDelay: TimeInterval = 4 * 24 * 60 * 60

    var isEnabled: Bool {
        didSet {
            defaults.set(isEnabled, forKey: Self.enabledKey)
            if !isEnabled { suggestion = nil }
        }
    }

    private(set) var homeArea: RoamingArea? {
        didSet { defaults.set(try? JSONEncoder().encode(homeArea), forKey: Self.homeKey) }
    }

    private var promptedStay: PromptedStay? {
        didSet { defaults.set(try? JSONEncoder().encode(promptedStay), forKey: Self.stayKey) }
    }

    private(set) var suggestion: Suggestion?

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        isEnabled = defaults.bool(forKey: Self.enabledKey)
        homeArea = defaults.data(forKey: Self.homeKey).flatMap { try? JSONDecoder().decode(RoamingArea.self, from: $0) }
        if let data = defaults.data(forKey: Self.stayKey) {
            let decoder = JSONDecoder()
            promptedStay = try? decoder.decode(PromptedStay.self, from: data)
            if promptedStay == nil, let oldArea = try? decoder.decode(RoamingArea.self, from: data) {
                // Earlier versions didn't record prompt time or whether a source was tried.
                promptedStay = PromptedStay(area: oldArea, firstPromptAt: .now, reminderShown: true)
            }
        }
    }

    static func homeOptions(sources: [AnalyzerSource]) -> [RoamingArea] {
        var byID: [String: RoamingArea] = [:]
        for source in sources {
            for area in source.serviceAreas ?? [] {
                if let region = statewideArea(area, source: source), byID[region.id] == nil {
                    byID[region.id] = region
                }
                for metro in area.metros ?? [] {
                    let id = "\(area.country):\(metro.id)"
                    let name = [metro.name, area.subdivisionName ?? area.country].joined(separator: ", ")
                    guard byID[id] == nil else { continue }
                    byID[id] = RoamingArea(id: id, name: name, center: metro.center ?? [], radiusMeters: 45_000)
                }
            }
        }
        return byID.values.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    func setHome(_ area: RoamingArea) {
        homeArea = area
        promptedStay = nil
        suggestion = nil
    }

    func setApproximateHome(from fix: CLLocation) -> Bool {
        guard (0...25_000).contains(fix.horizontalAccuracy) else { return false }
        let center = [fix.coordinate.latitude, fix.coordinate.longitude].map { ($0 * 10).rounded() / 10 }
        guard let area = RoamingArea(id: "current-location", name: String(localized: "Approximate location"),
                                     center: center, radiusMeters: 55_000 + fix.horizontalAccuracy) else { return false }
        setHome(area)
        return true
    }

    func dismissSuggestion() {
        suggestion = nil
    }

    func didBeginVisit() {
        promptedStay?.triedSource = true
        dismissSuggestion()
    }

    func evaluate(_ location: CLLocation, homeHost: String, sources: [AnalyzerSource], canSuggest: Bool,
                  now: Date = .now) {
        guard isEnabled, let homeArea, (0...25_000).contains(location.horizontalAccuracy) else {
            suggestion = nil
            return
        }

        let rounded = CLLocation(
            latitude: (location.coordinate.latitude * 50).rounded() / 50,
            longitude: (location.coordinate.longitude * 50).rounded() / 50
        )
        let fix = CLLocation(coordinate: rounded.coordinate, altitude: 0,
                             horizontalAccuracy: location.horizontalAccuracy + rounded.distance(from: location),
                             verticalAccuracy: -1, timestamp: location.timestamp)

        if let promptedStay, homeArea.contains(fix) || promptedStay.area.isOutside(fix, margin: 25_000) {
            self.promptedStay = nil
            suggestion = nil
        }
        guard homeArea.isOutside(fix) else {
            suggestion = nil
            return
        }
        if let stay = promptedStay {
            guard stay.area.contains(fix) else {
                suggestion = nil
                return
            }
            guard canSuggest else {
                didBeginVisit()
                return
            }
            guard suggestion == nil, !stay.triedSource, !stay.reminderShown,
                  now.timeIntervalSince(stay.firstPromptAt) >= Self.reminderDelay else { return }
        }

        let normalizedHome = AnalyzerSettings.normalizedHost(homeHost).lowercased()
        let homeSource = sources.first { Self.normalizedHost(of: $0) == normalizedHome }
        let matches = sources.filter { Self.normalizedHost(of: $0) != normalizedHome }.flatMap { source in
            (source.serviceAreas ?? []).flatMap { area -> [Match] in
                var matches = (area.metros ?? []).compactMap { metro -> Match? in
                    guard let destination = RoamingArea(id: "\(area.country):\(metro.id)", name: metro.name,
                                                        center: metro.center ?? [],
                                                        radiusMeters: (metro.roaming?.radiusKm ?? 30) * 1_000),
                          destination.contains(fix) else { return nil }
                    return Match(area: destination, source: source, subdivision: area.subdivision, metroID: metro.id)
                }
                if let destination = Self.statewideArea(area, source: source), destination.contains(fix) {
                    matches.append(Match(area: destination, source: source, subdivision: area.subdivision, metroID: nil))
                }
                return matches
            }
        }
        let eligibleMatches = promptedStay.map { stay in matches.filter { $0.area.id == stay.area.id } } ?? matches
        guard let closest = eligibleMatches.min(by: { first, second in
            if (first.metroID == nil) != (second.metroID == nil) { return first.metroID != nil }
            return first.area.center.distance(from: fix) < second.area.center.distance(from: fix)
        }) else { return }

        let nearby = matches.filter {
            $0.area.id == closest.area.id || ($0.metroID == nil && $0.subdivision == closest.subdivision)
        }.filter { match in
            guard let homeSource else { return true }
            return !Self.feedsOverlap(match.source, homeSource, subdivision: match.subdivision, metroID: closest.metroID)
        }
        let ranked = nearby.map { match in
            let importsNearby = nearby.contains { other in
                Self.imports(match.source, from: other.source, subdivision: match.subdivision, metroID: closest.metroID)
            }
            let coverageCount = (match.source.serviceAreas ?? []).reduce(0) { count, area in
                count + max(1, area.metros?.count ?? 0) + (area.coversSubdivision == true ? 1 : 0)
            }
            return (match: match, importsNearby: importsNearby, coverageCount: coverageCount)
        }.sorted { first, second in
            if first.importsNearby != second.importsNearby { return !first.importsNearby }
            if (first.match.metroID == nil) != (second.match.metroID == nil) { return first.match.metroID != nil }
            if first.coverageCount != second.coverageCount { return first.coverageCount < second.coverageCount }
            return first.match.source.name.localizedStandardCompare(second.match.source.name) == .orderedAscending
        }.map(\.match)
        var candidates: [AnalyzerSource] = []
        for match in ranked where !candidates.contains(where: {
            $0.id == match.source.id ||
                Self.feedsOverlap(match.source, $0, subdivision: match.subdivision, metroID: closest.metroID)
        }) {
            candidates.append(match.source)
        }
        guard !candidates.isEmpty else { return }
        if promptedStay != nil {
            promptedStay?.reminderShown = true
        } else {
            promptedStay = PromptedStay(area: closest.area, firstPromptAt: now, triedSource: !canSuggest)
        }
        suggestion = canSuggest ? Suggestion(area: closest.area, sources: candidates) : nil
    }

    private static func normalizedHost(of source: AnalyzerSource) -> String {
        AnalyzerSettings.normalizedHost(source.host).lowercased()
    }

    private static func statewideArea(_ area: AnalyzerServiceArea, source: AnalyzerSource) -> RoamingArea? {
        guard area.coversSubdivision == true, let code = area.subdivision,
              let reference = RoamingSubdivisionBoundaries.referenceCenter(for: code) else { return nil }
        let center = source.locationCoordinate.map { [$0.latitude, $0.longitude] } ?? reference
        return RoamingArea(id: code, name: area.subdivisionName ?? code, center: center, subdivisionCode: code)
    }

    private static func feedsOverlap(
        _ first: AnalyzerSource, _ second: AnalyzerSource, subdivision: String?, metroID: String?
    ) -> Bool {
        imports(first, from: second, subdivision: subdivision, metroID: metroID) ||
            imports(second, from: first, subdivision: subdivision, metroID: metroID)
    }

    private static func imports(
        _ source: AnalyzerSource, from upstream: AnalyzerSource, subdivision: String?, metroID: String?
    ) -> Bool {
        (source.feedImports ?? []).contains { relationship in
            relationship.sourceId == upstream.id &&
                (relationship.subdivision == nil || relationship.subdivision == subdivision) &&
                (relationship.metroID == nil || relationship.metroID == metroID)
        }
    }
}
