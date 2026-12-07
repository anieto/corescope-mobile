import CoreLocation
import SwiftUI
import UIKit

struct AnalyzerSourcePickerScreen: View {
    @Environment(MeshRoamingTravel.self) private var roamingTravel
    @Environment(AnalyzerSettings.self) private var settings
    @Environment(AnalyzerSourceRegistry.self) private var sourceRegistry
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.locale) private var locale
    @Binding var selectedHost: String
    let appliesSelectionImmediately: Bool
    let onSelection: ((String) -> Void)?
    var isRoaming = false
    var onVisitStarted: (() -> Void)?

    @State private var roamingSection = RoamingSection.browse
    @State private var query = ""
    @State private var expandedSource: SourceRowID?
    @State private var visitRequest: AnalyzerSource?
    @State private var visitError: String?
    @State private var failedVisit: AnalyzerSource?

    @State private var customHost = ""
    @State private var locationManager = MapLocationManager()
    @State private var location: CLLocationCoordinate2D?
    @State private var isLocating = false
    @State private var homeLocationManager = MapLocationManager()
    @State private var isFindingHome = false
    @State private var locationAuthorization = CLAuthorizationStatus.notDetermined
    @State private var showsHomeAreas = false
    @State private var homeQuery = ""

    private var choices: AnalyzerSourceChoices {
        AnalyzerSourceChoices(sources: sourceRegistry.sources, displayLocale: locale)
    }
    @FocusState private var isCustomHostFocused: Bool

    private struct SourceRowID: Equatable {
        let section: String
        let source: AnalyzerSource.ID
    }

    private struct ServiceRegion: Hashable {
        let countryCode: String?
        let subdivision: String?

        func countryName(in locale: Locale) -> String {
            guard let countryCode else { return String(localized: "Other") }
            return locale.localizedString(forRegionCode: countryCode) ?? countryCode
        }

        func title(in locale: Locale) -> String {
            [countryName(in: locale), subdivision].compactMap { $0 }.joined(separator: " · ")
        }
    }

    private enum RoamingSection: Hashable {
        case browse
        case suggestions
    }

    private var showsTravelSetup: Bool {
        isRoaming && roamingSection == .suggestions
    }

    private enum ScrollTarget: Hashable {
        case customAnalyzer
    }

    var body: some View {
        ScrollViewReader { proxy in
            VStack(spacing: 0) {
                if isRoaming {
                    Picker("Mesh Roaming", selection: $roamingSection) {
                        Text("Browse sources").tag(RoamingSection.browse)
                        Text("Travel suggestions").tag(RoamingSection.suggestions)
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .adaptiveContentWidth()
                }

                List {
                    if showsTravelSetup {
                        roamingPreferences
                    } else if isRoaming {
                        if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            browseIntroduction
                        }
                        regionalSections
                    } else {
                        sourceSections
                    }
                }
                .scrollContentBackground(.hidden)
                .scrollDismissesKeyboard(.interactively)
                .refreshable {
                    await sourceRegistry.refresh()
                }
            }
            .modifier(AnalyzerRegionalSearch(enabled: isRoaming && !showsTravelSetup, query: $query))
            .disabled(visitRequest != nil)
            .overlay {
                if visitRequest != nil {
                    ProgressView("Checking analyzer…")
                        .padding()
                        .instrumentCard()
                }
            }
            .alert("Mesh Roaming", isPresented: Binding(
                get: { visitError != nil }, set: { if !$0 { visitError = nil } }
            )) {
                if let failedVisit {
                    Button("Retry") { visitRequest = failedVisit }
                }
                Button("Close", role: .cancel) {}
            } message: {
                Text(visitError ?? "")
            }
            .sheet(isPresented: $showsHomeAreas) {
                NavigationStack {
                    let areas = MeshRoamingTravel.homeOptions(sources: sourceRegistry.sources).filter {
                        homeQuery.isEmpty || $0.name.localizedStandardContains(homeQuery)
                    }
                    List {
                        Section {
                            if areas.isEmpty {
                                Text("No matching home areas")
                                    .foregroundStyle(.secondary)
                            }
                            ForEach(areas, id: \.id) { area in
                                Button(area.name) {
                                    roamingTravel.setHome(area)
                                    showsHomeAreas = false
                                }
                            }
                        } header: {
                            Text("This list comes from the community analyzer directory. If your town isn’t listed, go back and choose Use my approximate location.")
                                .font(.footnote)
                                .textCase(nil)
                        }
                        .instrumentListRows(colorScheme: colorScheme)
                    }
                    .meshPageBackground()
                    .navigationTitle("Choose home area")
                    .searchable(text: $homeQuery, placement: .navigationBarDrawer(displayMode: .always))
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel") { showsHomeAreas = false }
                        }
                    }
                }
            }
            .task(id: visitRequest) {
                guard let visitRequest else { return }
                await startVisit(to: visitRequest)
            }
            .onChange(of: isCustomHostFocused) { _, isFocused in
                guard isFocused else { return }
                Task { @MainActor in
                    // Wait for the keyboard-adjusted viewport before bringing
                    // the field's action row above the floating app dock.
                    try? await Task.sleep(for: .milliseconds(250))
                    guard isCustomHostFocused else { return }
                    withAnimation(.easeOut(duration: 0.25)) {
                        proxy.scrollTo(ScrollTarget.customAnalyzer, anchor: .center)
                    }
                }
            }
            .adaptiveContentWidth()
            .meshPageBackground()
            .navigationTitle(isRoaming ? "Mesh Roaming" : "Analyzer Source")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if !showsTravelSetup {
                    ToolbarItem(placement: .topBarTrailing) {
                        Button {
                            if location == nil {
                                sortByNearest()
                            } else {
                                location = nil
                            }
                        } label: {
                            if location == nil {
                                Label("Sort by nearest", systemImage: "location")
                            } else {
                                Label("Group by country", systemImage: "globe")
                            }
                        }
                        .disabled(isLocating || visitRequest != nil)
                    }
                }
            }
            .onAppear { refreshLocationAuthorization() }
            .onChange(of: scenePhase) {
                if scenePhase == .active { refreshLocationAuthorization() }
            }
            .onDisappear {
                locationManager.cancelRequest()
                homeLocationManager.cancelRequest()
                isFindingHome = false
                isLocating = false
                location = nil
            }
            .task {
                await sourceRegistry.refresh()
            }
        }
    }

    private var browseIntroduction: some View {
        Section {
            VStack(alignment: .leading, spacing: 4) {
                Text("Try another analyzer")
                    .font(.monaspace(.headline))
                    .accessibilityAddTraits(.isHeader)
                Text("Tap a source to try it temporarily. You can switch back to your saved analyzer anytime.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
            }
            .padding(.vertical, 4)
        }
        .instrumentListRows(colorScheme: colorScheme)
    }

    private var roamingPreferences: some View {
        Section {
            Toggle("Suggest sources when traveling", isOn: Binding(
                get: { roamingTravel.isEnabled },
                set: { enabled in
                    refreshLocationAuthorization()
                    roamingTravel.isEnabled = enabled
                }
            ))
            if roamingTravel.isEnabled {
                locationSetup
                if let home = roamingTravel.homeArea {
                    LabeledContent("Home area", value: home.name)
                } else {
                    Text("Set a home area so NodeScope can tell when you’re traveling.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
                if locationAuthorization == .authorizedAlways || locationAuthorization == .authorizedWhenInUse {
                    Button("Use my approximate location") { setHomeFromLocation() }
                        .disabled(isFindingHome)
                }
                Button(roamingTravel.homeArea == nil ? "Choose a home area" : "Change home area") {
                    homeQuery = ""
                    showsHomeAreas = true
                }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 12) {
                Text("NodeScope uses your location while the app is open and the home area you set to tell when you’re traveling. When you’re away, it can suggest a local analyzer to try temporarily. Your home area stays on this device, and NodeScope keeps your saved source, region, and filters ready for when you switch back.")
                Link("How Mesh Roaming works", destination: URL(string: "https://nodescope.app/mesh-roaming/")!)
                    .font(.subheadline)
                    .frame(minHeight: 44, alignment: .leading)
            }
        }
        .instrumentListRows(colorScheme: colorScheme)
    }

    @ViewBuilder
    private var locationSetup: some View {
        switch locationAuthorization {
        case .authorizedAlways, .authorizedWhenInUse:
            LabeledContent("Location access", value: String(localized: "Allowed"))
        case .notDetermined:
            Button("Allow location access") { requestTravelPermission() }
                .disabled(isFindingHome)
        case .denied:
            Button("Open location settings") {
                if let url = URL(string: UIApplication.openSettingsURLString) {
                    openURL(url)
                }
            }
            Text("Allow location access to receive travel suggestions. You can still browse and visit sources manually.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        case .restricted:
            Text("Location access is restricted. You can still browse and visit sources manually.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        @unknown default:
            Text("Location access is unavailable.")
                .font(.footnote)
                .foregroundStyle(.secondary)
        }
    }

    private func refreshLocationAuthorization() {
        guard isRoaming else { return }
        locationAuthorization = homeLocationManager.authorizationStatus
    }

    private func setHomeFromLocation() {
        isFindingHome = true
        homeLocationManager.requestLocationFix { fix in
            isFindingHome = false
            if !roamingTravel.setApproximateHome(from: fix) { showHomeLocationError() }
        } failure: {
            isFindingHome = false
            showHomeLocationError()
        }
    }

    private func showHomeLocationError() {
        failedVisit = nil
        visitError = String(localized: "Couldn’t establish an approximate home area. You can choose a home area instead.")
    }

    private func requestTravelPermission() {
        guard locationAuthorization == .notDetermined else { return }
        isFindingHome = true
        let finish = {
            isFindingHome = false
            refreshLocationAuthorization()
        }
        homeLocationManager.requestLocationFix { _ in finish() } failure: {
            finish()
        }
    }

    @ViewBuilder
    private var sourceSections: some View {
        if choices.customFirst {
            customSection
            requestSection
        }
        communitySections
        if !choices.customFirst {
            customSection
            requestSection
        }
    }

    @ViewBuilder
    private var regionalSections: some View {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let entries = sourceRegistry.sources.flatMap { source -> [(ServiceRegion, AnalyzerSource)] in
            let matchesSource = term.isEmpty || [source.name, source.host].contains {
                $0.localizedStandardContains(term)
            }
            let areas = source.serviceAreas ?? []
            let regions: [ServiceRegion]
            if areas.isEmpty {
                let region = ServiceRegion(countryCode: source.country, subdivision: nil)
                let matchesCountry = [region.countryName(in: locale), source.country].compactMap { $0 }
                    .contains { $0.localizedStandardContains(term) }
                regions = matchesSource || matchesCountry ? [region] : []
            } else {
                regions = areas.compactMap { area in
                    let region = ServiceRegion(
                        countryCode: area.country,
                        subdivision: area.subdivisionName ?? area.subdivision
                    )
                    let code = area.subdivision?.split(separator: "-").last.map(String.init)
                    let places = [region.countryName(in: locale), region.subdivision, area.country, area.subdivision, code]
                        .compactMap { $0 } + (area.metros ?? []).map(\.name)
                    guard matchesSource || places.contains(where: { $0.localizedStandardContains(term) }) else {
                        return nil
                    }
                    return region
                }
            }
            return Set(regions).map { ($0, source) }
        }
        if let location {
            let matchingIDs = Set(entries.map { $0.1.id })
            let sources = choices.nearest(to: location, prefersMeshTexas: false)
                .filter { matchingIDs.contains($0.id) }
            if sources.isEmpty {
                ContentUnavailableView.search(text: query)
                    .instrumentListRows(colorScheme: colorScheme)
            } else {
                communitySection(sources, title: String(localized: "Nearest to you"),
                                 redundantCountry: nil, showsCount: false, showsFooter: false)
            }
        } else {
            groupedRegionalSections(entries)
        }
    }

    @ViewBuilder
    private func groupedRegionalSections(_ entries: [(ServiceRegion, AnalyzerSource)]) -> some View {
        let groups = Dictionary(grouping: entries, by: { $0.0 })
        if groups.isEmpty {
            ContentUnavailableView.search(text: query)
                .instrumentListRows(colorScheme: colorScheme)
        }
        let userCountry = choices.userCountry
        let regions = groups.keys.sorted {
            if let userCountry, ($0.countryCode == userCountry) != ($1.countryCode == userCountry) {
                return $0.countryCode == userCountry
            }
            if ($0.countryCode == nil) != ($1.countryCode == nil) { return $0.countryCode != nil }
            let comparison = $0.countryName(in: locale).localizedStandardCompare($1.countryName(in: locale))
            if comparison != .orderedSame { return comparison == .orderedAscending }
            return ($0.subdivision ?? "").localizedStandardCompare($1.subdivision ?? "") == .orderedAscending
        }
        ForEach(regions, id: \.self) { region in
            let entries = (groups[region] ?? []).map { $0.1 }.sorted {
                $0.name.localizedStandardCompare($1.name) == .orderedAscending
            }
            communitySection(entries, title: region.title(in: locale), redundantCountry: region.countryCode,
                             showsCount: true, showsFooter: false)
        }
    }

    private func matches(_ host: String, _ other: String) -> Bool {
        AnalyzerSettings.normalizedHost(host).caseInsensitiveCompare(AnalyzerSettings.normalizedHost(other)) == .orderedSame
    }

    private func startVisit(to source: AnalyzerSource) async {
        let resolutionID = settings.sourceResolutionID
        defer { visitRequest = nil }
        do {
            try await settings.checkVisitingSource(source)
            guard !Task.isCancelled, settings.sourceResolutionID == resolutionID else { return }
            guard saveDrafts(for: source) else { return }
            roamingTravel.didBeginVisit()
            settings.beginVisit(to: source.host)
            onVisitStarted?()
            dismiss()
        } catch {
            guard !Task.isCancelled, settings.sourceResolutionID == resolutionID else { return }
            failedVisit = source
            visitError = String(localized: "Couldn't connect to \(source.name): \(error.localizedDescription)")
        }
    }

    private func returnToHome() {
        guard saveDrafts() else { return }
        settings.returnToHomeSource()
        dismiss()
    }

    private func saveDrafts(for source: AnalyzerSource? = nil) -> Bool {
        let affected = StudyDraftRegistry.shared.flushAll()
        guard affected.isEmpty else {
            failedVisit = source
            visitError = String(localized: "Unsaved work couldn't be kept. Save your studies before switching analyzers.")
            return false
        }
        return true
    }

    @ViewBuilder
    private var communitySections: some View {
        if let location {
            communitySection(choices.nearest(to: location), title: String(localized: "Nearest to you"),
                             redundantCountry: choices.userCountry, showsCount: false, showsFooter: true)
        } else {
            let sections = choices.countrySections
            ForEach(sections) { section in
                communitySection(section.sources, title: section.name ?? String(localized: "Other"),
                                 redundantCountry: section.country, showsCount: true,
                                 showsFooter: section.id == sections.last?.id)
            }
        }
    }

    private func communitySection(_ sources: [AnalyzerSource], title: String,
                                  redundantCountry: String?, showsCount: Bool, showsFooter: Bool) -> some View {
        Section {
            ForEach(sources) { source in
                let rowID = SourceRowID(section: title, source: source.id)
                VStack(alignment: .leading, spacing: 12) {
                    sourceRow(source, redundantCountry: redundantCountry, rowID: rowID)
                    if expandedSource == rowID {
                        sourceActions(source)
                    }
                }
            }
        } header: {
            if showsCount {
                Text(Self.countedHeader(title, count: sources.count, locale: locale))
                    .font(.monaspace(.footnote))
                    .accessibilityLabel(Text(verbatim: "\(title), \(Self.sourceCountLabel(sources.count, locale: locale))"))
            } else {
                Text(title).font(.monaspace(.footnote))
            }
        } footer: {
            if showsFooter {
                Text("Community sources are fetched from NodeScope’s source registry when available.")
                    .foregroundStyle(metadataColor)
            }
        }
        // Resolve the row fill from the picker so reused list backgrounds share the text's
        // appearance when UIKit reattaches them after foregrounding.
        .instrumentListRows(colorScheme: colorScheme)
    }

    private func sourceRow(_ source: AnalyzerSource, redundantCountry: String?, rowID: SourceRowID) -> some View {
        let area = Self.serviceAreaLabel(for: source, redundantCountry: redundantCountry, locale: locale)
        let displayedHost = isRoaming ? settings.host : onSelection == nil ? selectedHost : settings.homeHost
        let isSelected = matches(source.host, displayedHost)
        return Button {
            if isRoaming {
                expandedSource = expandedSource == rowID ? nil : rowID
            } else {
                select(source.host)
            }
        } label: {
            HStack(spacing: 12) {
                AnalyzerSourceLogo(source: source)

                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 6) {
                        Text(source.name)
                            .font(.monaspace(.body))
                            .foregroundStyle(Color.primary)
                        AnalyzerSourceTypeLabel(type: source.backendType, color: metadataColor)
                    }
                    if !source.displaySubtitle.isEmpty {
                        Text(source.displaySubtitle)
                            .font(.caption)
                            .italic()
                            .foregroundStyle(metadataColor)
                    }
                    if let area {
                        Text(area)
                            .font(.caption)
                            .foregroundStyle(Color.primary)
                    } else {
                        Text(source.host)
                            .font(.monaspace(.caption2))
                            .foregroundStyle(metadataColor)
                    }
                }

                Spacer()
                if isSelected {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(Color.accentColor)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .accessibilityLabel(
            source.backendType == .beacon
                ? "Use \(source.name), Beacon beta server, \(source.displaySubtitle), \(area ?? source.host)"
                : "Use \(source.name), CoreScope server, \(source.displaySubtitle), \(area ?? source.host)"
        )
        .accessibilityValue(
            isSelected ? "Selected" : ""
        )
        .buttonStyle(.plain)
        .disabled(isRoaming && isSelected)
    }

    private func sourceActions(_ source: AnalyzerSource) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            if !matches(source.host, settings.homeHost), !matches(source.host, settings.host) {
                Button("Try temporarily") { visitRequest = source }
                    .buttonStyle(.borderedProminent)
            }
            if matches(source.host, settings.homeHost), settings.visitingHost != nil {
                Button("Return to \(source.name)") { returnToHome() }
                    .buttonStyle(.borderedProminent)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    static func countedHeader(_ title: String, count: Int, locale: Locale) -> String {
        "\(title) · \(count.formatted(.number.locale(locale)))"
    }

    static func sourceCountLabel(_ count: Int, locale: Locale, bundle: Bundle = .main) -> String {
        String(localized: "\(count) sources", bundle: bundle, locale: locale)
    }

    static func serviceAreaLabel(for source: AnalyzerSource, redundantCountry: String?, locale: Locale) -> String? {
        let areas = source.serviceAreas ?? []
        let countries = Array(Set(areas.map(\.country))).sorted()
        let labels = countries.compactMap { country -> String? in
            let labels = areas.filter { $0.country == country }.compactMap { area -> String? in
                let region = area.subdivisionName ?? area.subdivision
                if let metros = area.metros, metros.count == 1, let metro = metros.first {
                    return [metro.name, region].compactMap { $0 }.joined(separator: ", ")
                }
                return region
            }
            let countryName = locale.localizedString(forRegionCode: country) ?? country
            if labels.isEmpty { return country == redundantCountry ? nil : countryName }
            let formatter = ListFormatter()
            formatter.locale = locale
            let regions = formatter.string(from: labels) ?? labels.joined(separator: ", ")
            return country == redundantCountry ? regions : "\(regions), \(countryName)"
        }
        return labels.isEmpty ? nil : labels.joined(separator: " · ")
    }

    private var customSection: some View {
        Section {
            TextField(
                text: $customHost,
                prompt: Text("analyzer.example.org").foregroundStyle(metadataColor)
            ) {
                Text("Analyzer hostname")
                    .foregroundStyle(Color.primary)
            }
            .foregroundStyle(Color.primary)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .keyboardType(.URL)
            .submitLabel(.go)
            .focused($isCustomHostFocused)
            .onSubmit {
                select(customHost)
            }

            Button {
                select(customHost)
            } label: {
                Text("Use Custom Analyzer")
                    .frame(maxWidth: .infinity)
            }
            .buttonStyle(.borderedProminent)
            .padding(.vertical, 4)
            .disabled(customHost.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            .id(ScrollTarget.customAnalyzer)
        } header: {
            Text("Custom Analyzer").font(.monaspace(.footnote))
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                Text("Enter the hostname for a compatible public analyzer. NodeScope connects directly to it.")
                if choices.customFirst {
                    Text("Ask your local mesh community for their analyzer’s address.")
                }
            }
            .foregroundStyle(metadataColor)
        }
        .instrumentListRows(colorScheme: colorScheme)
    }

    private var requestSection: some View {
        Section {
            if let communitySourceRequestURL {
                Link(destination: communitySourceRequestURL) {
                    Label("Request a Community Source", systemImage: "envelope")
                }
                .accessibilityHint("Opens a prefilled email to the NodeScope team")
            }
        } footer: {
            Text("Suggest a public analyzer for the community list. Please confirm that its owner or operator permits it to be listed and used in NodeScope.")
                .foregroundStyle(metadataColor)
        }
        .instrumentListRows(colorScheme: colorScheme)
    }

    private func sortByNearest() {
        guard !isLocating, location == nil else { return }
        isLocating = true
        locationManager.requestCurrentLocation {
            location = $0
            isLocating = false
        } failure: {
            isLocating = false
            if isRoaming {
                failedVisit = nil
                visitError = String(localized: "Location is unavailable. You can still search or browse by country.")
            }
        }
    }

    private var metadataColor: Color {
        if colorScheme == .dark {
            return Color(red: 0.73, green: 0.82, blue: 0.95)
        }
        return Color(uiColor: .secondaryLabel)
    }

    private var communitySourceRequestURL: URL? {
        var components = URLComponents()
        components.scheme = "mailto"
        components.path = "betweenthieves@protonmail.com"
        components.queryItems = [
            URLQueryItem(name: "subject", value: "NodeScope community source request"),
            URLQueryItem(
                name: "body",
                value: communitySourceRequestBody
            )
        ]
        return components.url
    }

    private var communitySourceRequestBody: String {
        let country = choices.userCountryName ?? ""
        return [
            String(localized: "Hello NodeScope team,"),
            "",
            String(localized: "I’d like to request that the following community source be added."),
            "",
            String(localized: "SOURCE DETAILS"),
            String(localized: "Source name:"),
            String(localized: "Analyzer hostname or URL:"),
            String(localized: "Country: \(country)"),
            String(localized: "Home city or area:"),
            String(localized: "Short description (one line, shown under the name):"),
            String(localized: "Region code(s), if you use any (e.g. LFT):"),
            String(localized: "Cities or regions this analyzer serves, including any statewide coverage:"),
            String(localized: "Does this analyzer share or import another analyzer’s feed? If so, which sources and areas?"),
            String(localized: "Owner or operator contact:"),
            "",
            String(localized: "LOGO"),
            String(localized: "Please attach a square logo (PNG, at least 256×256), or paste a link to one."),
            String(localized: "If you don’t have one, we’ll use your analyzer’s site icon."),
            "",
            String(localized: "PERMISSION"),
            String(localized: "Do you have permission from the source owner or operator for this source to be listed and used in NodeScope?"),
            String(localized: "Answer: Yes / No / Not yet"),
            "",
            String(localized: "ADDITIONAL DETAILS"),
            "",
            String(localized: "Thank you.")
        ].joined(separator: "\r\n")
    }

    private func select(_ host: String) {
        let normalizedHost = AnalyzerSettings.normalizedHost(host)
        guard !normalizedHost.isEmpty else { return }
        selectedHost = normalizedHost
        onSelection?(normalizedHost)
        if appliesSelectionImmediately {
            dismiss()
        }
    }
}

private struct AnalyzerRegionalSearch: ViewModifier {
    let enabled: Bool
    @Binding var query: String

    func body(content: Content) -> some View {
        if enabled {
            content.searchable(text: $query, placement: .navigationBarDrawer(displayMode: .always),
                               prompt: "City, region, country, or source")
        } else {
            content
        }
    }
}

/// Which server software a listed source runs, so Beacon sources are recognizable before choosing.
private struct AnalyzerSourceTypeLabel: View {
    let type: AnalyzerSourceType
    let color: Color

    var body: some View {
        Text(type == .beacon ? "Beacon · Beta" : "CoreScope")
            .font(.caption2.weight(.semibold))
            .foregroundStyle(color)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .overlay(Capsule().strokeBorder(color.opacity(0.5)))
            .accessibilityHidden(true)
    }
}

extension AnalyzerSourceType {
    var displayName: String {
        switch self {
        case .coreScope: String(localized: "CoreScope")
        case .beacon: String(localized: "Beacon")
        }
    }
}
