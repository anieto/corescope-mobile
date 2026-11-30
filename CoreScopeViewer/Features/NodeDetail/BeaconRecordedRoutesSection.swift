import MapKit
import SwiftUI

struct BeaconRecordedRoutesSection: View {
    let source: String
    let target: String
    var usesRegionSelection = true
    var onUnsupported: () -> Void = {}

    @Environment(AnalyzerSettings.self) private var settings
    @Environment(RegionFilterStore.self) private var region
    @State private var routes: [BeaconRecordedRoute]?
    @State private var selectedIndex: Int?
    @State private var showsAll = false
    @State private var showsMap = false
    @State private var loading = false
    @State private var unavailable = false
    @State private var failure: LocalizedStringKey?

    private var selectedRegion: String? { usesRegionSelection ? region.selectedRegion : nil }

    var body: some View {
        Group {
            if !unavailable && settings.beaconBackend?.serverInfo.supportsRouteSearch == true {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Recorded routes").font(.monaspace(.headline))
                    if loading {
                        ProgressView()
                    } else if let failure {
                        Text(failure).foregroundStyle(.secondary)
                    } else if let routes {
                        if routes.isEmpty {
                            Text("No recorded routes")
                                .font(.monaspace(.subheadline).weight(.semibold))
                            Text("Beacon hasn’t recorded a route between these nodes.")
                                .foregroundStyle(.secondary)
                        }
                        ForEach(routes.indices.prefix(10), id: \.self) { index in
                            BeaconRecordedRouteRow(route: routes[index]) {
                                selectedIndex = index
                                showsMap = true
                            }
                        }
                        if routes.count > 10 {
                            Button("Show all (\(routes.count))") { showsAll = true }
                        }
                    }
                }
                .instrumentCard()
            }
        }
        .task(id: [settings.sourceSession.id.uuidString, source, target, selectedRegion ?? ""]) {
            guard let backend = settings.beaconBackend, backend.serverInfo.supportsRouteSearch else { return }
            unavailable = false
            loading = true
            failure = nil
            routes = nil
            showsAll = false
            showsMap = false
            do {
                let result = try await backend.recordedRoutes(from: source, to: target, region: selectedRegion)
                try Task.checkCancellation()
                routes = result
                if result == nil {
                    unavailable = true
                    onUnsupported()
                }
            } catch BeaconAPIError.server(status: 503, code: _) {
                guard !Task.isCancelled, backend.sourceSession.isCurrent else { return }
                failure = "Beacon is busy. Try again later."
            } catch {
                guard !Task.isCancelled, backend.sourceSession.isCurrent else { return }
                failure = "Couldn’t load recorded routes."
            }
            loading = false
        }
        .sheet(isPresented: $showsAll) {
            if let routes { BeaconRecordedRoutesList(routes: routes) }
        }
        .sheet(isPresented: $showsMap) {
            if let routes, let selectedIndex, routes.indices.contains(selectedIndex) {
                BeaconRecordedRouteMap(route: routes[selectedIndex])
            }
        }
    }
}

private struct BeaconRecordedRouteRow: View {
    let route: BeaconRecordedRoute
    let select: () -> Void

    var body: some View {
        Button(action: select) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Hops: \(route.hopCount)").font(.monaspace(.subheadline))
                Text(route.hops.map(\.label).joined(separator: " → "))
                    .font(.monaspace(.subheadline))
                Text(route.lastSeen, format: .dateTime)
                    .font(.caption).foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

private struct BeaconRecordedRoutesList: View {
    let routes: [BeaconRecordedRoute]
    @Environment(\.dismiss) private var dismiss
    @State private var selectedIndex: Int?
    @State private var showsMap = false

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(spacing: 12) {
                    ForEach(routes.indices, id: \.self) { index in
                        BeaconRecordedRouteRow(route: routes[index]) {
                            selectedIndex = index
                            showsMap = true
                        }
                        .instrumentCard()
                    }
                }
                .padding()
            }
            .meshPageBackground()
            .navigationTitle("Recorded routes")
            .toolbar { Button("Done") { dismiss() } }
        }
        .sheet(isPresented: $showsMap) {
            if let selectedIndex { BeaconRecordedRouteMap(route: routes[selectedIndex]) }
        }
    }
}

private struct BeaconRecordedRouteMap: View {
    let route: BeaconRecordedRoute
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let points = route.hops.compactMap { hop -> CLLocationCoordinate2D? in
            guard let lat = hop.node?.latitude ?? hop.node?.lat, let lng = hop.node?.longitude ?? hop.node?.lng,
                  BeaconRegionReader.IATA.valid(latitude: lat, longitude: lng), lat != 0 || lng != 0 else { return nil }
            return CLLocationCoordinate2D(latitude: lat, longitude: lng)
        }
        NavigationStack {
            Map {
                if points.count > 1 {
                    MapPolyline(coordinates: points)
                        .stroke(.blue, style: StrokeStyle(lineWidth: 3, lineCap: .round, lineJoin: .round))
                }
                ForEach(points.indices, id: \.self) { index in
                    Marker("\(index + 1)", coordinate: points[index])
                }
            }
            .navigationTitle("Recorded routes")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { Button("Done") { dismiss() } }
        }
    }
}
