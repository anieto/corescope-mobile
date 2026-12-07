import CoreLocation
import Foundation
import SwiftUI
import UIKit
import Testing
@testable import CoreScopeViewer

/// Mirrors Android's `SourceIconsTest`: only registry icon paths are accepted,
/// and every icon the registry names exists.
struct AnalyzerSourceLogoTests {
    @Test @MainActor func bundledMeshTexasArtworkDecodesWithinAppLimits() throws {
        let url = try #require(Bundle.main.url(forResource: "sources-v2", withExtension: "json"))
        let source = try #require(JSONDecoder().decode(AnalyzerSourceRegistryDocument.self,
                                                       from: Data(contentsOf: url)).sources.first { $0.id == "meshtexas" })
        for dark in [false, true] {
            let theme = dark ? "dark" : "light"
            let animated = AnalyzerSourceLogo.candidates(for: source, dark: dark, animate: true)
            let still = AnalyzerSourceLogo.candidates(for: source, dark: dark, animate: false)
            #expect(still == ["icons/meshtexas-emblem-\(theme)-v5.png", "icons/meshtexas.png"])
            #expect(animated.count == 4)
            for format in ["webp", "gif", "png"] {
                let file = try #require(Bundle.main.url(forResource: "meshtexas-emblem-\(theme)-v5",
                                                       withExtension: format, subdirectory: "icons"))
                let decoded = try #require(SourceIconLoader.decode(Data(contentsOf: file), ext: format))
                #expect(decoded.frames.count == (format == "png" ? 1 : 91))
                if format != "png" {
                    #expect(decoded.cost <= SourceIconLoader.maxAnimationBytes)
                    #expect(decoded.frames.first?.pngData() != decoded.frames[20].pngData())
                }
            }
        }
    }

    @Test @MainActor func bundledIconsRenderAndScrollInBothThemes() async throws {
        let bundledURL = try #require(Bundle.main.url(forResource: "sources-v2", withExtension: "json"))
        let source = try #require(JSONDecoder().decode(AnalyzerSourceRegistryDocument.self,
                                                       from: Data(contentsOf: bundledURL)).sources.first)
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previous = scene.keyWindow
        let window = UIWindow(windowScene: scene)
        let controller = UIHostingController(rootView: IconPreviewRows(source: source))
        window.rootViewController = controller
        window.makeKeyAndVisible()
        defer {
            window.isHidden = true
            previous?.makeKeyAndVisible()
        }

        let directory = URL.documentsDirectory
        for (style, suffix) in [(UIUserInterfaceStyle.light, "light"), (.dark, "dark")] {
            window.overrideUserInterfaceStyle = style
            try await Task.sleep(for: .milliseconds(750))
            let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
                window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)
            }
            let data = try #require(image.pngData())
            try data.write(to: directory.appendingPathComponent("source-icons-ios-\(suffix).png"))
            try await Task.sleep(for: .milliseconds(700))
        }
    }

    @Test @MainActor func themedIconsIgnoreMalformedOptionalSiblingsAndKeepTheLegacyFallback() throws {
        let json = #"{"id":"test","name":"Test","host":"test.example","subtitle":"","isDefault":false,"icon":"icons/legacy.png","iconVariants":{"light":"icons/light.png","dark":17},"iconAnimation":{"light":{"webp":"icons/light.webp?query","gif":"icons/light.gif"},"dark":{"webp":"icons/dark.webp","gif":true}}}"#
        let source = try JSONDecoder().decode(AnalyzerSource.self, from: Data(json.utf8))
        #expect(AnalyzerSourceLogo.candidates(for: source, dark: false, animate: true) ==
                ["icons/light.gif", "icons/light.png", "icons/legacy.png"])
        #expect(AnalyzerSourceLogo.candidates(for: source, dark: true, animate: true) ==
                ["icons/dark.webp", "icons/legacy.png"])
        #expect(AnalyzerSourceLogo.candidates(for: source, dark: false, animate: false) ==
                ["icons/light.png", "icons/legacy.png"])
        let cached = try JSONDecoder().decode(AnalyzerSource.self, from: JSONEncoder().encode(source))
        #expect(cached == source)
    }

    @Test @MainActor func bundledV2SurvivesUnpublishedEndpointAndLegacyCache() async throws {
        let suite = "RegistryFallback-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let legacy = Data(#"{"version":1,"sources":[{"id":"old","name":"Old","host":"old.example","subtitle":"","isDefault":true}]}"#.utf8)
        defaults.set(legacy, forKey: "cachedAnalyzerSourceRegistryTypedV2")
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [RegistryFixtureProtocol.self]
        configuration.httpAdditionalHeaders = ["X-Registry-Status": "404"]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let registry = AnalyzerSourceRegistry(defaults: defaults, session: session)
        #expect(registry.sources.first?.id == "meshtexas")
        #expect(registry.sources.first?.type == .coreScope)
        let local = AnalyzerSourceChoices(sources: registry.sources, userCountry: "US")
        let visitor = AnalyzerSourceChoices(sources: registry.sources, userCountry: "MX")
        #expect(local.onboardingHost(savedHost: nil, isOnboarded: false) == "analyzer.meshtexas.org")
        #expect(visitor.onboardingHost(savedHost: nil, isOnboarded: false) == nil)
        let original = registry.sources
        await registry.refresh()
        #expect(registry.sources == original)
        #expect(registry.lastError != nil)
    }

    @Test @MainActor func registryRefreshPersistsAndFailedRefreshRetainsLastGoodList() async throws {
        let suite = "RegistryRefresh-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [RegistryFixtureProtocol.self]
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        let registry = AnalyzerSourceRegistry(defaults: defaults, session: session)
        await registry.refresh()
        #expect(registry.lastError == nil)
        #expect(registry.sources.first?.backendType == .beacon)
        #expect(registry.sources.count == 1)
        for status in ["404", "429", "503", "legacy", "malformed"] {
            let failingConfiguration = URLSessionConfiguration.ephemeral
            failingConfiguration.protocolClasses = [RegistryFixtureProtocol.self]
            failingConfiguration.httpAdditionalHeaders = ["X-Registry-Status": status]
            let failingSession = URLSession(configuration: failingConfiguration)
            defer { failingSession.invalidateAndCancel() }
            let restored = AnalyzerSourceRegistry(defaults: defaults, session: failingSession)
            #expect(restored.sources == registry.sources)
            await restored.refresh()
            #expect(restored.lastError != nil)
            #expect(restored.sources == registry.sources)
            #expect(AnalyzerSourceRegistry(defaults: defaults).sources == registry.sources)
        }
    }

    @Test func versionTwoFiltersUnknownAndMalformedEntriesAndDefaultsMissingType() throws {
        let data = Data(#"{"version":2,"sources":[{"id":"a","type":"beacon","name":"A","host":"a.example","subtitle":"","isDefault":false},{"type":"future"},{"id":"broken","type":"beacon","name":7},{"id":"missing","name":"Missing","host":"missing.example","subtitle":"","isDefault":false}]}"#.utf8)
        let document = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: data)
        #expect(document.sources.count == 2)
        #expect(document.sources.first?.backendType == .beacon)
        #expect(document.sources.last?.id == "missing")
        #expect(document.sources.last?.backendType == .coreScope)
        let restored = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self,
                                               from: JSONEncoder().encode(document))
        #expect(restored.sources == document.sources)
    }

    @Test func legacyRegistryRemainsCoreScope() throws {
        let data = Data(#"{"version":1,"sources":[{"id":"a","name":"A","host":"a.example","subtitle":"","isDefault":true}]}"#.utf8)
        let document = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: data)
        #expect(document.sources.first?.backendType == .coreScope)
    }

    @Test func unusableRegistriesAreRejected() {
        for json in [
            #"{"version":3,"sources":[]}"#,
            #"{"version":2,"sources":[{"type":"future"}]}"#,
            #"{"version":2,"sources":[{"id":"a","type":"beacon","name":"A","host":"  ","subtitle":"","isDefault":false}]}"#
        ] {
            #expect(throws: (any Error).self) {
                try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: Data(json.utf8))
            }
        }
    }

    @Test func countrySectionsPutTheDeviceCountryFirstAndKeepFileOrder() {
        let sources = [source("br1", "BR"), source("other"), source("us1", "US"),
                       source("ca", "CA"), source("br2", "BR"), source("us2", "US")]
        let locale = Locale(identifier: "en_US")
        let local = AnalyzerSourceChoices(sources: sources, userCountry: "US", displayLocale: locale)
        #expect(!local.customFirst)
        #expect(local.countrySections.map(\.country) == ["US", "BR", "CA", nil])
        #expect(local.countrySections.map { $0.sources.map(\.id) } ==
                [["us1", "us2"], ["br1", "br2"], ["ca"], ["other"]])
        let visitor = AnalyzerSourceChoices(sources: sources, userCountry: "MX", displayLocale: locale)
        #expect(visitor.customFirst)
        #expect(visitor.countrySections.map(\.country) == ["BR", "CA", "US", nil])
    }

    @Test func nearestSortKeepsTiesAndUnlocatedEntriesInFileOrder() {
        let sources = [source("missing"), source("far", location: [0, 40]),
                       source("invalid", location: [100, 0]), source("near1", location: [0, 1]),
                       source("near2", location: [0, -1]), source("incomplete", location: [1]),
                       source("nonfinite", location: [.infinity, 0])]
        let choices = AnalyzerSourceChoices(sources: sources)
        #expect(choices.nearest(to: .init(latitude: 0, longitude: 0)).map(\.id) ==
                ["near1", "near2", "far", "missing", "invalid", "incomplete", "nonfinite"])
    }

    @Test func nearestSortPrefersMeshTexasOnlyInsideTexas() {
        let sources = [source("meshtexas", "US", location: [30.6, -96.9]),
                       source("comchan", "US", location: [30.27, -97.74]),
                       source("nearby", "US", location: [30.28, -97.74]),
                       source("arkansas", "US", location: [33.45, -94.02])]
        let choices = AnalyzerSourceChoices(sources: sources)
        #expect(choices.nearest(to: .init(latitude: 30.27, longitude: -97.74)).map(\.id) ==
                ["meshtexas", "comchan", "nearby", "arkansas"])
        let austin = CLLocationCoordinate2D(latitude: 30.27, longitude: -97.74)
        #expect(choices.nearest(to: austin, prefersMeshTexas: false).map(\.id) ==
                ["comchan", "nearby", "meshtexas", "arkansas"])
        #expect(choices.nearest(to: .init(latitude: 33.45, longitude: -94.02)).first?.id == "arkansas")
        let withoutMeshTexas = AnalyzerSourceChoices(sources: Array(sources.dropFirst()))
        #expect(withoutMeshTexas.nearest(to: .init(latitude: 30.27, longitude: -97.74)).map(\.id) ==
                ["comchan", "nearby", "arkansas"])
    }

    @Test @MainActor func travelSuggestionsRequireConfirmedCoverageAndStayQuietUntilAnotherVisit() throws {
        let suite = "RoamingSuggestions-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("CommunitySources/sources-v2.json"))
        let sources = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: data).sources
        let home = try #require(MeshRoamingTravel.homeOptions(sources: sources).first { $0.id == "US:austin" })
        func fix(_ latitude: Double, _ longitude: Double) -> CLLocation {
            CLLocation(coordinate: .init(latitude: latitude, longitude: longitude), altitude: 0,
                       horizontalAccuracy: 100, verticalAccuracy: -1, timestamp: Date())
        }
        let austin = fix(30.27, -97.74)
        let houston = fix(29.76, -95.37)
        let chicago = fix(41.88, -87.63)
        let uncertain = CLLocation(
            coordinate: chicago.coordinate, altitude: 0, horizontalAccuracy: 28_000,
            verticalAccuracy: -1, timestamp: Date()
        )
        let travel = MeshRoamingTravel(defaults: defaults)
        travel.setHome(home)

        func check(_ location: CLLocation, on store: MeshRoamingTravel, canSuggest: Bool = true,
                   host: String = AnalyzerSettings.defaultHost) {
            store.evaluate(location, homeHost: host, sources: sources, canSuggest: canSuggest)
        }

        check(chicago, on: travel)
        #expect(travel.suggestion == nil)
        travel.isEnabled = true
        check(austin, on: travel)
        #expect(travel.suggestion == nil)
        check(houston, on: travel)
        #expect(travel.suggestion == nil)
        check(uncertain, on: travel)
        #expect(travel.suggestion == nil)
        check(chicago, on: travel, host: "analyzer.comchan.net")
        #expect(travel.suggestion?.sources.map(\.id) == ["chicagoland-mesh"])
        travel.dismissSuggestion()

        let reopened = MeshRoamingTravel(defaults: defaults)
        check(chicago, on: reopened)
        #expect(reopened.suggestion == nil)
        check(austin, on: reopened)
        check(chicago, on: reopened, canSuggest: false)
        check(chicago, on: reopened)
        #expect(reopened.suggestion == nil)
        check(austin, on: reopened)
        check(chicago, on: reopened)
        #expect(reopened.suggestion?.area.id == "US:chicago")
    }

    @Test @MainActor func travelSuggestionCanRepeatOnceAfterFourDaysUnlessSourceWasTried() throws {
        let suite = "RoamingReminder-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("CommunitySources/sources-v2.json"))
        let sources = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: data).sources
        let home = try #require(MeshRoamingTravel.homeOptions(sources: sources).first { $0.id == "US:austin" })
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let fourDays: TimeInterval = 4 * 24 * 60 * 60

        func check(_ travel: MeshRoamingTravel, atHome: Bool = false, elapsed: TimeInterval = 0) {
            let location = CLLocation(
                coordinate: atHome ? home.center.coordinate : .init(latitude: 41.88, longitude: -87.63),
                altitude: 0, horizontalAccuracy: 100, verticalAccuracy: -1, timestamp: start
            )
            travel.evaluate(location, homeHost: AnalyzerSettings.defaultHost, sources: sources, canSuggest: true,
                            now: start.addingTimeInterval(elapsed))
        }

        let travel = MeshRoamingTravel(defaults: defaults)
        travel.isEnabled = true
        travel.setHome(home)
        check(travel)
        #expect(travel.suggestion != nil)
        travel.dismissSuggestion()

        let reopened = MeshRoamingTravel(defaults: defaults)
        check(reopened, elapsed: fourDays - 1)
        #expect(reopened.suggestion == nil)
        check(reopened, elapsed: fourDays)
        #expect(reopened.suggestion?.area.id == "US:chicago")
        reopened.dismissSuggestion()

        let reopenedAgain = MeshRoamingTravel(defaults: defaults)
        check(reopenedAgain, elapsed: fourDays * 3)
        #expect(reopenedAgain.suggestion == nil)
        check(reopenedAgain, atHome: true, elapsed: fourDays * 3)
        check(reopenedAgain, elapsed: fourDays * 3 + 1)
        #expect(reopenedAgain.suggestion != nil)
        reopenedAgain.didBeginVisit()

        let returned = MeshRoamingTravel(defaults: defaults)
        check(returned, elapsed: fourDays * 4 + 2)
        #expect(returned.suggestion == nil)
    }

    @Test @MainActor func roamingMatchesMetroAndStatewideCoverageAndSkipsSharedFeeds() throws {
        let suite = "RoamingDirectory-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("CommunitySources/sources-v2.json"))
        let sources = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: data).sources
        let options = MeshRoamingTravel.homeOptions(sources: sources)
        let home = try #require(options.first { $0.id == "US:sacramento" })
        let connecticut = try #require(options.first { $0.id == "US-CT" })
        #expect(!options.contains { $0.id == "US-NJ" })
        let travel = MeshRoamingTravel(defaults: defaults)
        travel.isEnabled = true

        func suggest(_ latitude: Double, _ longitude: Double, host: String = "custom.example",
                     accuracy: Double = 100, homeArea: RoamingArea? = nil) -> [String] {
            travel.setHome(homeArea ?? home)
            let fix = CLLocation(coordinate: .init(latitude: latitude, longitude: longitude), altitude: 0,
                                 horizontalAccuracy: accuracy, verticalAccuracy: -1, timestamp: Date())
            travel.evaluate(fix, homeHost: host, sources: sources, canSuggest: true)
            return travel.suggestion?.sources.map(\.id) ?? []
        }

        // An older metro entry, a custom home host, and a destination outside the U.S.
        #expect(suggest(-23.50, -47.46) == ["mesh-sorocaba"])
        // Home MeshTexas suppresses Comchan around Austin where its feed is shared.
        #expect(suggest(30.27, -97.74, host: "analyzer.meshtexas.org").isEmpty)
        // The coverage in Houston is still discoverable when the home source is unrelated.
        #expect(suggest(29.76, -95.37) == ["meshtexas"])
        // In western Connecticut, choose the original statewide feed over its aggregator.
        #expect(suggest(41.80, -73.12) == ["ct-mesh"])
        #expect(suggest(41.80, -73.12, host: "analyzer.newenglandme.sh").isEmpty)
        #expect(suggest(41.80, -73.12, host: "analyzer.ctmesh.org").isEmpty)
        #expect(suggest(41.80, -73.45) == ["ct-mesh"])
        #expect(suggest(41.80, -73.45, accuracy: 10_000).isEmpty)
        #expect(suggest(41.80, -73.12, homeArea: connecticut).isEmpty)
        // Lehigh Valley's New Jersey listing does not imply statewide coverage.
        #expect(suggest(40.22, -74.76).isEmpty)
    }

    @Test func onboardingRespectsCountryDefaultsAndSavedHosts() {
        let sources = [source("us", "US", isDefault: true), source("ca1", "CA"),
                       source("ca2", "CA", isDefault: true), source("br1", "BR"), source("br2", "BR")]
        let canada = AnalyzerSourceChoices(sources: sources, userCountry: "CA")
        let brazil = AnalyzerSourceChoices(sources: sources, userCountry: "BR")
        let mexico = AnalyzerSourceChoices(sources: sources, userCountry: "MX")
        #expect(canada.onboardingHost(savedHost: nil, isOnboarded: false) == "ca2.example")
        #expect(brazil.onboardingHost(savedHost: nil, isOnboarded: false) == "br1.example")
        #expect(mexico.onboardingHost(savedHost: nil, isOnboarded: false) == nil)
        #expect(canada.onboardingHost(savedHost: "saved.example", isOnboarded: false) == "saved.example")
        #expect(canada.onboardingHost(savedHost: "saved.example", isOnboarded: true) == "saved.example")
        #expect(canada.onboardingHost(savedHost: nil, isOnboarded: true) == nil)
    }

    @Test func newMetadataIsOptionalAndMalformedValuesDoNotDropEntries() throws {
        let json = """
        {"version":2,"sources":[
          {"id":"old","name":"Old","host":"old.example","subtitle":"","isDefault":false},
          {"id":"bad","name":"Bad","host":"bad.example","subtitle":"","isDefault":false,
           "country":42,"location":[10,"wrong"]},
          {"id":"new","name":"New","host":"new.example","subtitle":"","isDefault":true,
           "country":"us","location":[10,20],"mapCenter":[30,40],"mapRadiusKm":100}
        ]}
        """
        let document = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: Data(json.utf8))
        #expect(document.sources.map(\.id) == ["old", "bad", "new"])
        for source in document.sources.prefix(2) {
            #expect(source.country == nil)
            #expect(source.locationCoordinate == nil)
        }
        let valid = try #require(document.sources.last)
        #expect(valid.country == "US")
        #expect(valid.locationCoordinate?.longitude == 20)
        #expect(valid.mapLongitude == 40)
        #expect(valid.mapRadiusKm == 100)
        let cached = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self,
                                              from: JSONEncoder().encode(document))
        #expect(cached.sources == document.sources)
    }

    private func source(_ id: String, _ country: String? = nil, location: [Double]? = nil,
                        isDefault: Bool = false) -> AnalyzerSource {
        AnalyzerSource(id: id, name: id, host: "\(id).example", subtitle: "", isDefault: isDefault,
                       mapCenter: nil, mapRadiusKm: nil, icon: nil, type: nil,
                       country: country, location: location)
    }

    @Test func onlyRegistryIconPathsAreAccepted() {
        #expect(AnalyzerSourceLogo.iconPath("icons/meshtexas.png") == "icons/meshtexas.png")
        #expect(AnalyzerSourceLogo.iconPath(" icons/gulf-coast-mesh.png ") == "icons/gulf-coast-mesh.png")
        for rejected in [nil, "", "https://example.org/logo.png", "//example.org/a.png", "icons/../secret.png",
                         "icons/a/b.png", "icons/Logo.png", "icons/logo.svg", "logo.png"] {
            #expect(AnalyzerSourceLogo.iconPath(rejected) == nil)
        }
    }

    @Test func iconIsOptionalInTheRegistry() throws {
        let withIcon = #"{"id":"a","name":"A","host":"a.example","subtitle":"","isDefault":false,"icon":"icons/a.png"}"#
        let without = #"{"id":"b","name":"B","host":"b.example","subtitle":"","isDefault":false}"#
        #expect(try JSONDecoder().decode(AnalyzerSource.self, from: Data(withIcon.utf8)).icon == "icons/a.png")
        #expect(try JSONDecoder().decode(AnalyzerSource.self, from: Data(without.utf8)).icon == nil)
    }

    @Test @MainActor func pickerLabelsRespectCountryContextAndCountGroupedSources() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("CommunitySources/sources-v2.json"))
        let sources = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: data).sources
        let locale = Locale(identifier: "en_US")
        let choices = AnalyzerSourceChoices(sources: sources, userCountry: "US", displayLocale: locale)
        let ct = try #require(sources.first { $0.id == "ct-mesh" })
        let br = try #require(sources.first { $0.id == "mesh-sorocaba" })
        let multi = try JSONDecoder().decode(AnalyzerSource.self, from: Data(
            #"{"id":"multi","name":"Multi","host":"multi.example","subtitle":"","isDefault":false,"serviceAreas":[{"country":"US","subdivisionName":"Connecticut"},{"country":"BR","subdivisionName":"São Paulo"}]}"#.utf8
        ))

        func area(_ source: AnalyzerSource, _ country: String?) -> String? {
            AnalyzerSourcePickerScreen.serviceAreaLabel(for: source, redundantCountry: country, locale: locale)
        }

        let sections = choices.countrySections
        let usSection = try #require(sections.first { $0.sources.contains(ct) })
        let brSection = try #require(sections.first { $0.sources.contains(br) })
        #expect(area(ct, usSection.country) == "Connecticut")
        #expect(area(br, brSection.country) == "Sorocaba, São Paulo")
        #expect(area(ct, "US") == "Connecticut")
        #expect(area(br, "US") == "Sorocaba, São Paulo, Brazil")
        #expect(area(ct, "BR") == "Connecticut, United States")
        #expect(area(br, "BR") == "Sorocaba, São Paulo")
        #expect(area(ct, nil) == "Connecticut, United States")
        #expect(area(br, nil) == "Sorocaba, São Paulo, Brazil")
        #expect(area(multi, "US") == "São Paulo, Brazil · Connecticut")
        #expect(area(multi, "BR") == "São Paulo · Connecticut, United States")
        #expect(area(multi, nil) == "São Paulo, Brazil · Connecticut, United States")
        let headers = sections.map {
            AnalyzerSourcePickerScreen.countedHeader($0.name ?? "Other", count: $0.sources.count, locale: locale)
        }
        #expect(headers == ["United States · 13", "Brazil · 1"])
        #expect(AnalyzerSourcePickerScreen.countedHeader("Other", count: 1, locale: locale) == "Other · 1")
    }

    @Test(arguments: [
        ("en", "1 source", "12 sources"),
        ("es", "1 fuente", "12 fuentes"),
        ("pt-BR", "1 fonte", "12 fontes"),
    ])
    @MainActor func pickerSourceCountsPluralize(language: String, one: String, many: String) throws {
        let url = try #require(Bundle.main.url(forResource: language, withExtension: "lproj"))
        let bundle = try #require(Bundle(url: url))
        let locale = Locale(identifier: language)
        #expect(AnalyzerSourcePickerScreen.sourceCountLabel(1, locale: locale, bundle: bundle) == one)
        #expect(AnalyzerSourcePickerScreen.sourceCountLabel(12, locale: locale, bundle: bundle) == many)
    }

    @Test @MainActor func chicagolandOpensOnItsCommunityWhenTheFeedHasDistantRegions() throws {
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        let data = try Data(contentsOf: root.appendingPathComponent("CommunitySources/sources-v2.json"))
        let suite = "ChicagolandViewport-\(UUID())"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(data, forKey: "cachedAnalyzerSourceRegistryTypedV2")
        let registry = AnalyzerSourceRegistry(defaults: defaults)
        let regions = RegionFilterStore(defaults: defaults)
        regions.regions = ["ORD": "Chicago", "GLZ": "Gilze-Rijen", "LEJ": "Leipzig"]
        let viewport = try #require(RegionCameraFraming.openingRegion(
            regionFilter: regions, registry: registry, host: "corescope.chicagolandmesh.org"
        ))

        #expect(viewport.center.latitude == 41.839)
        #expect(viewport.center.longitude == -87.752)
        #expect(viewport.span.latitudeDelta < 1)
    }

    @Test func coloradoBeaconPublishesStatewideInitialViewport() throws {
        let repositoryRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let data = try Data(contentsOf: repositoryRoot.appendingPathComponent("CommunitySources/sources-v2.json"))
        let document = try JSONDecoder().decode(AnalyzerSourceRegistryDocument.self, from: data)
        let colorado = try #require(document.sources.first { $0.id == "colorado-mesh" })

        #expect(colorado.backendType == .beacon)
        #expect(colorado.mapLatitude == 39.0)
        #expect(colorado.mapLongitude == -105.5)
        #expect(colorado.mapRadiusKm == 400)
    }
}

private final class RegistryFixtureProtocol: URLProtocol, @unchecked Sendable {
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}

    override func startLoading() {
        guard let url = request.url, url.path.hasSuffix("/sources-v2.json") else {
            client?.urlProtocol(self, didFailWithError: URLError(.badURL))
            return
        }
        let mode = request.value(forHTTPHeaderField: "X-Registry-Status") ?? "200"
        let version = mode == "legacy" ? 1 : 2
        let body = mode == "malformed" ? "invalid JSON" :
            """
            {"version":\(version),"sources":[{"id":"fixture","type":"beacon","name":"Fixture","host":"fixture.example","subtitle":"","isDefault":true},{"type":"future"}]}
            """
        guard let response = HTTPURLResponse(url: url, statusCode: Int(mode) ?? 200,
                                             httpVersion: nil, headerFields: nil) else { return }
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
}


private struct IconPreviewRows: View {
    let source: AnalyzerSource

    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    ForEach(0..<24) { index in
                        HStack(spacing: 12) {
                            AnalyzerSourceLogo(source: source)
                            Text("MeshTexas \(index + 1)")
                                .font(.monaspace(.headline))
                        }
                        .padding(8)
                        .id(index)
                    }
                }
                .padding()
            }
            .task {
                try? await Task.sleep(for: .seconds(1))
                withAnimation(.easeInOut(duration: 0.35)) { proxy.scrollTo(15, anchor: .top) }
            }
            .meshPageBackground()
        }
    }
}
