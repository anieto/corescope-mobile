import Observation
import MapKit
import SwiftUI

struct LinkProfileScreen: View {
    struct NodeVisionSeed: Identifiable {
        let id = UUID()
        let origin: FieldCoordinate
        let target: FieldCoordinate
        let name: String
        let selection: ReportedRepeaterSelection
    }

    private let nodeVisionSeed: NodeVisionSeed?
    @State private var hasAppliedNodeVisionSeed = false
    @Environment(AnalyzerSettings.self) private var settings
    @Environment(AnalyzerSourceRegistry.self) private var sourceRegistry
    @Environment(ObserverRegionLookup.self) private var observerLookup
    private let opensFresh: Bool
    @Environment(RegionFilterStore.self) private var regionFilter
    @Environment(\.dismiss) private var dismiss
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    @State private var model = LinkProfileModel()
    @State private var draftSession = StudyDraftSession(kind: .linkProfile)
    @State private var catalog = FieldToolsViewModel(reference: nil)
    /// A point being chosen anew from its card or pin; otherwise a touch & hold places the first
    /// missing point, so a new profile needs no arming.
    @State private var endpointPicker: LinkProfileEndpoint?
    @Environment(\.isHingedDevice) private var isHingedDevice
    @State private var isWideLayout = false
    /// Shared with the live map: picking a style here changes both.
    @State private var mapDisplayStyle = MapDisplayStyle.persisted

    /// `planID` is the plan this tool was opened from: the suggested place to save a new study.
    /// `draft` resumes unsaved work, which stays unsaved.
    init(savedStudy: SavedStudy? = nil, planID: String? = nil, draft: ResumedDraft? = nil,
         nodeVisionSeed: NodeVisionSeed? = nil) {
        self.nodeVisionSeed = nodeVisionSeed
        opensFresh = savedStudy == nil && draft == nil
        let model = LinkProfileModel()
        model.suggestedPlanID = planID
        if let savedStudy { model.restore(savedStudy) }
        if let draft {
            model.restore(draft: draft.draft, study: draft.study, result: draft.result)
            _draftSession = State(initialValue: StudyDraftSession(kind: .linkProfile, id: draft.draft.id))
        } else {
            model.markClean()
        }
        _model = State(initialValue: model)
    }

    var body: some View {
        GeometryReader { geometry in
            Group {
                if usesDuoWorkspace {
                    DuoTwoPaneLayout {
                        LinkProfilePersistentMap(
                            model: model,
                            nodes: catalog.nodes,
                            activeEndpoint: $endpointPicker,
                            mapDisplayStyle: $mapDisplayStyle,
                            // The pane runs up under the status bar and the invisible bar, so
                            // the style button and legend start below them.
                            promptTopClearance: geometry.safeAreaInsets.top,
                            // The split widens the map pane by the system column's width, under
                            // the editor; the style button, compass and Undo bar stay clear of it.
                            trailingClearance: geometry.safeAreaInsets.trailing
                        )
                        .safeAreaPadding(.trailing)
                        .clipped()
                    } secondary: {
                        LinkProfileEditor(
                            model: model,
                            activeEndpoint: $endpointPicker,
                            // The split extends beneath the side toolbar; restore its live inset for the editor.
                            trailingPadding: 20 + geometry.safeAreaInsets.trailing,
                            usesCompactHeader: true,
                            topInset: 24
                        )
                        .background(Color(uiColor: .systemGroupedBackground))
                        .clipped()
                    }
                    // Both panes run to the top edge under the invisible bar, as the app's other
                    // Duo layouts do; the back button stays in the side column.
                    .ignoresSafeArea(.container, edges: [.top, .bottom])
                } else if geometry.size.width >= 900 {
                    // iPad: both panes run up under the transparent bar, which holds the back
                    // button and the map style menu on the tab bar's row; content starts below it.
                    HStack(spacing: 0) {
                        LinkProfilePersistentMap(
                            model: model,
                            nodes: catalog.nodes,
                            activeEndpoint: $endpointPicker,
                            mapDisplayStyle: $mapDisplayStyle,
                            showsStyleMenu: false,
                            promptTopClearance: geometry.safeAreaInsets.top
                        )
                        LinkProfileEditor(
                            model: model,
                            activeEndpoint: $endpointPicker,
                            usesCompactHeader: true,
                            topInset: geometry.safeAreaInsets.top
                        )
                        .frame(width: min(420, max(340, geometry.size.width * 0.34)))
                    }
                    .ignoresSafeArea(.container, edges: .top)
                } else {
                    LinkProfileCompactWorkspace(
                        model: model,
                        nodes: catalog.nodes,
                        activeEndpoint: $endpointPicker,
                        mapDisplayStyle: $mapDisplayStyle,
                        promptLeadingClearance: showsOverlayBackButton ? 60 : 0
                    )
                    // On a Duo the bar is shown for its back button (in the side column); the
                    // map still runs to the top edge under it.
                    .ignoresSafeArea(.container, edges: isHingedDevice ? .top : [])
                }
            }
            .onGeometryChange(for: Bool.self) { $0.size.width >= 900 } action: { isWideLayout = $0 }
        }
        .background(Color(uiColor: .systemGroupedBackground))
        // iPhone: the map runs edge to edge under a floating back button. iPad and the Duo show
        // the navigation bar so the system places its back button (the tab bar's row on iPad,
        // the side column on the Duo); the bar is otherwise invisible, with no background and
        // no title, since the editor pane carries the heading.
        .navigationTitle(usesSystemBar ? "" : "Link Profile")
        .navigationDestination(isPresented: Binding(
            get: { model.coverageSeed != nil },
            set: { if !$0 { model.coverageSeed = nil } }
        )) {
            if let seed = model.coverageSeed { EstimatedCoverageScreen(seed: seed) }
        }
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard opensFresh, !model.hasInitializedRadio else { return }
            model.initializeRadio(.current(settings: settings, registry: sourceRegistry, observers: observerLookup))
            model.markClean()
        }
        .studyDraftAutosave(draftSession, source: model, host: settings.host, region: regionFilter.selectedRegion)
        .toolbar(usesSystemBar ? .visible : .hidden, for: .navigationBar)
        .toolbarBackground(.hidden, for: .navigationBar)
        .toolbar {
            // iPad only: every Duo layout keeps the style button on the map.
            if isWideLayout && !isHingedDevice {
                ToolbarItem(placement: .topBarLeading) {
                    LinkProfileMapStyleMenu(style: $mapDisplayStyle, inToolbar: true)
                }
            }
        }
        .overlay(alignment: .topLeading) {
            LinkProfileBackButton(action: dismiss.callAsFunction)
            .padding()
            .opacity(showsOverlayBackButton ? 1 : 0)
            .allowsHitTesting(showsOverlayBackButton)
        }
        .onChange(of: mapDisplayStyle) { _, style in
            UserDefaults.standard.set(style.rawValue, forKey: MapDisplayStyle.defaultsKey)
        }
        .task {
            guard let seed = nodeVisionSeed, !hasAppliedNodeVisionSeed else { return }
            hasAppliedNodeVisionSeed = true
            model.set(CLLocationCoordinate2D(latitude: seed.origin.latitude, longitude: seed.origin.longitude),
                      for: .pointA, name: String(localized: "Your location"))
            model.set(CLLocationCoordinate2D(latitude: seed.target.latitude, longitude: seed.target.longitude),
                      for: .pointB, name: seed.name, selection: seed.selection)
            model.markClean()
        }
        .task(id: settings.sourceIsReady ? model.reportedSelectionA : nil) {
            await applyReportedDefaults(to: .pointA)
        }
        .task(id: settings.sourceIsReady ? model.reportedSelectionB : nil) {
            await applyReportedDefaults(to: .pointB)
        }
        .task(id: "\(settings.sourceSession.id)|\(regionFilter.selectedRegion ?? "")") {
            model.analyzerOrigin = StudyOrigin(host: settings.host, region: regionFilter.selectedRegion,
                                               capturedAtMilliseconds: Int64(Date().timeIntervalSince1970 * 1000))
            catalog.configure(settings: settings)
            await catalog.load(region: regionFilter.selectedRegion)
        }
    }

    private func applyReportedDefaults(to endpoint: LinkProfileEndpoint) async {
        let isA = endpoint == .pointA
        let selection = isA ? model.reportedSelectionA : model.reportedSelectionB
        if let metadata = await reportedRepeaterMetadata(for: selection, settings: settings),
           selection == (isA ? model.reportedSelectionA : model.reportedSelectionB) {
            model.applyReportedDefaults(metadata, host: settings.host, endpoint: endpoint)
        }
    }

    private var usesDuoWorkspace: Bool {
        isHingedDevice && horizontalSizeClass == .regular
    }

    /// iPad and the Duo use the system navigation bar's back button.
    /// Any Duo layout (two panes or one) and iPad; only the iPhone layout floats its own.
    private var usesSystemBar: Bool {
        isHingedDevice || isWideLayout
    }

    private var showsOverlayBackButton: Bool {
        !usesSystemBar
    }

}

/// Standard, Satellite or Hybrid, as on the live map.
/// Shared with Estimated Coverage, which lays its map out the same way.
struct LinkProfileMapStyleMenu: View {
    @Binding var style: MapDisplayStyle
    /// In the navigation bar the system draws the button's background.
    var inToolbar = false

    var body: some View {
        Menu {
            ForEach(MapDisplayStyle.allCases) { option in
                Button {
                    style = option
                } label: {
                    if style == option {
                        Label(option.title, systemImage: "checkmark")
                    } else {
                        Label(option.title, systemImage: option.systemImage)
                    }
                }
            }
        } label: {
            if inToolbar {
                Image(systemName: "map")
            } else {
                Image(systemName: "map")
                    .font(.monaspace(.title3))
                    .frame(width: 44, height: 44)
                    .background(.regularMaterial, in: Circle())
            }
        }
        .accessibilityLabel("Map style")
    }
}

struct LinkProfileBackButton: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "chevron.backward")
                .font(.monaspace(.title2).weight(.semibold))
                .frame(width: 44, height: 44)
                .background(.regularMaterial, in: Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Back")
    }
}

/// iPhone: the map fills the screen under a panel that collapses to its header (the prompt while
/// points are placed, then the verdict) and expands to the points, radio and results. Drag the
/// handle or header, or tap the handle.
private struct LinkProfileCompactWorkspace: View {
    let model: LinkProfileModel
    let nodes: [MeshNode]
    @Binding var activeEndpoint: LinkProfileEndpoint?
    @Binding var mapDisplayStyle: MapDisplayStyle
    let promptLeadingClearance: CGFloat
    @State private var isExpanded = false
    @State private var headerHeight: CGFloat = 0
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        // The panel floats over the map: the map's safe area only clears the collapsed panel, so
        // expanding it covers the map instead of moving the camera and controls.
        GeometryReader { geometry in
            ZStack(alignment: .bottom) {
                LinkProfilePersistentMap(
                    model: model,
                    nodes: nodes,
                    activeEndpoint: $activeEndpoint,
                    mapDisplayStyle: $mapDisplayStyle,
                    promptLeadingClearance: promptLeadingClearance
                )
                .safeAreaPadding(.bottom, headerHeight + 16)
                VStack(spacing: 0) {
                    VStack(spacing: 0) {
                        Button {
                            setExpanded(!isExpanded)
                        } label: {
                            Capsule()
                                .fill(.secondary.opacity(0.45))
                                .frame(width: 36, height: 5)
                                .frame(maxWidth: .infinity, minHeight: 24)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(isExpanded ? "Hide link details" : "Show link details")
                        LinkProfileHeader(model: model, activeEndpoint: $activeEndpoint)
                            .padding(.horizontal)
                        if !isExpanded && activeEndpoint == nil && model.result != nil && !model.isAnalyzing {
                            Button("Adjust antennas & radio") { setExpanded(true) }
                                .buttonStyle(.borderedProminent)
                                .tint(.blue)
                                .padding(.horizontal)
                                .padding(.top, 8)
                        }
                        Color.clear.frame(height: 14)
                    }
                    .contentShape(Rectangle())
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }
                    .gesture(
                        DragGesture(minimumDistance: 12).onEnded { value in
                            if value.translation.height < -30 { setExpanded(true) }
                            if value.translation.height > 30 { setExpanded(false) }
                        }
                    )
                    if isExpanded {
                        ScrollView {
                            LinkProfileDetails(model: model, activeEndpoint: $activeEndpoint)
                                .padding(.horizontal)
                                .padding(.bottom)
                        }
                        // Open nearly to the top, leaving the back button and a strip of map.
                        .frame(height: max(160, geometry.size.height - headerHeight - 72))
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                // Light mode: a cool grey-blue wash over the mesh, which on its own matches the
                // light map's land and water closely enough for the panel to blend in.
                .background(colorScheme == .light ? Color(red: 0.62, green: 0.70, blue: 0.82).opacity(0.25) : .clear)
                .meshPageBackground()
                .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                // A hairline edge and a soft shadow lift the panel off a light map, where the
                // subdued mesh is close to the map's own colours.
                .overlay {
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.12), lineWidth: 0.5)
                }
                .shadow(color: .black.opacity(0.28), radius: 18, y: 6)
                .padding(.horizontal, 8)
                // A gap above the tab bar so the panel reads as floating.
                .padding(.bottom, 8)
            }
        }
        // Choosing a point needs the map.
        .onChange(of: activeEndpoint) { _, endpoint in
            if endpoint != nil { setExpanded(false) }
        }
    }

    private func setExpanded(_ expanded: Bool) {
        withAnimation(.easeInOut) { isExpanded = expanded }
    }
}

/// iPad's side column and the Duo's right screen: the header stays put while the rest scrolls.
private struct LinkProfileEditor: View {
    @Bindable var model: LinkProfileModel
    @Binding var activeEndpoint: LinkProfileEndpoint?
    var trailingPadding: CGFloat = 20
    var usesCompactHeader = false
    var topInset: CGFloat = 0

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if usesCompactHeader {
                Label("Link Profile", systemImage: "point.topleft.down.to.point.bottomright.curvepath")
                    .font(.monaspace(.title2).bold())
            }
            LinkProfileHeader(model: model, activeEndpoint: $activeEndpoint)
            ScrollView {
                LinkProfileDetails(model: model, activeEndpoint: $activeEndpoint)
                    .padding(.bottom, 20)
            }
            .scrollIndicators(.hidden)
        }
        .padding(.leading, 20)
        .padding(.trailing, trailingPadding)
        .padding(.top, 20 + topInset)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .meshPageBackground()
    }
}

private struct LinkProfilePersistentMap: View {
    let model: LinkProfileModel
    let nodes: [MeshNode]
    @Binding var activeEndpoint: LinkProfileEndpoint?
    @Binding var mapDisplayStyle: MapDisplayStyle
    /// iPad puts the style menu in the navigation bar instead.
    var showsStyleMenu = true
    var promptLeadingClearance: CGFloat = 0
    var promptTopClearance: CGFloat = 0
    /// How far the map runs on under another pane at its trailing edge.
    var trailingClearance: CGFloat = 0
    @Environment(RegionFilterStore.self) private var regionFilter
    @Environment(AnalyzerSourceRegistry.self) private var analyzerSourceRegistry
    @Environment(AnalyzerSettings.self) private var settings
    // Opens on the region selected for the live map; until that is known, the known nodes.
    @State private var position: MapCameraPosition = .automatic
    @State private var hasFramedRegion = false
    /// Where the camera last settled, for laying out the route's dashes.
    @State private var settledRouteRect: MKMapRect?
    @State private var settledRouteScale: Double?

    private var routeView: LinkRouteView? {
        let rect = settledRouteRect ?? position.rect ?? endpointMapRect
        return rect.flatMap { LinkRouteView(visible: $0, viewport: mapSize, projectedScale: settledRouteScale) }
    }
    /// A tapped A or B marker, turned straight into its menu.
    @State private var selectedPin: LinkProfileEndpoint?
    @State private var menu: LinkProfileMapMenu?
    @State private var mapSize = CGSize.zero
    /// Ticks on every touch & hold the map acts on, for the haptic.
    @State private var holds = 0
    /// While a finger is held down, and when it last lifted: lifting off a pin that the hold
    /// just placed reads to MapKit as a tap on that pin, which must not open its menu.
    @State private var isHolding = false
    @State private var holdEndedAt = Date.distantPast
    @AppStorage(LinkProfileHeader.placedPointKey) private var hasPlacedPoint = false
    @Namespace private var mapScope

    var body: some View {
        MapReader { proxy in
            Map(position: $position, selection: $selectedPin, scope: mapScope) {
                // Native markers rather than SwiftUI annotations: each annotation was a view of its
                // own that caught fingers, so a pinch starting on a node never reached the map.
                // Choosing a node is handled by the map's touch & hold below.
                // A node that is an endpoint gives up its marker to the endpoint's.
                ForEach(knownNodes.filter { !occupied.contains(where: $0.coordinate.isSame) }, id: \.node.id) { known in
                    Marker(known.node.name ?? String(localized: "Known node"), systemImage: "antenna.radiowaves.left.and.right", coordinate: known.coordinate)
                        .tint(NodeScopeStyle.signal)
                }
                // Lettered in the endpoint's colour and named after the node it sits on. Tagged so a
                // tap selects them, which opens their menu; the node markers stay untappable.
                if let pointA = model.coordinateA {
                    Marker(model.nameA ?? String(localized: "Point A"), monogram: Text(verbatim: "A"), coordinate: pointA)
                        .tint(LinkProfileEndpoint.pointA.color)
                        .tag(LinkProfileEndpoint.pointA)
                }
                if let pointB = model.coordinateB {
                    Marker(model.nameB ?? String(localized: "Point B"), monogram: Text(verbatim: "B"), coordinate: pointB)
                        .tint(LinkProfileEndpoint.pointB.color)
                        .tag(LinkProfileEndpoint.pointB)
                }
                if model.result == nil, let pointA = model.coordinateA, let pointB = model.coordinateB {
                    // A thin solid line until the analysis colors it.
                    MapPolyline(coordinates: [pointA, pointB])
                        .stroke(NodeScopeStyle.signal.opacity(0.85), style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
                        .mapOverlayLevel(level: .aboveLabels)
                }
            }
            .mapStyle(mapDisplayStyle.realisticStyle)
            .overlay {
                if let result = model.result {
                    analyzedRoute(result, proxy: proxy)
                }
            }
            .mapControls {
                MapScaleView()
            }
            // The style menu, with the compass placed under it so the two never overlap.
            .overlay(alignment: .topTrailing) {
                VStack(spacing: 8) {
                    if showsStyleMenu {
                        LinkProfileMapStyleMenu(style: $mapDisplayStyle)
                    }
                    MapCompass(scope: mapScope)
                }
                .padding()
                .padding(.top, promptTopClearance)
                .padding(.trailing, trailingClearance)
            }
            // Touch & hold places a point. A UIKit recognizer running alongside MapKit's own, as a
            // SwiftUI gesture on the map can hold back its pinch and pan; taps and double-taps are
            // left to the map, so zooming never places a point.
            .gesture(LinkProfileMapLongPress { location in
                isHolding = true
                touchAndHold(at: location, proxy: proxy)
            } ended: {
                isHolding = false
                holdEndedAt = .now
            })
            .onGeometryChange(for: CGSize.self) { $0.size } action: { size in
                mapSize = size
                settledRouteScale = nil
            }
            .onChange(of: selectedPin) { _, endpoint in
                guard let endpoint else { return }
                selectedPin = nil
                guard !isHolding, holdEndedAt.distance(to: .now) > 0.5 else { return }
                guard let coordinate = model.coordinate(for: endpoint),
                      let point = proxy.convert(coordinate, to: .local) else { return }
                // At the middle of the marker's balloon, about 18 pt above its coordinate, so the
                // arrow points at the letter whichever side the popover opens on.
                menu = LinkProfileMapMenu(kind: .pin(endpoint), location: CGPoint(x: point.x, y: point.y - 18))
            }
            .popover(item: $menu, attachmentAnchor: .point(menuAnchor)) { menu in
                menuContent(menu)
                    .presentationCompactAdaptation(.popover)
            }
            .sensoryFeedback(.impact(weight: .medium), trigger: holds)
            // A few seconds to take back a placement, move, removal or reset.
            .overlay(alignment: .bottom) {
                if let undo = model.undo {
                    HStack(spacing: 12) {
                        Text(undo.message)
                        Button("Undo") {
                            activeEndpoint = nil
                            model.undoLastChange()
                        }
                        .fontWeight(.semibold)
                    }
                    .font(.subheadline)
                    .padding(.leading, 16)
                    .padding(.trailing, 12)
                    .padding(.vertical, 10)
                    .background(.regularMaterial, in: Capsule())
                    .padding(.bottom, 12)
                    .padding(.trailing, trailingClearance)
                    .transition(.opacity)
                    .task(id: undo.id) {
                        try? await Task.sleep(for: .seconds(4))
                        guard !Task.isCancelled, model.undo?.id == undo.id else { return }
                        withAnimation { model.undo = nil }
                    }
                }
            }
            .animation(.easeInOut(duration: 0.2), value: model.undo?.id)
            // Prompts and confirmation live in the header; the map only carries the legend.
            .overlay(alignment: .topLeading) {
                if model.result != nil, activeEndpoint == nil {
                    HStack(spacing: 10) {
                        ForEach(NodePlannerPathClearance.allCases, id: \.self) { clearance in
                            LinkProfileClearanceLegend(clearance: clearance)
                        }
                        LearnButton(term: .clearance)
                    }
                    .font(.caption)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(.regularMaterial, in: Capsule())
                    .padding()
                    .padding(.leading, promptLeadingClearance)
                    .padding(.top, promptTopClearance)
                }
            }
            // The route's dashes are laid out in points, so they need the scale once each move ends.
            .onMapCameraChange(frequency: .onEnd) { context in
                // Not the opening automatic view of every node: a layout that settles just after
                // the screen opens would then carry that on instead of framing the region.
                if hasFramedRegion { model.lastCamera = context.camera }
            }
            .onMapCameraChange(frequency: .continuous) { context in
                settledRouteRect = context.rect
                let screenCenter = CGPoint(x: mapSize.width / 2, y: mapSize.height / 2)
                let sampleWidth = min(100, mapSize.width / 4)
                if sampleWidth > 0, let center = proxy.convert(screenCenter, from: .local),
                   let east = proxy.convert(CGPoint(x: screenCenter.x + sampleWidth, y: screenCenter.y), from: .local) {
                    let a = MKMapPoint(center)
                    let b = MKMapPoint(east)
                    settledRouteScale = hypot(b.x - a.x, b.y - a.y) / sampleWidth
                } else {
                    settledRouteScale = nil
                }
            }
        }
        .mapScope(mapScope)
        .accessibilityLabel("Map for selecting Point A and Point B")
        // A map made for another layout (a fold, an unfold, a resize) carries on from the last
        // map's view, or shows the path; left automatic, MapKit would fit every known node.
        .onAppear {
            if let camera = model.lastCamera {
                position = .camera(camera)
                hasFramedRegion = true
            } else if fittedEndpoints != nil {
                fitEndpoints()
            }
        }
        // Once both endpoints are chosen, show the whole path.
        .onChange(of: fittedEndpoints) { _, endpoints in
            guard endpoints != nil else { return }
            fitEndpoints()
        }
        // Region centers can arrive after the screen opens; frame once, and never over endpoints.
        .task(id: "\(regionFilter.selectedRegion ?? "all")|\(regionFilter.iataCoords.count)|\(regionFilter.options.count)") {
            guard !hasFramedRegion, model.coordinateA == nil, model.coordinateB == nil,
                  let region = RegionCameraFraming.openingRegion(
                    regionFilter: regionFilter, registry: analyzerSourceRegistry, host: settings.host
                  ) else { return }
            position = .region(region)
            hasFramedRegion = true
        }
    }

    /// Draw the outline and clearance color in a single compositing pass, tied to the map camera.
    private func analyzedRoute(_ result: NodePlannerLinkAnalysis, proxy: MapProxy) -> some View {
        let strokes = LinkRouteDash.route(result: result, view: routeView).compactMap { piece -> (Path, LinkRouteDash.Piece)? in
            guard let start = proxy.convert(piece.coordinates[0], to: .local),
                  let end = proxy.convert(piece.coordinates[1], to: .local),
                  start.x.isFinite, start.y.isFinite, end.x.isFinite, end.y.isFinite else { return nil }
            var path = Path()
            path.move(to: start)
            path.addLine(to: end)
            return (path, piece)
        }
        return Canvas { context, _ in
            for (path, piece) in strokes {
                context.stroke(path, with: .color(piece.outlineColor),
                               style: StrokeStyle(lineWidth: 6, lineCap: piece.round ? .round : .butt))
            }
            for (path, piece) in strokes {
                context.stroke(path, with: .color(piece.clearance.color),
                               style: StrokeStyle(lineWidth: 4, lineCap: piece.round ? .round : .butt))
            }
        }
        .clipped()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }

    /// Both endpoints while no endpoint is being chosen; a change of this pair re-fits the map.
    private var fittedEndpoints: [Double]? {
        guard activeEndpoint == nil, let pointA = model.coordinateA, let pointB = model.coordinateB else { return nil }
        return [pointA.latitude, pointA.longitude, pointB.latitude, pointB.longitude]
    }

    /// Frames A and B with room around them, more above for the prompt, legend and pins. The map
    /// already keeps its camera inside the safe area, so the compact results panel needs nothing extra.
    private var endpointMapRect: MKMapRect? {
        guard let pointA = model.coordinateA, let pointB = model.coordinateB else { return nil }
        let a = MKMapPoint(pointA)
        let b = MKMapPoint(pointB)
        // No tighter than about 400 m across, so two close points do not zoom to street level.
        let minimum = 400 * MKMapPointsPerMeterAtLatitude((pointA.latitude + pointB.latitude) / 2)
        let width = max(abs(a.x - b.x), minimum)
        let height = max(abs(a.y - b.y), minimum)
        return MKMapRect(
            x: min(a.x, b.x) - (width - abs(a.x - b.x)) / 2 - width * 0.2,
            y: min(a.y, b.y) - (height - abs(a.y - b.y)) / 2 - height * 0.45,
            width: width * 1.4,
            height: height * 1.65
        )
    }

    private func fitEndpoints() {
        guard let rect = endpointMapRect else { return }
        settledRouteRect = nil
        settledRouteScale = nil
        hasFramedRegion = true
        withAnimation(.easeInOut) { position = .rect(rect) }
    }

    /// Where endpoint markers stand.
    private var occupied: [CLLocationCoordinate2D] {
        [model.coordinateA, model.coordinateB].compactMap { $0 }
    }

    /// The point a touch & hold places: the one being chosen anew, else the first missing one.
    private var placingEndpoint: LinkProfileEndpoint? {
        activeEndpoint ?? model.missingEndpoint
    }

    /// Places the next point where the finger is (on a known node, that node); with both placed,
    /// offers to move either one there.
    private func touchAndHold(at location: CGPoint, proxy: MapProxy) {
        let known = knownNode(at: location, proxy: proxy)
        guard let coordinate = known?.coordinate ?? proxy.convert(location, from: .local) else { return }
        holds += 1
        if let endpoint = placingEndpoint {
            place(endpoint, at: coordinate, name: known?.node.name, selection: selection(for: known?.node))
        } else {
            menu = LinkProfileMapMenu(kind: .move(coordinate: coordinate, name: known?.node.name, selection: selection(for: known?.node)), location: location)
        }
    }

    private func selection(for node: MeshNode?) -> ReportedRepeaterSelection? {
        let sourceID = settings.beaconBackend == nil ? settings.sourceSession.id : settings.sourcePresentationID
        return node.map { ReportedRepeaterSelection(publicKey: $0.publicKey, sourceID: sourceID) }
    }

    private func place(_ endpoint: LinkProfileEndpoint, at coordinate: CLLocationCoordinate2D, name: String?, selection: ReportedRepeaterSelection?) {
        model.place(coordinate, for: endpoint, name: name, selection: selection)
        activeEndpoint = nil
        hasPlacedPoint = true
    }

    /// The popover's arrow points at the finger, or at the tapped marker.
    private var menuAnchor: UnitPoint {
        guard let menu, mapSize.width > 0, mapSize.height > 0 else { return .center }
        return UnitPoint(x: menu.location.x / mapSize.width, y: menu.location.y / mapSize.height)
    }

    @ViewBuilder
    private func menuContent(_ menu: LinkProfileMapMenu) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            switch menu.kind {
            case let .move(coordinate, name, selection):
                menuTitle(name ?? String(localized: "Dropped pin"))
                ForEach([LinkProfileEndpoint.pointA, .pointB]) { endpoint in
                    Divider()
                    menuButton {
                        Label {
                            Text("Move \(endpoint.letter) here")
                        } icon: {
                            Image(systemName: endpoint == .pointA ? "a.circle.fill" : "b.circle.fill")
                                .foregroundStyle(endpoint.color)
                        }
                    } action: {
                        place(endpoint, at: coordinate, name: name, selection: selection)
                    }
                }
            case let .pin(endpoint):
                menuTitle("Point \(endpoint.letter) · \(model.name(for: endpoint) ?? String(localized: "Dropped pin"))")
                Divider()
                menuButton {
                    Label("Choose New Point", systemImage: "mappin.and.ellipse")
                } action: {
                    activeEndpoint = endpoint
                }
                Divider()
                menuButton {
                    Label("Estimate coverage from here", systemImage: "dot.radiowaves.left.and.right")
                } action: {
                    model.estimateCoverage(from: endpoint)
                }
                Divider()
                menuButton {
                    Label("Remove", systemImage: "trash")
                        .foregroundStyle(.red)
                } action: {
                    activeEndpoint = nil
                    model.remove(endpoint)
                }
            }
        }
        .frame(minWidth: 220, alignment: .leading)
    }

    private func menuTitle(_ title: String) -> some View {
        Text(title)
            .font(.footnote)
            .foregroundStyle(.secondary)
            .lineLimit(1)
            .padding(.horizontal, 16)
            .padding(.vertical, 10)
    }

    private func menuButton(@ViewBuilder label: () -> some View, action: @escaping () -> Void) -> some View {
        Button {
            menu = nil
            action()
        } label: {
            label()
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private var knownNodes: [(node: MeshNode, coordinate: CLLocationCoordinate2D)] {
        Array(nodes.lazy.compactMap { node in node.coordinate.map { (node, $0) } }.prefix(200))
    }

    /// The node whose marker covers `location`. A marker's balloon stands above its coordinate,
    /// so the hit area runs from a little below the point to the top of the balloon.
    private func knownNode(at location: CGPoint, proxy: MapProxy) -> (node: MeshNode, coordinate: CLLocationCoordinate2D)? {
        knownNodes
            .compactMap { known -> (known: (node: MeshNode, coordinate: CLLocationCoordinate2D), distance: CGFloat)? in
                guard let point = proxy.convert(known.coordinate, to: .local) else { return nil }
                let dx = location.x - point.x
                let dy = location.y - point.y
                guard abs(dx) <= 24, (-48...12).contains(dy) else { return nil }
                return (known, hypot(dx, dy + 20))
            }
            .min { $0.distance < $1.distance }?
            .known
    }
}

/// What a touch & hold or a tap on an endpoint marker offers, at that spot on the map.
private struct LinkProfileMapMenu: Identifiable {
    enum Kind {
        /// Both points are placed: move either one to [coordinate], the known node [name] if any.
        case move(coordinate: CLLocationCoordinate2D, name: String?, selection: ReportedRepeaterSelection?)
        case pin(LinkProfileEndpoint)
    }

    let id = UUID()
    let kind: Kind
    let location: CGPoint
}

/// A touch & hold on the map, reported where the finger is. UIKit's recognizer rather than a
/// SwiftUI gesture: it recognizes alongside MapKit's pan and pinch instead of holding them back.
struct LinkProfileMapLongPress: UIGestureRecognizerRepresentable {
    let action: (CGPoint) -> Void
    /// The finger lifted, or the hold was cancelled, after it began.
    let ended: () -> Void

    func makeCoordinator(converter: CoordinateSpaceConverter) -> Coordinator {
        Coordinator()
    }

    func makeUIGestureRecognizer(context: Context) -> UILongPressGestureRecognizer {
        let recognizer = UILongPressGestureRecognizer()
        recognizer.minimumPressDuration = 0.5
        // A slow pan is not a hold.
        recognizer.allowableMovement = 10
        recognizer.cancelsTouchesInView = false
        recognizer.delegate = context.coordinator
        return recognizer
    }

    func handleUIGestureRecognizerAction(_ recognizer: UILongPressGestureRecognizer, context: Context) {
        switch recognizer.state {
        case .began: action(context.converter.localLocation)
        case .ended, .cancelled, .failed: ended()
        default: break
        }
    }

    @MainActor
    final class Coordinator: NSObject, UIGestureRecognizerDelegate {
        func gestureRecognizer(
            _ gestureRecognizer: UIGestureRecognizer,
            shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
        ) -> Bool {
            true
        }
    }
}

/// Both endpoints as they were before a placement, move, removal or reset, for Undo.
struct LinkProfilePlacement {
    struct Point {
        let coordinate: CLLocationCoordinate2D
        let name: String?
        var selection: ReportedRepeaterSelection? = nil
    }

    let pointA: Point?
    let pointB: Point?

    func point(for endpoint: LinkProfileEndpoint) -> Point? {
        endpoint == .pointA ? pointA : pointB
    }
}

/// The last change to the endpoints, offered back for a few seconds.
struct LinkProfileUndo: Identifiable {
    let id = UUID()
    let message: LocalizedStringResource
    let before: LinkProfilePlacement
}

enum LinkProfileEndpoint: String, Identifiable {
    case pointA
    case pointB

    var id: String { rawValue }

    var title: LocalizedStringResource {
        switch self {
        case .pointA: "Point A"
        case .pointB: "Point B"
        }
    }

    var letter: String { self == .pointA ? "A" : "B" }

    /// The map's marker tints.
    var color: Color { self == .pointA ? .blue : .orange }

}

enum LinkProfileRadioPreset: String, CaseIterable, Identifiable {
    case unitedStatesNarrow
    case europeNarrow
    case europe433Narrow
    case australiaNarrow
    case newZealandNarrow
    case brazilNarrow
    case custom

    static let selectable: [Self] = [.unitedStatesNarrow, .europeNarrow, .brazilNarrow]

    static func matching(frequencyMHz: Double, powerDBm: Double, sensitivityDBm: Double) -> Self {
        allCases.first {
            $0.frequencyMHz == frequencyMHz && $0.transmitPowerDBm == powerDBm &&
                $0.receiverSensitivityDBm == sensitivityDBm
        } ?? .custom
    }

    init(planningPreset: CoverageRadioPreset) {
        switch planningPreset.id {
        case "meshcore-us-ca": self = .unitedStatesNarrow
        case "meshcore-eu-uk-narrow": self = .europeNarrow
        case "meshcore-eu-433-narrow": self = .europe433Narrow
        case "meshcore-au-narrow": self = .australiaNarrow
        case "meshcore-nz-narrow": self = .newZealandNarrow
        case "meshcore-br-narrow": self = .brazilNarrow
        default: self = .custom
        }
    }

    private var planningPreset: CoverageRadioPreset? {
        CoverageRadioPreset.presets(in: .meshCore).first { Self(planningPreset: $0) == self }
    }

    var id: String { rawValue }

    var title: LocalizedStringResource {
        switch self {
        case .unitedStatesNarrow: "US/Canada Narrow"
        case .europeNarrow: "EU/UK Narrow"
        case .europe433Narrow: "EU 433 MHz (Narrow)"
        case .australiaNarrow: "Australia (Narrow)"
        case .newZealandNarrow: "New Zealand (Narrow)"
        case .brazilNarrow: "Brazil (Narrow)"
        case .custom: "Custom"
        }
    }

    var frequencyMHz: Double? { planningPreset?.frequencyMHz }

    var transmitPowerDBm: Double? { planningPreset?.transmitPowerDbm }

    var receiverSensitivityDBm: Double? {
        switch self {
        case .unitedStatesNarrow: -128
        case .europeNarrow: -130
        default: planningPreset?.sensitivityDbm
        }
    }
}

@MainActor
@Observable
final class LinkProfileModel {
    var savedStudy: SavedStudy?
    var suggestedPlanID: String?
    /// The editor as last opened or saved (recovery drafts); differences from it are unsaved work.
    @ObservationIgnored var cleanDraftEditor: [String: String]?
    @ObservationIgnored var encodedDraftResult: (NodePlannerLinkAnalysis, Data?)?
    /// Why a reopened study's saved result isn't shown; nil when there's none or it's shown.
    var savedResultNote: LocalizedStringResource?
    var awaitsExplicitCalculation = false
    var refractionK = 4.0 / 3.0
    var sampleCount: Int?
    /// The analyzer and region this tool is working against, for a study's `origin`.
    @ObservationIgnored var analyzerOrigin: StudyOrigin?

    /// Where the endpoints came from: the saved study's source while neither endpoint has moved,
    /// otherwise the analyzer they were placed against.
    private func origin(_ inputs: SavedLinkProfile) -> StudyOrigin? {
        if let saved = savedStudy?.linkProfile, saved.pointA.latitude == inputs.pointA.latitude,
           saved.pointA.longitude == inputs.pointA.longitude, saved.pointB.latitude == inputs.pointB.latitude,
           saved.pointB.longitude == inputs.pointB.longitude {
            return savedStudy?.origin
        }
        return analyzerOrigin
    }

    func savedSnapshot() -> SavedStudy? {
        guard let latitudeA, let longitudeA, let latitudeB, let longitudeB else { return nil }
        let inputs = SavedLinkProfile(
            pointA: SavedEndpoint(name: nameA, latitude: latitudeA, longitude: longitudeA,
                antenna: SavedAntenna(heightMeters: heightA, gainDbi: gainADB, lossDb: lossADB, reportedGainSource: reportedGainA, reportedHeightSource: reportedHeightA)),
            pointB: SavedEndpoint(name: nameB, latitude: latitudeB, longitude: longitudeB,
                antenna: SavedAntenna(heightMeters: heightB, gainDbi: gainBDB, lossDb: lossBDB, reportedGainSource: reportedGainB, reportedHeightSource: reportedHeightB)),
            frequencyMHz: frequencyMHz, transmitPowerDbm: transmitPowerDBm,
            sensitivityDbm: receiverSensitivityDBm, refractionK: refractionK, sampleCount: sampleCount)
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let study = SavedStudy(id: savedStudy?.id ?? UUID().uuidString.lowercased(),
            name: savedStudy?.name ?? String(localized: "Link Profile"), createdAtMilliseconds: savedStudy?.createdAtMilliseconds ?? now,
            updatedAtMilliseconds: now, kind: .linkProfile, linkProfile: inputs, revision: savedStudy?.revision,
            origin: origin(inputs),
            // The calculated result, when it's for exactly these inputs.
            linkProfileResult: result.flatMap { PortableLinkProfileResult.encode($0, inputs: inputs) })
        return (try? study.validate()) != nil ? study : nil
    }

    /// Assign values directly: placement helpers intentionally fetch elevation and analyze.
    func restore(_ study: SavedStudy) {
        hasInitializedRadio = true
        radioDefaultOrigin = nil
        guard (try? study.validate()) != nil, let inputs = study.linkProfile else { return }
        analysisTask?.cancel()
        elevationTaskA?.cancel()
        elevationTaskB?.cancel()
        savedStudy = study
        awaitsExplicitCalculation = true
        latitudeA = inputs.pointA.latitude
        longitudeA = inputs.pointA.longitude
        latitudeB = inputs.pointB.latitude
        longitudeB = inputs.pointB.longitude
        nameA = inputs.pointA.name
        nameB = inputs.pointB.name
        heightA = inputs.pointA.antenna.heightMeters
        reportedHeightA = inputs.pointA.antenna.reportedHeightSource
        editedHeightA = reportedHeightA == nil
        heightB = inputs.pointB.antenna.heightMeters
        reportedHeightB = inputs.pointB.antenna.reportedHeightSource
        editedHeightB = reportedHeightB == nil
        gainADB = inputs.pointA.antenna.gainDbi
        reportedGainA = inputs.pointA.antenna.reportedGainSource
        editedGainA = reportedGainA == nil
        reportedSelectionA = nil
        gainBDB = inputs.pointB.antenna.gainDbi
        reportedGainB = inputs.pointB.antenna.reportedGainSource
        editedGainB = reportedGainB == nil
        reportedSelectionB = nil
        lossADB = inputs.pointA.antenna.lossDb
        lossBDB = inputs.pointB.antenna.lossDb
        frequencyMHz = inputs.frequencyMHz
        transmitPowerDBm = inputs.transmitPowerDbm
        receiverSensitivityDBm = inputs.sensitivityDbm
        refractionK = inputs.refractionK
        sampleCount = inputs.sampleCount
        radioPreset = .matching(frequencyMHz: frequencyMHz, powerDBm: transmitPowerDBm,
                                sensitivityDBm: receiverSensitivityDBm)
        // A saved result opens as it was, without fetching terrain; edits clear it and wait for Calculate.
        result = study.linkProfileResult.flatMap { try? PortableLinkProfileResult.decode($0, inputs: inputs) }
        savedResultNote = switch (result, study.resultStatus) {
        case (.some, _), (nil, .none): nil
        case (nil, .missing): "Saved result not on this device"
        case (nil, .unverified), (nil, .available): "Saved result could not be verified"
        case (nil, .unsupported): "Saved result needs another version of NodeScope"
        }
        groundElevationA = result?.terrain.samples.first?.elevationMeters
        groundElevationB = result?.terrain.samples.last?.elevationMeters
        isAnalyzing = false
        isLoadingElevationA = false
        isLoadingElevationB = false
    }

    var latitudeA: Double?
    var longitudeA: Double?
    var latitudeB: Double?
    var longitudeB: Double?
    var reportedHeightA: ReportedAntennaSource?
    private var editedHeightA = false
    var heightA = 10.0 {
        didSet {
            if oldValue != heightA {
                reportedHeightA = nil
                editedHeightA = true
            }
        }
    }
    var reportedHeightB: ReportedAntennaSource?
    private var editedHeightB = false
    var heightB = 10.0 {
        didSet {
            if oldValue != heightB {
                reportedHeightB = nil
                editedHeightB = true
            }
        }
    }
    /// The known node each endpoint was placed on; nil for a dropped pin or typed coordinates.
    var nameA: String?
    var nameB: String?
    /// Taken back by Undo; typing a coordinate withdraws it.
    var undo: LinkProfileUndo?
    /// Where the map last settled. Each layout (Duo open or closed, iPad, iPhone) has a map of its
    /// own, so a fold or unfold picks the view up here instead of opening on every node.
    @ObservationIgnored var lastCamera: MapCamera?
    var coverageSeed: LinkCoverageSeed?

    func estimateCoverage(from endpoint: LinkProfileEndpoint) {
        guard let coordinate = coordinate(for: endpoint) else { return }
        let isA = endpoint == .pointA
        coverageSeed = LinkCoverageSeed(
            point: SavedEndpoint(name: name(for: endpoint) ?? String(localized: "Point \(endpoint.letter)"),
                latitude: coordinate.latitude, longitude: coordinate.longitude,
                antenna: SavedAntenna(heightMeters: isA ? heightA : heightB,
                    gainDbi: isA ? gainADB : gainBDB, lossDb: isA ? lossADB : lossBDB, reportedGainSource: isA ? reportedGainA : reportedGainB,
                    reportedHeightSource: isA ? reportedHeightA : reportedHeightB)),
            frequencyMHz: frequencyMHz, transmitPowerDbm: transmitPowerDBm,
            sensitivityDbm: receiverSensitivityDBm, planID: coveragePlanID,
            repeaterSelection: isA ? reportedSelectionA : reportedSelectionB)
    }

    /// Coverage is saved where this Link Profile now is, or else where it was opened from.
    private var coveragePlanID: String? {
        guard let savedStudy,
              let current = CandidatePlansModel.shared.studies.first(where: { $0.id == savedStudy.id }) else { return suggestedPlanID }
        return current.planID
    }

    var radioPreset = LinkProfileRadioPreset.unitedStatesNarrow
    private var defaultRadio = LinkProfileRadioPreset.unitedStatesNarrow
    private(set) var hasInitializedRadio = false
    private(set) var radioDefaultOrigin: PlannerRadioDefault.Origin?

    func initializeRadio(_ resolution: PlannerRadioDefault) {
        guard !hasInitializedRadio else { return }
        hasInitializedRadio = true
        defaultRadio = LinkProfileRadioPreset(planningPreset: resolution.preset)
        applyRadioPreset(defaultRadio)
        radioDefaultOrigin = resolution.origin
    }

    private var defaultAntennaHeight = 6.096
    var usesDefaultEquipment: Bool {
        abs(heightA - defaultAntennaHeight) < 0.0001 && abs(heightB - defaultAntennaHeight) < 0.0001
            && frequencyMHz == defaultRadio.frequencyMHz && transmitPowerDBm == defaultRadio.transmitPowerDBm
            && gainADB == 2.15 && gainBDB == 2.15 && lossADB == 1 && lossBDB == 1
            && receiverSensitivityDBm == defaultRadio.receiverSensitivityDBm
    }
    var frequencyMHz = 910.525
    var transmitPowerDBm = 22.0
    var reportedSelectionA: ReportedRepeaterSelection?
    var reportedGainA: ReportedAntennaSource?
    private var editedGainA = false
    var gainADB = 2.15 {
        didSet {
            if oldValue != gainADB {
                reportedGainA = nil
                editedGainA = true
            }
        }
    }
    var reportedSelectionB: ReportedRepeaterSelection?
    var reportedGainB: ReportedAntennaSource?
    private var editedGainB = false
    var gainBDB = 2.15 {
        didSet {
            if oldValue != gainBDB {
                reportedGainB = nil
                editedGainB = true
            }
        }
    }
    var lossADB = 1.0
    var lossBDB = 1.0
    var receiverSensitivityDBm = -128.0
    var groundElevationA: Double?
    var groundElevationB: Double?
    var isLoadingElevationA = false
    var isLoadingElevationB = false
    var isAnalyzing = false
    var result: NodePlannerLinkAnalysis?
    var errorMessage: LocalizedStringResource?

    private let analyzer: NodePlannerLinkAnalyzer
    private let elevationProvider: any NodePlannerElevationProviding
    @ObservationIgnored private var elevationTaskA: Task<Void, Never>?
    @ObservationIgnored private var elevationTaskB: Task<Void, Never>?
    @ObservationIgnored private var analysisTask: Task<Void, Never>?

    var coordinateA: CLLocationCoordinate2D? {
        guard let latitudeA, let longitudeA else { return nil }
        return CLLocationCoordinate2D(latitude: latitudeA, longitude: longitudeA)
    }

    var coordinateB: CLLocationCoordinate2D? {
        guard let latitudeB, let longitudeB else { return nil }
        return CLLocationCoordinate2D(latitude: latitudeB, longitude: longitudeB)
    }

    func name(for endpoint: LinkProfileEndpoint) -> String? {
        endpoint == .pointA ? nameA : nameB
    }

    func coordinate(for endpoint: LinkProfileEndpoint) -> CLLocationCoordinate2D? {
        endpoint == .pointA ? coordinateA : coordinateB
    }

    /// The first point not yet placed, which a touch & hold places unless another is being chosen.
    var missingEndpoint: LinkProfileEndpoint? {
        coordinateA == nil ? .pointA : coordinateB == nil ? .pointB : nil
    }

    func groundElevation(for endpoint: LinkProfileEndpoint) -> Double? {
        endpoint == .pointA ? groundElevationA : groundElevationB
    }

    func isLoadingElevation(for endpoint: LinkProfileEndpoint) -> Bool {
        endpoint == .pointA ? isLoadingElevationA : isLoadingElevationB
    }

    init(elevationProvider: any NodePlannerElevationProviding = OpenMeteoElevationProvider()) {
        self.elevationProvider = elevationProvider
        analyzer = NodePlannerLinkAnalyzer(elevationProvider: elevationProvider)
        // A typical rooftop mast: 20 ft in imperial, 6 m in metric.
        let unit = DistanceUnit.current
        heightA = unit.usesFeet ? 6.096 : 6
        heightB = heightA
        defaultAntennaHeight = heightA
        editedHeightA = false
        editedHeightB = false
    }

    /// Any change clears the result; once both endpoints are set the link is analyzed on its own,
    /// shortly after the last change, so there is no Analyze button.
    func scheduleAnalysis(after delay: Duration = .milliseconds(600)) {
        analysisTask?.cancel()
        result = nil
        errorMessage = nil
        guard !awaitsExplicitCalculation, coordinateA != nil, coordinateB != nil else {
            isAnalyzing = false
            return
        }
        isAnalyzing = true
        analysisTask = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled else { return }
            await self?.runAnalysis()
        }
    }

    /// Try Again after a failure: analyzes at once.
    func analyze() {
        awaitsExplicitCalculation = false
        scheduleAnalysis(after: .zero)
    }

    private func runAnalysis() async {
        guard let latitudeA, let longitudeA, let latitudeB, let longitudeB else {
            isAnalyzing = false
            return
        }
        // A newer change cancels this run; only the current run may report.
        defer { if !Task.isCancelled { isAnalyzing = false } }

        do {
            let pointA = try NodePlannerCoordinate(latitude: latitudeA, longitude: longitudeA)
            let pointB = try NodePlannerCoordinate(latitude: latitudeB, longitude: longitudeB)
            let analysis = try await analyzer.analyze(
                NodePlannerLinkAnalysisRequest(
                    pointA: pointA,
                    pointB: pointB,
                    heightAMeters: heightA,
                    heightBMeters: heightB,
                    frequencyMHz: frequencyMHz,
                    refractionK: refractionK,
                    linkBudget: NodePlannerLinkBudget(
                        transmitPowerDBm: transmitPowerDBm,
                        gainADB: gainADB,
                        gainBDB: gainBDB,
                        lossADB: lossADB,
                        lossBDB: lossBDB,
                        receiverSensitivityDBm: receiverSensitivityDBm
                    ),
                    sampleCount: sampleCount
                )
            )
            guard !Task.isCancelled else { return }
            result = analysis
            groundElevationA = analysis.terrain.samples.first?.elevationMeters
            groundElevationB = analysis.terrain.samples.last?.elevationMeters
        } catch {
            guard !Task.isCancelled, !(error is CancellationError) else { return }
            switch error {
            case NodePlannerElevationError.invalidCoordinate:
                errorMessage = "Enter valid latitude and longitude values."
            case NodePlannerElevationError.unavailable:
                errorMessage = "Elevation data is unavailable. Try again when you have a connection."
            default:
                errorMessage = "The link could not be analyzed with these settings."
            }
        }
    }

    /// Places [endpoint], named after the known node it was chosen on, if any.
    func set(_ coordinate: CLLocationCoordinate2D, for endpoint: LinkProfileEndpoint, name: String? = nil, selection: ReportedRepeaterSelection? = nil) {
        switch endpoint {
        case .pointA:
            latitudeA = coordinate.latitude
            longitudeA = coordinate.longitude
            nameA = name
            reportedSelectionA = selection
        case .pointB:
            latitudeB = coordinate.latitude
            longitudeB = coordinate.longitude
            nameB = name
            reportedSelectionB = selection
        }
        scheduleElevationLookup(for: endpoint)
        scheduleAnalysis()
    }

    func clear(_ endpoint: LinkProfileEndpoint) {
        switch endpoint {
        case .pointA:
            elevationTaskA?.cancel()
            latitudeA = nil
            longitudeA = nil
            nameA = nil
            reportedSelectionA = nil
            groundElevationA = nil
            isLoadingElevationA = false
        case .pointB:
            elevationTaskB?.cancel()
            latitudeB = nil
            longitudeB = nil
            nameB = nil
            reportedSelectionB = nil
            groundElevationB = nil
            isLoadingElevationB = false
        }
        scheduleAnalysis()
    }

    /// Places or moves [endpoint] from the map, with Undo.
    func place(_ coordinate: CLLocationCoordinate2D, for endpoint: LinkProfileEndpoint, name: String?, selection: ReportedRepeaterSelection? = nil) {
        let before = placement
        let moved = self.coordinate(for: endpoint) != nil
        set(coordinate, for: endpoint, name: name, selection: selection)
        undo = LinkProfileUndo(
            message: moved ? "Point \(endpoint.letter) moved" : "Point \(endpoint.letter) placed",
            before: before
        )
    }

    func remove(_ endpoint: LinkProfileEndpoint) {
        let before = placement
        clear(endpoint)
        undo = LinkProfileUndo(message: "Point \(endpoint.letter) removed", before: before)
    }

    /// Clears both endpoints and the result, with Undo; heights and radio settings are kept.
    func startOver() {
        let before = placement
        clear(.pointA)
        clear(.pointB)
        undo = LinkProfileUndo(message: "Points cleared", before: before)
    }

    /// Puts both endpoints back as they were before the last change.
    func undoLastChange() {
        guard let undo else { return }
        for endpoint in [LinkProfileEndpoint.pointA, .pointB] {
            if let point = undo.before.point(for: endpoint) {
                set(point.coordinate, for: endpoint, name: point.name, selection: point.selection)
            } else {
                clear(endpoint)
            }
        }
        self.undo = nil
    }

    private var placement: LinkProfilePlacement {
        LinkProfilePlacement(
            pointA: coordinateA.map { LinkProfilePlacement.Point(coordinate: $0, name: nameA, selection: reportedSelectionA) },
            pointB: coordinateB.map { LinkProfilePlacement.Point(coordinate: $0, name: nameB, selection: reportedSelectionB) }
        )
    }

    /// Typed coordinates are no longer the known node they were placed on.
    func endpointCoordinatesChanged(_ endpoint: LinkProfileEndpoint) {
        undo = nil
        switch endpoint {
        case .pointA:
            nameA = nil
            reportedSelectionA = nil
        case .pointB:
            nameB = nil
            reportedSelectionB = nil
        }
        scheduleElevationLookup(for: endpoint)
        scheduleAnalysis()
    }

    func applyReportedDefaults(_ metadata: RepeaterMetadata, host: String, endpoint: LinkProfileEndpoint) {
        let isA = endpoint == .pointA
        let source = metadata.antennaSource(host: host)
        if !(isA ? editedHeightA : editedHeightB),
           source.isFromDifferentRepeater(than: isA ? reportedHeightA : reportedHeightB) {
            applyReportedHeight(metadata, host: host, endpoint: endpoint)
        }
        if !(isA ? editedGainA : editedGainB),
           source.isFromDifferentRepeater(than: isA ? reportedGainA : reportedGainB) {
            applyReportedGain(metadata, host: host, endpoint: endpoint)
        }
    }

    func applyReportedHeight(_ metadata: RepeaterMetadata?, host: String, endpoint: LinkProfileEndpoint) {
        guard let metadata, let height = metadata.applicableHeightMeters() else { return }
        let source = metadata.antennaSource(host: host)
        switch endpoint {
        case .pointA:
            heightA = height
            reportedHeightA = source
            editedHeightA = false
        case .pointB:
            heightB = height
            reportedHeightB = source
            editedHeightB = false
        }
        configurationChanged()
    }

    func applyReportedGain(_ metadata: RepeaterMetadata?, host: String, endpoint: LinkProfileEndpoint) {
        guard let metadata, let gain = metadata.applicableGainDbi else { return }
        let source = metadata.antennaSource(host: host)
        switch endpoint {
        case .pointA:
            gainADB = gain
            reportedGainA = source
            editedGainA = false
        case .pointB:
            gainBDB = gain
            reportedGainB = source
            editedGainB = false
        }
        configurationChanged()
    }

    func configurationChanged() {
        scheduleAnalysis()
    }

    func applyRadioPreset(_ preset: LinkProfileRadioPreset) {
        radioDefaultOrigin = nil
        radioPreset = preset
        if let value = preset.frequencyMHz { frequencyMHz = value }
        if let value = preset.transmitPowerDBm { transmitPowerDBm = value }
        if let value = preset.receiverSensitivityDBm { receiverSensitivityDBm = value }
        configurationChanged()
    }

    private func scheduleElevationLookup(for endpoint: LinkProfileEndpoint) {
        guard !awaitsExplicitCalculation else { return }
        let coordinate = endpoint == .pointA ? coordinateA : coordinateB
        guard let coordinate,
              let plannerCoordinate = try? NodePlannerCoordinate(
                latitude: coordinate.latitude,
                longitude: coordinate.longitude
              ) else {
            switch endpoint {
            case .pointA:
                elevationTaskA?.cancel()
                groundElevationA = nil
            case .pointB:
                elevationTaskB?.cancel()
                groundElevationB = nil
            }
            setElevationLoading(false, for: endpoint)
            return
        }

        setElevationLoading(true, for: endpoint)
        let task = Task { [weak self, elevationProvider] in
            try? await Task.sleep(for: .milliseconds(350))
            guard !Task.isCancelled else { return }
            do {
                let profile = try await elevationProvider.elevations(
                    for: [plannerCoordinate, plannerCoordinate]
                )
                guard !Task.isCancelled, let elevation = profile.samples.first?.elevationMeters else { return }
                self?.applyElevation(elevation, coordinate: coordinate, for: endpoint)
            } catch {
                guard !Task.isCancelled else { return }
                self?.setElevationLoading(false, for: endpoint)
            }
        }
        switch endpoint {
        case .pointA:
            elevationTaskA?.cancel()
            elevationTaskA = task
        case .pointB:
            elevationTaskB?.cancel()
            elevationTaskB = task
        }
    }

    private func applyElevation(
        _ elevation: Double,
        coordinate: CLLocationCoordinate2D,
        for endpoint: LinkProfileEndpoint
    ) {
        let current = endpoint == .pointA ? coordinateA : coordinateB
        guard current?.latitude == coordinate.latitude,
              current?.longitude == coordinate.longitude else { return }
        switch endpoint {
        case .pointA:
            groundElevationA = elevation
        case .pointB:
            groundElevationB = elevation
        }
        setElevationLoading(false, for: endpoint)
    }

    private func setElevationLoading(_ isLoading: Bool, for endpoint: LinkProfileEndpoint) {
        switch endpoint {
        case .pointA: isLoadingElevationA = isLoading
        case .pointB: isLoadingElevationB = isLoading
        }
    }
}

/// The always-visible line: what to do next while points are placed (a touch & hold on the map
/// places them, so the map stays clear), then analyzing, an error, or the verdict. Reset sits
/// beside it once a point is placed, so starting over never needs the panel opened.
private struct LinkProfileHeader: View {
    /// Set once a point has ever been placed; until then the prompt says where coordinates go.
    static let placedPointKey = "linkProfileHasPlacedPoint"

    @Bindable var model: LinkProfileModel
    @Binding var activeEndpoint: LinkProfileEndpoint?
    @AppStorage(DistanceUnit.defaultsKey) private var distanceUnit: DistanceUnit = .localeDefault
    @AppStorage(placedPointKey) private var hasPlacedPoint = false

    var body: some View {
        HStack(spacing: 12) {
            status
            if activeEndpoint == nil && (model.coordinateA != nil || model.coordinateB != nil) {
                Button {
                    model.startOver()
                    activeEndpoint = nil
                } label: {
                    Label("Reset", systemImage: "arrow.counterclockwise")
                }
                .buttonStyle(.borderedProminent)
                .tint(Color.blue.opacity(0.18))
                .foregroundStyle(Color.blue)
            }
        }
    }

    private var status: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let endpoint = activeEndpoint, model.coordinate(for: endpoint) != nil {
                Text("Choose New Point \(endpoint.letter)")
                    .font(.headline)
                Text("Touch & hold the map to place it.")
                    .foregroundStyle(.secondary)
                Button("Cancel") { activeEndpoint = nil }
                    .buttonStyle(.bordered)
                    .padding(.top, 4)
            } else if let next = activeEndpoint ?? model.missingEndpoint {
                Text("Place your points to analyze the link.")
                    .font(.headline)
                Text("Touch & hold the map to place Point \(next.letter).")
                    .foregroundStyle(.secondary)
                if !hasPlacedPoint {
                    Text("Placing a point sends its coordinates to Open-Meteo for elevation.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            } else if model.awaitsExplicitCalculation && model.result == nil {
                Text(model.savedResultNote ?? "Saved inputs · No calculated result").font(.headline)
                Button { model.analyze() } label: {
                    Label("Calculate", systemImage: "dot.radiowaves.left.and.right")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(NodeScopeStyle.activity)
                .foregroundStyle(.white)
            } else if let errorMessage = model.errorMessage {
                Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                    .foregroundStyle(.red)
                Button { model.analyze() } label: {
                    Label("Try Again", systemImage: "dot.radiowaves.left.and.right")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(NodeScopeStyle.activity)
                .foregroundStyle(.white)
            } else if let result = model.result, !model.isAnalyzing {
                let status = result.result.clearanceStatus
                Label {
                    Text(status.title)
                } icon: {
                    Image(systemName: status.symbol)
                        .foregroundStyle(status.pathClearance.color)
                }
                .font(.monaspace(.headline))
                Text(summary(result.result))
                    .foregroundStyle(.secondary)
                // Still waiting for Calculate, so this is the result saved with the study.
                if model.awaitsExplicitCalculation {
                    Text("Saved result · calculated \(result.calculatedAt.formatted(date: .abbreviated, time: .shortened))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Text(model.usesDefaultEquipment
                    ? String(localized: "Using default antenna and radio settings.")
                    : String(localized: "Using your antenna and radio settings."))
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                HStack(spacing: 10) {
                    ProgressView()
                    Text("Analyzing link…")
                        .font(.headline)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
    }

    private func summary(_ result: NodePlannerPathResult) -> String {
        let distance = distanceUnit.format(kilometers: result.distanceMeters / 1_000)
        guard let margin = result.linkMarginDB else { return distance }
        return String(localized: "Link margin \(margin.formatted(.number.precision(.fractionLength(1)))) dB · \(distance)")
    }
}

extension NodePlannerClearanceStatus {
    fileprivate var title: LocalizedStringResource {
        switch self {
        case .clear: "Clear terrain path"
        case .marginal: "Marginal clearance"
        case .partialObstruction: "Partially obstructed"
        case .blocked: "Blocked by terrain"
        }
    }

    fileprivate var symbol: String {
        switch self {
        case .clear: "checkmark.circle.fill"
        case .marginal: "exclamationmark.circle.fill"
        case .partialObstruction: "circle.lefthalf.filled"
        case .blocked: "xmark.octagon.fill"
        }
    }

    /// The verdict's colour, matching the path: both obstructed statuses read as obstructed.
    fileprivate var pathClearance: NodePlannerPathClearance {
        switch self {
        case .clear: .clear
        case .marginal: .marginal
        case .partialObstruction, .blocked: .obstructed
        }
    }
}

/// Everything under the header: the two points, the radio and the full result.
private struct LinkProfileDetails: View {
    @Environment(AnalyzerSettings.self) private var settings
    @Bindable var model: LinkProfileModel
    @Binding var activeEndpoint: LinkProfileEndpoint?

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            LinkProfilePointCard(model: model, endpoint: .pointA) { activeEndpoint = .pointA }
            LinkProfilePointCard(model: model, endpoint: .pointB) { activeEndpoint = .pointB }
            SavedStudyActions(kind: .linkProfile, suggestedPlanID: model.suggestedPlanID, snapshot: model.savedSnapshot) {
                model.savedStudy = $0
                model.markClean()
            }
            if settings.beaconBackend?.serverInfo.supportsRouteSearch == true,
               let a = model.reportedSelectionA, let b = model.reportedSelectionB,
               [settings.sourceSession.id, settings.sourcePresentationID].contains(a.sourceID),
               [settings.sourceSession.id, settings.sourcePresentationID].contains(b.sourceID), a.publicKey != b.publicKey {
                BeaconRecordedRoutesSection(source: a.publicKey, target: b.publicKey)
            }
            LinkProfileRadioSettings(model: model)
            if let result = model.result {
                LinkProfileResultCard(result: result)
            }
            Text("Planning estimates only: terrain does not account for buildings, foliage or interference. Placing points sends their coordinates to Open-Meteo for elevation; results are cached on this device.")
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }
}

/// One endpoint: its name (the known node, or a dropped pin), ground elevation and antenna
/// height. Tapping opens the antenna settings, moving the point, and typed coordinates.
private struct LinkProfilePointCard: View {
    @Bindable var model: LinkProfileModel
    let endpoint: LinkProfileEndpoint
    let choose: () -> Void
    @State private var isExpanded = false
    @State private var showsCoordinates = false
    @AppStorage(DistanceUnit.defaultsKey) private var distanceUnit: DistanceUnit = .localeDefault

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button {
                withAnimation(.easeInOut) { isExpanded.toggle() }
            } label: {
                HStack(spacing: 12) {
                    Text(endpoint.letter)
                        .font(.monaspace(.headline).bold())
                        .foregroundStyle(.white)
                        .frame(width: 30, height: 30)
                        .background(endpoint.color, in: Circle())
                    VStack(alignment: .leading, spacing: 2) {
                        Text(title)
                            .font(.monaspace(.headline))
                            .foregroundStyle(.primary)
                        Text(summary)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                        ReportedAntennaSourceLabel(
                            height: (endpoint == .pointA ? model.reportedHeightA : model.reportedHeightB) != nil,
                            gain: (endpoint == .pointA ? model.reportedGainA : model.reportedGainB) != nil
                        )
                    }
                    Spacer(minLength: 8)
                    Image(systemName: "chevron.down")
                        .rotationEffect(.degrees(isExpanded ? 180 : 0))
                        .foregroundStyle(.secondary)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityValue(isExpanded ? "Expanded" : "Collapsed")

            if isExpanded {
                CoverageHeightSetting(title: "Antenna height", meters: height,
                    presets: [.handheld, .vehicle, .rooftop, .mast, .tower], issue: nil)
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text("Additional antenna height")
                        Spacer()
                        Text(distanceUnit.formatHeight(meters: height.wrappedValue))
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                    }
                    Slider(value: displayedHeight, in: distanceUnit.antennaHeightRange, step: 1)
                        .accessibilityLabel("Additional antenna height")
                        .accessibilityValue(distanceUnit.formatHeight(meters: height.wrappedValue))
                }
                LabeledContent("Total height") {
                    if let ground = model.groundElevation(for: endpoint) {
                        Text(distanceUnit.formatHeight(meters: ground + height.wrappedValue))
                            .monospacedDigit()
                    } else {
                        Text("—")
                    }
                }
                CoverageAntennaSetting(gainDbi: budgetBinding(\.gainADB, \.gainBDB))
                ReportedRepeaterAntennaControl(
                    selection: endpoint == .pointA ? model.reportedSelectionA : model.reportedSelectionB
                ) { metadata, host in
                    model.applyReportedHeight(metadata, host: host, endpoint: endpoint)
                    model.applyReportedGain(metadata, host: host, endpoint: endpoint)
                }
                LinkProfileNumericSetting(title: "System loss", value: budgetBinding(\.lossADB, \.lossBDB), unit: "dB")
                ViewThatFits(in: .horizontal) {
                    HStack { actions }
                    VStack(alignment: .leading) { actions }
                }
                .buttonStyle(.borderedProminent)
                .tint(.blue)
                if hasCoordinate {
                    Button("Estimate coverage from here", systemImage: "dot.radiowaves.left.and.right") {
                        model.estimateCoverage(from: endpoint)
                    }
                    .buttonStyle(.borderedProminent)
                    .tint(.blue)
                }
                if showsCoordinates {
                    LabeledContent("Latitude") {
                        TextField("Latitude", value: latitude, format: .number.precision(.fractionLength(0...6)))
                            .multilineTextAlignment(.trailing)
                            .keyboardType(.numbersAndPunctuation)
                    }
                    LabeledContent("Longitude") {
                        TextField("Longitude", value: longitude, format: .number.precision(.fractionLength(0...6)))
                            .multilineTextAlignment(.trailing)
                            .keyboardType(.numbersAndPunctuation)
                    }
                }
            }
        }
        .padding()
        .frame(maxWidth: .infinity, alignment: .leading)
        .instrumentCard(showsShadow: false)
    }

    @ViewBuilder
    private var actions: some View {
        Button(hasCoordinate ? "Choose New Point" : "Choose on Map", systemImage: "mappin.and.ellipse", action: choose)
        Button(showsCoordinates ? "Hide Coordinates" : "Enter Coordinates", systemImage: "number") {
            showsCoordinates.toggle()
        }
    }

    private var hasCoordinate: Bool { model.coordinate(for: endpoint) != nil }

    private var title: String {
        guard hasCoordinate else { return String(localized: "Point \(endpoint.letter) not placed") }
        return model.name(for: endpoint) ?? String(localized: "Dropped pin")
    }

    private var summary: String {
        let antenna = String(localized: "Antenna \(distanceUnit.formatHeight(meters: height.wrappedValue))")
        let ground: String? = if model.isLoadingElevation(for: endpoint) {
            String(localized: "Ground elevation: Loading…")
        } else if let meters = model.groundElevation(for: endpoint) {
            String(localized: "Ground elevation: \(distanceUnit.formatHeight(meters: meters))")
        } else if hasCoordinate {
            String(localized: "Ground elevation: Unavailable")
        } else {
            nil
        }
        return [ground, antenna].compactMap { $0 }.joined(separator: " · ")
    }

    private var height: Binding<Double> {
        Binding(
            get: { endpoint == .pointA ? model.heightA : model.heightB },
            set: {
                if endpoint == .pointA { model.heightA = $0 } else { model.heightB = $0 }
                model.configurationChanged()
            }
        )
    }

    private var displayedHeight: Binding<Double> {
        Binding(
            get: { distanceUnit.displayHeight(meters: height.wrappedValue) },
            set: { height.wrappedValue = distanceUnit.meters(fromDisplayedHeight: $0) }
        )
    }

    /// Gain and loss belong to this end; editing them does not make the radio custom.
    private func budgetBinding(
        _ a: ReferenceWritableKeyPath<LinkProfileModel, Double>,
        _ b: ReferenceWritableKeyPath<LinkProfileModel, Double>
    ) -> Binding<Double> {
        let keyPath = endpoint == .pointA ? a : b
        return Binding(
            get: { model[keyPath: keyPath] },
            set: {
                model[keyPath: keyPath] = $0
                model.configurationChanged()
            }
        )
    }

    private var latitude: Binding<Double?> {
        Binding(
            get: { endpoint == .pointA ? model.latitudeA : model.latitudeB },
            set: {
                if endpoint == .pointA { model.latitudeA = $0 } else { model.latitudeB = $0 }
                model.endpointCoordinatesChanged(endpoint)
            }
        )
    }

    private var longitude: Binding<Double?> {
        Binding(
            get: { endpoint == .pointA ? model.longitudeA : model.longitudeB },
            set: {
                if endpoint == .pointA { model.longitudeA = $0 } else { model.longitudeB = $0 }
                model.endpointCoordinatesChanged(endpoint)
            }
        )
    }
}

/// Preset choices and the radio values they set. Editing a value makes the radio custom.
private struct LinkProfileRadioSettings: View {
    @Bindable var model: LinkProfileModel
    @State private var isCustomizing = false

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Radio settings")
                .font(.monaspace(.headline))
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { presets }
                VStack(alignment: .leading, spacing: 8) { presets }
            }
            if model.radioPreset != .custom && !LinkProfileRadioPreset.selectable.contains(model.radioPreset) {
                Text(model.radioPreset.title).font(.monaspace(.subheadline))
            }
            if let origin = model.radioDefaultOrigin {
                Text(origin.label).font(.caption).foregroundStyle(.secondary)
            }
            Button {
                withAnimation(.easeInOut) { isCustomizing.toggle() }
            } label: {
                HStack {
                    Text(customizeTitle)
                    Spacer()
                    Image(systemName: "chevron.down")
                        .rotationEffect(.degrees(isCustomizing ? 180 : 0))
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .foregroundStyle(.tint)
            if isCustomizing {
                LinkProfileNumericSetting(title: "Frequency", value: customBinding(\.frequencyMHz), unit: "MHz")
                LinkProfileNumericSetting(title: "Transmit power", value: customBinding(\.transmitPowerDBm), unit: "dBm")
                LinkProfileNumericSetting(title: "Receiver sensitivity", value: customBinding(\.receiverSensitivityDBm), unit: "dBm")
            }
        }
        .padding()
        .instrumentCard(showsShadow: false)
    }

    @ViewBuilder
    private var presets: some View {
        ForEach(LinkProfileRadioPreset.selectable) { preset in
            if model.radioPreset == preset {
                Button { model.applyRadioPreset(preset) } label: { Text(preset.title) }
                    .buttonStyle(.borderedProminent)
            } else {
                Button { model.applyRadioPreset(preset) } label: { Text(preset.title) }
                    .buttonStyle(.bordered)
            }
        }
    }

    private var customizeTitle: LocalizedStringResource {
        if isCustomizing { return "Hide radio values" }
        return model.radioPreset == .custom ? "Customize radio · edited" : "Customize radio"
    }

    private func customBinding(_ keyPath: ReferenceWritableKeyPath<LinkProfileModel, Double>) -> Binding<Double> {
        Binding(
            get: { model[keyPath: keyPath] },
            set: {
                model[keyPath: keyPath] = $0
                model.applyRadioPreset(.custom)
            }
        )
    }
}

private struct LinkProfileNumericSetting: View {
    let title: LocalizedStringResource
    @Binding var value: Double
    let unit: String

    var body: some View {
        LabeledContent {
            HStack(spacing: 4) {
                TextField(title, value: $value, format: .number.precision(.fractionLength(0...3)))
                    .multilineTextAlignment(.trailing)
                    .keyboardType(.numbersAndPunctuation)
                Text(unit)
                    .foregroundStyle(.secondary)
            }
        } label: {
            Text(title)
        }
    }
}

private struct LinkProfileResultCard: View {
    let result: NodePlannerLinkAnalysis
    @AppStorage(DistanceUnit.defaultsKey) private var distanceUnit: DistanceUnit = .localeDefault

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            LinkProfileTerrainCanvas(analysis: result)
            Grid(alignment: .leading, horizontalSpacing: 20, verticalSpacing: 8) {
                LinkProfileMetricRow(
                    label: "Distance",
                    value: distanceUnit.format(kilometers: result.result.distanceMeters / 1_000)
                )
                LinkProfileMetricRow(label: "Initial bearing", value: bearingText)
                LinkProfileMetricRow(
                    label: "Free-space path loss",
                    value: result.result.freeSpacePathLossDB.formatted(.number.precision(.fractionLength(1))) + " dB"
                )
                LinkProfileMetricRow(
                    label: "Diffraction loss",
                    value: result.result.peakDiffractionLossDB.formatted(.number.precision(.fractionLength(1))) + " dB"
                )
                LinkProfileMetricRow(
                    label: "Total path loss",
                    value: result.result.totalPathLossDB.formatted(.number.precision(.fractionLength(1))) + " dB"
                )
                if let receivePower = result.result.receivePowerDBm {
                    LinkProfileMetricRow(
                        label: "Predicted receive level",
                        value: receivePower.formatted(.number.precision(.fractionLength(1))) + " dBm"
                    )
                }
                if let linkMargin = result.result.linkMarginDB {
                    LinkProfileMetricRow(
                        label: "Link margin",
                        value: linkMargin.formatted(.number.precision(.fractionLength(1))) + " dB",
                        learn: .linkMargin
                    )
                }
                LinkProfileMetricRow(
                    label: "Worst Fresnel clearance",
                    value: result.result.worstClearancePercent.formatted(.number.precision(.fractionLength(0))) + "%",
                    learn: .clearance
                )
                LinkProfileMetricRow(
                    label: "Terrain source",
                    value: "Copernicus GLO-90 · Open-Meteo"
                )
                LinkProfileMetricRow(label: "Calculated", value: result.calculatedAt.formatted(date: .abbreviated, time: .shortened))
            }

            Divider()
            Text("Assumptions")
                .font(.subheadline.weight(.semibold))
            Text(assumptionsSummary)
                .font(.caption)
                .foregroundStyle(.secondary)
        }
        .padding()
        .instrumentCard(fillOpacity: 1, showsShadow: false)
        .background(Color(uiColor: .systemBackground), in: RoundedRectangle(cornerRadius: NodeScopeStyle.cornerRadius))
    }

    private var bearingText: String {
        result.bearingDegrees.formatted(.number.precision(.fractionLength(0))) + "° true"
    }

    private var assumptionsSummary: String {
        guard let budget = result.request.linkBudget else {
            return String(localized: "No complete link budget was supplied.")
        }
        return String(
            localized: "TX power \(budget.transmitPowerDBm.formatted(.number.precision(.fractionLength(1)))) dBm; antenna gains \(budget.gainADB.formatted(.number.precision(.fractionLength(1))))/\(budget.gainBDB.formatted(.number.precision(.fractionLength(1)))) dBi; system losses \(budget.lossADB.formatted(.number.precision(.fractionLength(1))))/\(budget.lossBDB.formatted(.number.precision(.fractionLength(1)))) dB; receiver sensitivity \(budget.receiverSensitivityDBm.formatted(.number.precision(.fractionLength(1)))) dBm; standard atmospheric refraction (k = 4/3)."
        )
    }
}

// This terrain-profile renderer is adapted from MeshCore One by Avi0n:
// https://github.com/Avi0n/MeshCoreOne
// Upstream commit: 9fba8e45ca14c38f4ed20e5ede157944fa1c246d
// Source: MC1/Views/Tools/LineOfSight/TerrainProfileCanvas.swift and
// MC1/Views/Tools/LineOfSight/ChartCoordinateSpace.swift
// Licensed under GNU GPL v3.0. Modified for NodeScope's analysis types,
// styling, accessibility, endpoint-only workflow, and adaptive layouts.
private struct LinkProfileTerrainCanvas: View {
    let analysis: NodePlannerLinkAnalysis
    @AppStorage(DistanceUnit.defaultsKey) private var distanceUnit: DistanceUnit = .localeDefault

    private struct Sample {
        let distanceMeters: Double
        let terrainMeters: Double
        let lineOfSightMeters: Double
        let fresnelRadiusMeters: Double

        var fresnelTop: Double { lineOfSightMeters + fresnelRadiusMeters }
        var fresnelBottom: Double { lineOfSightMeters - fresnelRadiusMeters }
        var fresnelTop60: Double { lineOfSightMeters + fresnelRadiusMeters * 0.6 }
        var fresnelBottom60: Double { lineOfSightMeters - fresnelRadiusMeters * 0.6 }
        var visibleFresnelBottom: Double { min(max(terrainMeters, fresnelBottom), fresnelTop) }
        var visibleFresnelBottom60: Double { min(max(terrainMeters, fresnelBottom60), fresnelTop60) }
        var isObstructed: Bool { terrainMeters > fresnelBottom60 }
    }

    private struct Coordinates {
        let size: CGSize
        let insets = EdgeInsets(top: 22, leading: 42, bottom: 28, trailing: 14)
        let xRange: ClosedRange<Double>
        let yRange: ClosedRange<Double>

        func point(x: Double, y: Double) -> CGPoint {
            let width = max(1, size.width - insets.leading - insets.trailing)
            let height = max(1, size.height - insets.top - insets.bottom)
            let xFraction = (x - xRange.lowerBound) / max(1, xRange.upperBound - xRange.lowerBound)
            let yFraction = (y - yRange.lowerBound) / max(1, yRange.upperBound - yRange.lowerBound)
            return CGPoint(
                x: insets.leading + width * xFraction,
                y: size.height - insets.bottom - height * yFraction
            )
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 4) {
                Text("Terrain profile")
                    .font(.subheadline.weight(.semibold))
                LearnButton(term: .fresnelZone)
            }

            Canvas { context, size in
                let coordinates = Coordinates(size: size, xRange: xRange, yRange: yRange)
                drawGrid(context: context, coordinates: coordinates)
                drawFresnel(context: context, coordinates: coordinates)
                drawTerrain(context: context, coordinates: coordinates)
                drawObstructions(context: context, coordinates: coordinates)
                drawLineOfSight(context: context, coordinates: coordinates)
                drawEndpoints(context: context, coordinates: coordinates)
            }
            .frame(height: 240)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Terrain elevation, line of sight, first Fresnel zone, and obstructed regions")
            .accessibilityValue(accessibilitySummary)

            HStack(spacing: 16) {
                LinkProfileChartLegend(color: .brown, title: "Terrain")
                LinkProfileChartLegend(color: .teal.opacity(0.55), title: "Fresnel zone")
            }
            .font(.caption)
            // The line of sight's three clearances, matching the map.
            HStack(spacing: 16) {
                ForEach(NodePlannerPathClearance.allCases, id: \.self) { clearance in
                    LinkProfileClearanceLegend(clearance: clearance)
                }
            }
            .font(.caption)
        }
    }

    private var samples: [Sample] {
        let terrain = analysis.terrain.samples
        guard let first = terrain.first, let last = terrain.last, terrain.count > 1 else { return [] }
        let totalDistance = analysis.result.distanceMeters
        let startHeight = first.elevationMeters + analysis.request.heightAMeters
        let endHeight = last.elevationMeters + analysis.request.heightBMeters
        return terrain.enumerated().map { index, point in
            let distance = analysis.sampleDistancesMeters[index]
            let distanceToEnd = max(0, totalDistance - distance)
            let fraction = totalDistance > 0 ? distance / totalDistance : 0
            let lineOfSight = startHeight + fraction * (endHeight - startHeight)
            let radius = NodePlannerRFEngine.fresnelRadius(
                frequencyMHz: analysis.request.frequencyMHz,
                distanceToAMeters: distance,
                distanceToBMeters: distanceToEnd
            )
            let terrainHeight = point.elevationMeters + NodePlannerRFEngine.earthBulge(
                distanceToAMeters: distance,
                distanceToBMeters: distanceToEnd,
                refractionK: analysis.request.refractionK
            )
            return Sample(
                distanceMeters: distance,
                terrainMeters: terrainHeight,
                lineOfSightMeters: lineOfSight,
                fresnelRadiusMeters: radius
            )
        }
    }

    private var xRange: ClosedRange<Double> {
        0...max(1, samples.last?.distanceMeters ?? 1)
    }

    private var yRange: ClosedRange<Double> {
        guard !samples.isEmpty else { return 0...100 }
        let minimum = samples.map(\.terrainMeters).min() ?? 0
        let maximum = samples.map(\.fresnelTop).max() ?? minimum + 100
        let span = max(10, maximum - minimum)
        return (minimum - span * 0.12)...(maximum + span * 0.2)
    }

    private func drawGrid(context: GraphicsContext, coordinates: Coordinates) {
        for index in 0...4 {
            let fraction = Double(index) / 4
            let y = yRange.lowerBound + (yRange.upperBound - yRange.lowerBound) * fraction
            var path = Path()
            path.move(to: coordinates.point(x: xRange.lowerBound, y: y))
            path.addLine(to: coordinates.point(x: xRange.upperBound, y: y))
            context.stroke(path, with: .color(.secondary.opacity(0.22)), style: StrokeStyle(lineWidth: 0.5, dash: [4, 4]))
            let displayElevation = distanceUnit.displayHeight(meters: y)
            context.draw(
                Text(verbatim: index == 4 ? "\(Int(displayElevation)) \(distanceUnit.heightSymbol)" : "\(Int(displayElevation))")
                    .font(.system(size: 9))
                    .foregroundStyle(.secondary),
                at: coordinates.point(x: xRange.lowerBound, y: y),
                anchor: .trailing
            )
        }
        for index in 0...4 {
            let fraction = Double(index) / 4
            let x = xRange.upperBound * fraction
            let displayDistance = distanceUnit.usesMiles ? x / 1_609.344 : x / 1_000
            let unit = distanceUnit.usesMiles ? "mi" : "km"
            let label = displayDistance.formatted(.number.precision(.fractionLength(xRange.upperBound < 10_000 ? 1 : 0)))
            context.draw(
                Text(index == 4 ? "\(label) \(unit)" : label).font(.system(size: 9)).foregroundStyle(.secondary),
                at: coordinates.point(x: x, y: yRange.lowerBound),
                anchor: .top
            )
        }
    }

    private func drawFresnel(context: GraphicsContext, coordinates: Coordinates) {
        fillBand(upper: \.fresnelTop, lower: \.visibleFresnelBottom, color: .teal.opacity(0.2), context: context, coordinates: coordinates)
        fillBand(upper: \.fresnelTop60, lower: \.visibleFresnelBottom60, color: .teal.opacity(0.42), context: context, coordinates: coordinates)
        strokeLine(value: \.fresnelTop, color: .teal.opacity(0.65), dashed: true, context: context, coordinates: coordinates)
        strokeLine(value: \.fresnelBottom, color: .teal.opacity(0.65), dashed: true, context: context, coordinates: coordinates)
    }

    private func drawTerrain(context: GraphicsContext, coordinates: Coordinates) {
        guard let first = samples.first, let last = samples.last else { return }
        var fill = Path()
        fill.move(to: coordinates.point(x: first.distanceMeters, y: yRange.lowerBound))
        for sample in samples { fill.addLine(to: coordinates.point(x: sample.distanceMeters, y: sample.terrainMeters)) }
        fill.addLine(to: coordinates.point(x: last.distanceMeters, y: yRange.lowerBound))
        fill.closeSubpath()
        context.fill(fill, with: .color(.brown.opacity(0.35)))
        strokeLine(value: \.terrainMeters, color: .brown, context: context, coordinates: coordinates)
    }

    private func drawObstructions(context: GraphicsContext, coordinates: Coordinates) {
        for sample in samples where sample.isObstructed {
            let point = coordinates.point(x: sample.distanceMeters, y: sample.terrainMeters)
            context.fill(Path(ellipseIn: CGRect(x: point.x - 2.5, y: point.y - 2.5, width: 5, height: 5)), with: .color(.red))
        }
    }

    /// Dashed and coloured by clearance, as on the map; one dash phase runs across colour changes.
    private func drawLineOfSight(context: GraphicsContext, coordinates: Coordinates) {
        let samples = samples
        guard let first = samples.first else { return }
        let origin = coordinates.point(x: first.distanceMeters, y: first.lineOfSightMeters)
        for stretch in analysis.clearanceStretches where stretch.endIndex < samples.count {
            let start = coordinates.point(x: samples[stretch.startIndex].distanceMeters, y: samples[stretch.startIndex].lineOfSightMeters)
            var path = Path()
            path.move(to: start)
            path.addLine(to: coordinates.point(x: samples[stretch.endIndex].distanceMeters, y: samples[stretch.endIndex].lineOfSightMeters))
            context.stroke(
                path,
                with: .color(stretch.clearance.color),
                style: StrokeStyle(lineWidth: 2.5, dash: [5, 3], dashPhase: hypot(start.x - origin.x, start.y - origin.y))
            )
        }
    }

    private func drawEndpoints(context: GraphicsContext, coordinates: Coordinates) {
        guard let first = samples.first, let last = samples.last else { return }
        drawEndpoint("A", sample: first, color: .blue, context: context, coordinates: coordinates)
        drawEndpoint("B", sample: last, color: .orange, context: context, coordinates: coordinates)
    }

    private func drawEndpoint(_ label: String, sample: Sample, color: Color, context: GraphicsContext, coordinates: Coordinates) {
        let ground = coordinates.point(x: sample.distanceMeters, y: sample.terrainMeters)
        let antenna = coordinates.point(x: sample.distanceMeters, y: sample.lineOfSightMeters)
        var tower = Path()
        tower.move(to: ground)
        tower.addLine(to: antenna)
        context.stroke(tower, with: .color(color), lineWidth: 2)
        context.fill(Path(ellipseIn: CGRect(x: antenna.x - 7, y: antenna.y - 7, width: 14, height: 14)), with: .color(color))
        context.draw(Text(label).font(.system(size: 8, weight: .bold)).foregroundStyle(.white), at: antenna)
    }

    private func fillBand(
        upper: KeyPath<Sample, Double>,
        lower: KeyPath<Sample, Double>,
        color: Color,
        context: GraphicsContext,
        coordinates: Coordinates
    ) {
        guard let first = samples.first else { return }
        var path = Path()
        path.move(to: coordinates.point(x: first.distanceMeters, y: first[keyPath: upper]))
        for sample in samples.dropFirst() { path.addLine(to: coordinates.point(x: sample.distanceMeters, y: sample[keyPath: upper])) }
        for sample in samples.reversed() { path.addLine(to: coordinates.point(x: sample.distanceMeters, y: sample[keyPath: lower])) }
        path.closeSubpath()
        context.fill(path, with: .color(color))
    }

    private func strokeLine(
        value: KeyPath<Sample, Double>,
        color: Color,
        lineWidth: CGFloat = 1,
        dashed: Bool = false,
        context: GraphicsContext,
        coordinates: Coordinates
    ) {
        guard let first = samples.first else { return }
        var path = Path()
        path.move(to: coordinates.point(x: first.distanceMeters, y: first[keyPath: value]))
        for sample in samples.dropFirst() { path.addLine(to: coordinates.point(x: sample.distanceMeters, y: sample[keyPath: value])) }
        context.stroke(path, with: .color(color), style: StrokeStyle(lineWidth: lineWidth, dash: dashed ? [4, 3] : []))
    }

    private var accessibilitySummary: String {
        let distance = distanceUnit.format(kilometers: analysis.result.distanceMeters / 1_000)
        let clearance = analysis.result.worstClearancePercent.formatted(.number.precision(.fractionLength(0)))
        return String(localized: "Distance \(distance). Worst Fresnel clearance \(clearance) percent.")
    }
}

private extension CLLocationCoordinate2D {
    func isSame(_ other: CLLocationCoordinate2D) -> Bool {
        latitude == other.latitude && longitude == other.longitude
    }
}

private extension NodePlannerTerrainSample {
    var mapCoordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: coordinate.latitude, longitude: coordinate.longitude)
    }
}

extension NodePlannerPathClearance {
    var color: Color {
        switch self {
        case .clear: .green
        case .marginal: .orange
        case .obstructed: .red
        }
    }

    var title: LocalizedStringResource {
        switch self {
        case .clear: "Clear"
        case .marginal: "Marginal"
        case .obstructed: "Obstructed"
        }
    }
}

/// The visible map and its scale when the camera last settled.
struct LinkRouteView {
    let visible: MKMapRect
    let mapPointsPerPoint: Double

    init?(visible: MKMapRect, viewport: CGSize, projectedScale: Double?) {
        guard visible.width.isFinite, visible.height.isFinite,
              visible.width > 0, visible.height > 0,
              viewport.width > 0, viewport.height > 0 else { return nil }
        let fallback = max(visible.width / viewport.width, visible.height / viewport.height)
        let scale = projectedScale.flatMap { $0.isFinite && $0 > 0 ? $0 : nil } ?? fallback
        guard scale.isFinite, scale > 0 else { return nil }
        self.visible = visible
        mapPointsPerPoint = scale
    }
}

/// The analyzed route's dashes, as on Android: 8 pt pills with 5 pt gaps on the 4 pt line, on
/// the map. Each dash is its own line with round ends, so the line between them is the pill
/// less the width. (Filled pill shapes were tried: MapKit simplifies small shapes, so their round
/// ends came out as hexagons.)
private enum LinkRouteDash {
    static let dash = 4.0
    static let period = 13.0
    /// Below this length on screen there's room for only a few dashes, and short stretches turn
    /// into stray dots, so the route is drawn solid instead.
    static let shortestDashed = 80.0

    struct Piece: Identifiable {
        struct ID: Hashable {
            let startLatitude: Double
            let startLongitude: Double
            let endLatitude: Double
            let endLongitude: Double
            let clearance: NodePlannerPathClearance
            let round: Bool
        }

        let coordinates: [CLLocationCoordinate2D]
        let clearance: NodePlannerPathClearance
        let round: Bool

        var outlineColor: Color {
            switch clearance {
            case .clear: Color(red: 0.05, green: 0.40, blue: 0.18)
            case .marginal: Color(red: 0.61, green: 0.30, blue: 0.04)
            case .obstructed: Color(red: 0.61, green: 0.13, blue: 0.19)
            }
        }

        var id: ID {
            ID(startLatitude: coordinates[0].latitude, startLongitude: coordinates[0].longitude,
               endLatitude: coordinates[1].latitude, endLongitude: coordinates[1].longitude,
               clearance: clearance, round: round)
        }
    }

    /// Dashes within half a screen of the view, counted from A so they stay put as the camera
    /// moves; whole stretches until the camera has settled, or while the route is short on screen. Samples are evenly spaced, so a
    /// sample's index gives its fraction of the way from A to B. A dash that spans a colour change
    /// is split there with square inner ends, its outer ends rounded by a dot of the line's width,
    /// so it reads as one pill. A stretch shorter than a gap still shows, as a dot at its middle.
    static func route(result: NodePlannerLinkAnalysis, view: LinkRouteView?) -> [Piece] {
        let samples = result.terrain.samples
        guard let first = samples.first, let last = samples.last, samples.count > 1 else { return [] }
        let a = MKMapPoint(first.mapCoordinate)
        let b = MKMapPoint(last.mapCoordinate)
        func coordinate(_ fraction: Double) -> CLLocationCoordinate2D {
            MKMapPoint(x: a.x + (b.x - a.x) * fraction, y: a.y + (b.y - a.y) * fraction).coordinate
        }
        let stretches = result.clearanceStretches.map {
            (from: Double($0.startIndex) / Double(samples.count - 1), to: Double($0.endIndex) / Double(samples.count - 1), clearance: $0.clearance)
        }
        var route: [Piece] = []
        var seen: Set<Piece.ID> = []
        func fill(_ from: Double, _ to: Double, _ clearance: NodePlannerPathClearance, round: Bool = true) {
            let piece = Piece(coordinates: [coordinate(from), coordinate(to)], clearance: clearance, round: round)
            if seen.insert(piece.id).inserted { route.append(piece) }
        }
        guard let view, let dashes = dashes(from: a, to: b, view: view) else {
            for stretch in stretches {
                fill(stretch.from, stretch.to, stretch.clearance)
            }
            return route
        }
        // A half-point round-capped line from a split dash's outer end, inward: its cap rounds the
        // end, and the rest hides inside the square-ended part.
        let dot = 0.5 * view.mapPointsPerPoint / max(hypot(b.x - a.x, b.y - a.y), .ulpOfOne)
        for (start, end) in dashes {
            let parts = stretches.filter { min(end, $0.to) > max(start, $0.from) }
            guard let firstPart = parts.first, let lastPart = parts.last else { continue }
            guard parts.count > 1 else {
                fill(start, end, firstPart.clearance)
                continue
            }
            for part in parts { fill(max(start, part.from), min(end, part.to), part.clearance, round: false) }
            fill(start, start + dot, firstPart.clearance)
            fill(end - dot, end, lastPart.clearance)
        }
        if let (start, end) = dashes.first {
            let half = (end - start) / 4
            for stretch in stretches where stretch.to > stretch.from
                && !dashes.contains(where: { min($0.1, stretch.to) > max($0.0, stretch.from) }) {
                let middle = (stretch.from + stretch.to) / 2
                fill(middle - half, middle + half, stretch.clearance)
            }
        }
        return route
    }

    /// The dashes, as fractions from A to B, where the route passes within half a screen of the
    /// view (Liang–Barsky clipping); nil when the route is too short on screen to dash.
    private static func dashes(from a: MKMapPoint, to b: MKMapPoint, view: LinkRouteView) -> [(Double, Double)]? {
        let dx = b.x - a.x
        let dy = b.y - a.y
        let length = hypot(dx, dy) / view.mapPointsPerPoint
        guard length >= shortestDashed else { return nil }
        let area = view.visible.insetBy(dx: -view.visible.width / 2, dy: -view.visible.height / 2)
        var t0 = 0.0
        var t1 = 1.0
        for (p, q) in [(-dx, a.x - area.minX), (dx, area.maxX - a.x), (-dy, a.y - area.minY), (dy, area.maxY - a.y)] {
            if p == 0 {
                if q < 0 { return [] }
                continue
            }
            let r = q / p
            if p < 0 {
                if r > t1 { return [] }
                t0 = max(t0, r)
            } else {
                if r < t0 { return [] }
                t1 = min(t1, r)
            }
        }
        let step = period / length
        let span = dash / length
        let firstIndex = Int((t0 / step).rounded(.down))
        let lastIndex = Int((t1 / step).rounded(.up))
        guard firstIndex <= lastIndex else { return [] }
        return (firstIndex...lastIndex).compactMap { index in
            let start = Double(index) * step
            return start >= 0 && start < 1 ? (start, min(start + span, 1)) : nil
        }
    }
}

/// Two rounded dashes in the clearance's colour, as on the map, then its name.
private struct LinkProfileClearanceLegend: View {
    let clearance: NodePlannerPathClearance

    var body: some View {
        Label {
            Text(clearance.title)
        } icon: {
            Canvas { context, size in
                var path = Path()
                path.move(to: CGPoint(x: size.height / 2, y: size.height / 2))
                path.addLine(to: CGPoint(x: size.width - size.height / 2, y: size.height / 2))
                context.stroke(path, with: .color(clearance.color), style: StrokeStyle(lineWidth: size.height, lineCap: .round, dash: [3, 8]))
            }
            .frame(width: 18, height: 4)
        }
    }
}

private struct LinkProfileChartLegend: View {
    let color: Color
    let title: LocalizedStringResource

    var body: some View {
        Label {
            Text(title)
        } icon: {
            Capsule()
                .fill(color)
                .frame(width: 18, height: 4)
        }
    }
}

private struct LinkProfileMetricRow: View {
    let label: LocalizedStringResource
    let value: String
    var learn: GlossaryTerm?

    var body: some View {
        GridRow {
            HStack(spacing: 4) {
                Text(label)
                    .foregroundStyle(.secondary)
                if let learn {
                    LearnButton(term: learn)
                }
            }
            Text(value)
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
    }
}

// MARK: - Recovery drafts (deliverable C)

extension LinkProfileModel: StudyDraftSource {
    var draftKind: SavedStudy.Kind { .linkProfile }

    /// Everything the editor holds, as text.
    func draftEditor() -> [String: String] {
        func text(_ value: Double?) -> String { value.map { "\($0)" } ?? "" }
        return ["latitudeA": text(latitudeA), "longitudeA": text(longitudeA), "latitudeB": text(latitudeB),
                "longitudeB": text(longitudeB), "nameA": nameA ?? "", "nameB": nameB ?? "",
                "heightA": text(heightA), "heightB": text(heightB), "gainA": text(gainADB), "gainB": text(gainBDB),
                "lossA": text(lossADB), "lossB": text(lossBDB), "frequencyMHz": text(frequencyMHz),
                "transmitPowerDbm": text(transmitPowerDBm), "sensitivityDbm": text(receiverSensitivityDBm),
                "refractionK": text(refractionK), "sampleCount": sampleCount.map(String.init) ?? "",
                "radioPreset": String(describing: radioPreset),
                "reportedGainA": reportedGainA?.draftValue ?? "", "reportedGainB": reportedGainB?.draftValue ?? "",
                "reportedHeightA": reportedHeightA?.draftValue ?? "", "reportedHeightB": reportedHeightB?.draftValue ?? ""]
    }

    /// What's open now counts as saved: on opening, and after a successful Save.
    func markClean() { cleanDraftEditor = draftEditor() }

    /// Resumes a recovery draft: its values, the saved study it edits (`study`, at the draft's revision)
    /// and, if it's for these inputs, its result. Nothing is fetched or analyzed until Calculate.
    func restore(draft: StudyDraft, study: SavedStudy?, result data: Data?) {
        hasInitializedRadio = true
        radioDefaultOrigin = nil
        let editor = draft.editor
        func number(_ key: String) -> Double? { editor[key].flatMap(Double.init) }
        func name(_ key: String) -> String? { editor[key].flatMap { $0.isEmpty ? nil : $0 } }
        analysisTask?.cancel()
        elevationTaskA?.cancel()
        elevationTaskB?.cancel()
        savedStudy = study
        suggestedPlanID = draft.planID
        awaitsExplicitCalculation = true
        latitudeA = number("latitudeA")
        longitudeA = number("longitudeA")
        latitudeB = number("latitudeB")
        longitudeB = number("longitudeB")
        nameA = name("nameA")
        nameB = name("nameB")
        heightA = number("heightA") ?? heightA
        reportedHeightA = ReportedAntennaSource.fromDraft(editor["reportedHeightA"])
        editedHeightA = reportedHeightA == nil
        heightB = number("heightB") ?? heightB
        reportedHeightB = ReportedAntennaSource.fromDraft(editor["reportedHeightB"])
        editedHeightB = reportedHeightB == nil
        gainADB = number("gainA") ?? gainADB
        gainBDB = number("gainB") ?? gainBDB
        reportedGainA = ReportedAntennaSource.fromDraft(editor["reportedGainA"])
        editedGainA = reportedGainA == nil
        reportedGainB = ReportedAntennaSource.fromDraft(editor["reportedGainB"])
        editedGainB = reportedGainB == nil
        reportedSelectionA = nil
        reportedSelectionB = nil
        lossADB = number("lossA") ?? lossADB
        lossBDB = number("lossB") ?? lossBDB
        frequencyMHz = number("frequencyMHz") ?? frequencyMHz
        transmitPowerDBm = number("transmitPowerDbm") ?? transmitPowerDBm
        receiverSensitivityDBm = number("sensitivityDbm") ?? receiverSensitivityDBm
        refractionK = number("refractionK") ?? refractionK
        sampleCount = editor["sampleCount"].flatMap(Int.init)
        radioPreset = editor["radioPreset"].flatMap(LinkProfileRadioPreset.init(rawValue:)) ?? .custom
        errorMessage = nil
        savedResultNote = nil
        isAnalyzing = false
        isLoadingElevationA = false
        isLoadingElevationB = false
        result = data.flatMap { bytes in savedSnapshot()?.linkProfile.flatMap { try? PortableLinkProfileResult.decode(bytes, inputs: $0) } }
        groundElevationA = result?.terrain.samples.first?.elevationMeters
        groundElevationB = result?.terrain.samples.last?.elevationMeters
    }

    func draftContent() -> DraftContent? {
        let editor = draftEditor()
        guard editor != cleanDraftEditor, savedStudy != nil || latitudeA != nil || latitudeB != nil else { return nil }
        var payload: Data?
        if let result {
            if let cached = encodedDraftResult, cached.0 == result { payload = cached.1 }
            else {
                payload = savedSnapshot()?.linkProfileResult
                encodedDraftResult = (result, payload)
            }
        }
        let title = savedStudy?.name ?? [nameA, nameB].compactMap { $0 }.joined(separator: " → ")
        return DraftContent(title: title.isEmpty ? String(localized: "Link Profile") : title, editor: editor,
                            planID: suggestedPlanID, savedStudyID: savedStudy?.id, savedRevision: savedStudy?.revision, result: payload)
    }
}
