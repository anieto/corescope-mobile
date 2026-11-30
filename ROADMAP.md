# NodeScope Roadmap

NodeScope is a fast, native app for understanding live and historical mesh
activity. It keeps the mobile experience focused on observability and planning.
Signed-in users can manage watched nodes and the repeaters they claim through
their CoreScope account.

Every feature and release closeout must be verified on iPhone, iPhone Duo and iPad,
including navigation, safe areas, adaptive layout, popovers/sheets, and toolbar
content in portrait and landscape where applicable, and on Android phones,
tablets, and foldables once Android has the feature.

## Completed foundation — 0.2.0 through 0.7.0

- Native live map, animated packet routes, route details, and packet replay.
- Channels, locally monitored channel keys, observers, and observer analytics.
- Region-aware filtering across the primary browsing experiences.
- Global search, favorites, recently viewed items, and quick actions.
- Explore dashboard with configurable network summary cards and exports.
- Live packet feed with grouped observations and packet details.
- Analyzer diagnostics, capability checks, cache controls, and storage reporting.
- Shareable deep links for nodes, observers, channels, and packets.
- Liquid Glass interface updates, accessibility improvements, and reliability work.
- Node Analytics with selectable time ranges, health and signal metrics, charts,
  observer coverage, peer interactions, exports, and graceful capability checks.

## 0.8.0 — Beacon support (complete)

NodeScope now works with Beacon servers as well as CoreScope, without changing
the CoreScope experience. Implementation is tracked in [the Beacon plan](docs/beacon/plan.md).
Release marked complete on 2026-10-15; iOS and Android releases are pending
approval from Apple and Google, respectively.

- Phase 1: a backend abstraction so every screen talks to a CoreScope or Beacon
  adapter, with no CoreScope behavior change.
- Phase 2: Beacon detection, community sources with a server type, and browsing
  of the map, nodes, observers, packets, packet details, routes, and the live feed.
- Phase 3: Beacon neighbors, node analytics derived from observation history,
  observer activity and telemetry, server-decrypted channels with database-reset
  recovery, and expanded diagnostics. Implemented on iOS and Android; live
  acceptance passed on three servers. The release is complete; the
  [phase 3 tasks](docs/beacon/phase3-tasks.md) retain the implementation checklist.
- Beacon screens reuse the CoreScope design. Data Beacon can't provide is shown
  as unavailable or partial with an explanation, never as zero.

## 0.9.0 — My Nodes and network awareness (complete)

Marked complete on 2026-10-20. Final [store notes](docs/my-nodes/release.md) retain validation
and submission follow-ups.

Detailed scope, proposed behavior, milestones, and acceptance criteria are in the
[0.9.0 implementation plan](docs/my-nodes/plan.md). Implementation started on
2026-10-16 with the backend/account contract audit; see
[implementation progress](docs/my-nodes/implementation.md).

Make Favorites and Activity useful for everyday checks, with reliable optional CoreScope
account sync on iOS and Android. The approved 2026-10-19 scope in the implementation plan
supersedes the original broader analytics dashboard.

- Show device favorites and account nodes together, preserving separate memberships and ordering.
- Keep Activity focused on readable names, last heard, freshness, cached/error states and detail navigation.
- Validate account sync, switching, deletion/reset, expiry, offline behavior and sign-out.
- Finish Android parity and focused accessibility, adaptive-layout and performance checks.
- Complete backend regression, beta smoke tests and release preparation.

Defer the Changes summary, dashboard signal/availability/coverage/telemetry, live Activity updates,
extra drill-down controls and dashboard exports. Detailed Node Analytics and its exports remain
available. Background notifications remain out of scope.

## 0.10 — Node Planner

Help people evaluate proposed mesh deployments before installing hardware. The normal map shows
where deployed nodes are; Node Planner estimates what a new node at a candidate site might reach.

Detailed product behavior, analysis contracts, architecture, milestones, tests and release gates
are in the [Node Planner plan](docs/node-planner/plan.md). The previous Field Tools plan and
implementation record are retained as prototype history, not the release contract.

Node Planner ships in steps. Its full scope:

- Create locally saved deployment plans with one or more candidate sites.
- Configure explicit radio, modem, antenna, cable, receiver and installation assumptions.
- Use audited elevation data and a reviewed propagation engine for terrain-aware analysis.
- Analyze point-to-point paths to known nodes with terrain profile, line of sight, Fresnel context,
  predicted receive level, link margin and visible provenance.
- Include a secondary **Link Profile** tool for analyzing any two nodes or map points, built on the
  same terrain and RF foundation as planned potential-link analysis. Use one persistent map for
  selecting both endpoints, nearby known-node context, configuration and synchronized results.
- Rank **Potential Links** without equating proximity with reachability.
- Render clearly labeled **Estimated Coverage** that cannot be confused with observed network data.
- Compare candidate sites or configurations and export an assumption-rich planning summary.
- Keep plans local, location optional and foreground-only, and cached/offline limitations explicit.
- Deliver matching calculations and terminology across iOS and Android with adaptive layouts for
  iPhone, iPhone Duo, iPad and Android foldables.

New Link Profiles and Estimated Coverage studies start with a MeshCore radio preset based on
the current analyzer’s observer reports when available. The planners fall back to the analyzer’s
country, the device region, then USA/Canada. Country defaults cover US, CA, the EU/EEA, GB, CH,
AU, NZ, and BR. Brazil uses MeshCore’s narrow modem settings and the
[MeshCore Brasil reference power of 22 dBm](https://meshcore.com.br/valores-de-referencia/).
Saved and shared studies keep their recorded radio values. The setup shows which signal supplied
the default until the user edits or selects a radio.

### 0.10.1 — Link Profile (first public release)

0.10.0 builds (iOS 7, Android versionCode 18) were made but never submitted; 0.10.1 is the first
public release of the 0.10 work. Builds: iOS 0.10.1 (8), Android 0.10.1 (versionCode 19), archived
and built on 2026-10-30 from `6b8bd79`. Store copy is in the
[0.10.1 release notes](docs/node-planner/v0.10.1-release.md).

- **Link Profile:** terrain between two points, line of sight, Fresnel zone clearance and an
  estimated link margin from adjustable radio and antenna settings. Touch & hold the map or a known
  node to place each point (Move A/B here, pin options, Undo); the analyzed path is a rounded
  dashed line colored by clearance.
- **Find a node:** distance and compass heading to any node or observer with a location.
- CoreScope region groups in the region filter, the optional background texture, better iPad and
  dual-screen layouts, and quicker live feed reconnects.
- iOS fixes: live map route and region menus no longer jump while scrolling; returning to live
  after a replay keeps the map view; on iPad, the map tab is placed correctly on first launch.
- Not yet device-tested at release time: Android touch & hold.

### 0.10.2 — Learn layer and refresh

Builds: iOS 0.10.2 (1), Android 0.10.2 (versionCode 20), from `5480e54` on 2026-10-31. Store copy,
which covers all of 0.10, is in the [0.10.2 release notes](docs/node-planner/v0.10.2-release.md).

- **Learn layer:** an ⓘ beside terms newcomers meet (hops, SNR/RSSI, observers, node roles,
  channels, Fresnel zone, link margin…) opens a short plain-language explanation, with a Glossary
  under Settings for the full list. The text lives once in `glossary.json`, shared by both apps.
  Settings → Display → Term Explanations hides the buttons.
- **Typography:** Monaspace Neon for titles, names, identifiers and scanned values; body text stays
  in the system font. The rule is in `AGENTS.md`.
- Settings grouped into Display, Analyzer, and Help & Support; more contrast between cards and the
  page (iOS); Explore shows three Recently Viewed items until expanded.
- Fixes: Android map no longer freezes when a foldable folds or unfolds (MapLibre TextureView
  mode); on iPhone Duo, Live Packets fills the right screen on iOS 27.1, map controls keep clear of
  the crease when half folded, and the node count stays on the left screen.

### 0.10.3 — Live map options (beta; shipped in 0.10.4)

Built on `feature/live-map-options` for both apps; merge to `main` once testers have tried it.

- **Realistic Propagation** (Settings → Live Map): holds each packet's observations for the
  analyzer's propagation buffer (`propagationBufferMs` from `/api/config/client`, 0.5–30 s, 5 s
  when not published), then animates all of its paths together, like CoreScope's "Realistic".
- **Group Nearby Nodes** (Settings → Live Map): off draws every node on its own. iOS keeps it fast
  by redrawing markers only when they change and drawing one dot where several would overlap
  when zoomed out; tapping such a spot zooms in. iOS also fans out nearby nodes close in, with
  dashed lines back to where they are.
- **Replays:** All Routes, now every replay's default (packet details' route picker offers it too,
  chosen by default), plays every route together, leaving a short trail; each observer stays on its shortest route. Hops run at a steady 90 km/s
  (0.45–1.5 s), bow slightly, and observers are ringed markers named only once zoomed in. A
  replay waits for the map to frame it, then a short lead-in; it pauses while the map is panned.
- **Live traffic:** each observer's first copy only (no echoes), no guessing of hops the analyzer
  left unresolved (dashed bridges join the pieces instead), hop timing by real distance, slight
  curves; on iOS traffic to grouped nodes is drawn to their bubble.
- **Pause Live** in the live packets panel holds the list and the map's traffic; new packets are
  counted, and the map's title shows Paused (tap to resume).
- **Map Filters** regrouped into Nodes Shown, Node Roles and Routes, with a **Map Key** opened from
  Filters or the map's ⓘ.
- **Channels:** with a region chosen, previews show the latest message heard in that region (the
  rule the conversation uses), not the network-wide latest. Android: region groups now filter
  conversations.
- iOS fixes: ⓘ explanations open above or below and are no longer clipped; the iPhone Live Packets
  sheet closes from the trailing corner; Settings has a Live Map card.
- **Ungrouped nodes on big meshes:** markers hidden under another are thinned in 4 pt cells, growing
  to 6 pt while more than about 300 would show (they stay tappable); iOS taps only measure nodes
  near the tap. Realistic Propagation's description no longer says it waits for every observer.
- **Replays with a region chosen** follow the packet out of the region: hops and observers beyond it
  are drawn faded (iOS also fades their markers) instead of the route jumping from the region's last
  hop straight to every observer outside it. Hops with no located node are dashed bridges, as live.
- Builds: iOS 0.10.3 (3), Android 0.10.3 (versionCode 23); (2)/22 was the first beta. The numbers
  skip past 0.10.3 (1) and versionCode 21, which the Candidate Sites branch used.
- Not ported to Android (it groups far less, and its maps hide colliding labels): drawing traffic
  to group bubbles, and fanning nearby nodes with lines back to where they are.

### 0.10.4 — Beacon 2.2 (release)

Released from `feature/beacon-2.2`, on top of the 0.10.3 live map beta. Notes:
[v0.10.4 release](docs/node-planner/v0.10.4-release.md).

- **Node analytics** on Beacon read `GET /nodes/{id}/activity` (Beacon 2.2.0+): activity, signal, weekly
  pattern and totals are hourly counts for up to 30 days. Packet types and hops still come from the
  7-day observation walk. Older servers fall back to the walk.
- **Node page:** Health card (24 h and 7 day observations, averages, last heard) and Heard In regions.
- **Region picker:** Beacon's configured regions appear as region groups. Nodes load 2,000 per page.
- **Live Packets on Beacon:** selecting a packet holds the list and offers Replay and Show Details;
  the selected row and Packet Details show the server-decrypted message when the server has the key.
- **Channels on Beacon** refresh from the WebSocket's `channelMessage` events instead of every packet,
  and after a reconnect or lag. Any channel now opens at its newest message (iOS).
- **Android route details for replays:** tapping a replayed route opens its stops, observer and message.
- Builds: iOS 0.10.4 (1), Android 0.10.4 (versionCode 24).

### 0.10.5 — Node Check (release)

Is a node getting out? Notes: [v0.10.5 release](docs/node-planner/v0.10.5-release.md). The same check
runs on meshtexas.org/node-check; the rules are the same in all three places and must change together
(`NodeCheckRules` on iOS and Android, `functions/_shared/node-check.js` in meshtexas-site).

- **Entry points:** Explore → Node Check (any node, including one the analyzer has never heard) and a
  verdict card on a node's page.
- **Findings** grouped into Needs attention, Looking good and Good to know, each with what to do: last
  heard (repeaters quiet after 24 h, rooms after a day; silent after 2 and 3 days), how far the last
  flood advert reached, direct observers, whether a repeater relays, its clock, a missing location.
- **Who heard it:** the last advert's observers and the direct-RF observers, grouped by region, closest
  first.
- **Live test:** watches the shared live feed for the node's adverts for two minutes and lists observers
  as they report, with a map (iOS MapKit; Android on the live map's engine). A full key never heard yet
  can be watched for its first advert.
- CoreScope only. Beacon could support a reduced report (last advert's observers via packet detail; no
  relaying or clock) and a live test triggered by `nodeUpdated`; not started.
- Builds: iOS 0.10.5 (1), Android 0.10.5 (versionCode 25).

### 0.10.6 — Candidate Sites (in progress)

- **Direction revised 2026-11-02:** Estimated Coverage is a standalone peer of Link Profile:
  select a point, enter radio/antenna and receiver assumptions, and calculate a terrain-aware
  map with known nearby nodes. Green means predicted above threshold, red below threshold;
  unknown, stale and outside-analysis nodes are explicitly distinct. No saved plan is required.
- **Saved Plans:** optional saving/review from both tools; candidate sites are locations within
  plans. Extend the site-only schema with typed studies and a tested migration after the unsaved
  coverage flow works. Pause further Candidate Sites polish. See the authoritative
  [product and delivery contract](docs/node-planner/estimated-coverage.md).
- **Coverage implementation:** native tile readers and geographic sampling now compile on both
  platforms; 18 shared geographic fixtures cover seams, date-line handling and missing terrain.
  Cache identity and bounded preflight now match shared reference vectors on both platforms.
  Decoded-tile caches now support locked ownership, verified publication, pinned readers and
  offline reuse. Bounded gzip decoding now passes 22 shared fixtures and cache integration tests.
  Cancellable downloads and serialized terrain preparation now connect decode/cache publication,
  offline reads, bounded retries and pipeline disk-budget checks. Confirmed corrupt payloads can
  now be repaired online; owned workspaces recover abandoned download/decode files. Radius/halo
  tile selection and source validation now feed prepared geographic mosaics. Provider discovery,
  RF/scheduler/UI integration remain next. Geographic crossing discovery now feeds terrain-backed
  profiles, preserving cell crossings/interior peaks with bounded work and explicit failures. Native
  convergence now enforces stable losses, threshold guards and cumulative per-path budgets; the
  production RF engine remains unbundled pending packaging/distribution resolution. Explicit
  radio link-budget arithmetic now matches shared fixtures on both platforms. Known-node status
  resolution now checks snapshot identity and run tokens, retaining neutral/stale states without
  leaking obsolete margins. A convergence adapter now preserves threshold guards and verifies
  budget-consistent margins before status resolution. Node runs now freeze catalogs, disclose
  processing exclusions, reject late results and discard cancelled partial work; map/catalog
  integration remains outstanding. Exact-node orchestration now derives paths and connects profile
  callbacks to convergence/status, skipping unsupported or out-of-radius work. Prepared mosaics
  now bind directly to this evaluator with cancellation and reader-ownership tests. A serialized
  node coordinator shares terrain/geometry/model budgets across the batch and withholds partial
  runs on cancellation. Native area layouts now preserve selected spacing/refinement bounds and
  reject oversized grids. Area-work preflight now checks minimum per-path and aggregate budgets
  with 64-bit totals. Eligible grid samples now map to geographic terrain paths, including date-line
  wrapping. Native area execution now preserves sample masks and unresolved states under shared
  budgets. A combined prepared-terrain operation now reserves node work independently and returns
  area/node results together. Execution-token publication guards now reject superseded and
  cancelled completions; screen execution and result overlays are now connected for beta testing. See the
  [native integration report](docs/node-planner/native-terrain-integration.md). Regional JSON catalog
  decoding now validates pinned records and resolves required study tiles on both platforms;
  bounded cancellable HTTPS catalog transport is also implemented. Direct AWS Skadi discovery now
  removes the requirement for a hosted NodeScope catalog; real-tile download, decoding and offline
  cache reuse pass on both native host suites. See the [provider contract](docs/node-planner/direct-skadi-provider.md).
  Upstream engine permission is assumed granted per project-owner instruction. The pinned kp1812
  sources, validated shared wrapper and native adapters now compile into both apps; reference and
  Swift bridge checks pass. See [RF build instructions](shared/rf-engine/README.md). Prepared studies now use this kernel for area and node paths, with geodesic midpoint latitude
  and retained model/terrain provenance. Scenario disclosure and screen wiring are connected; physical-device qualification remains. A reproducible eight-tile
  Canadian Rockies study catalog now exercises real metadata selection and download/disk preflight
  in both native test suites; it is not a deployed service or global coverage.
- **Coverage setup UI:** Estimated Coverage now opens beside Link Profile on iOS and Android.
  It supports confirmed map placement, manual coordinates, explicit radio/receiver inputs,
  radius/detail selection and neutral known-node markers/list. New terms have shared glossary
  entries. Nearby-node selection now ranks the complete available catalog by transmitter distance
  before applying the 200-marker cap, updates on relocation, and clears without a valid location.
  Both editors now validate coordinate/radio fields, expose missing fields through Review inputs,
  and check radius/detail against the absolute work ceiling off the UI thread. These are preliminary
  checks, not a promise of convergence, terrain availability or a completed study. Native Web Mercator
  rasterization now maps completed samples to translucent reception tiles with unresolved hatching;
  PNG tile encoding is implemented on both platforms. Swift host tests now verify decoded pixel
  orientation, straight alpha, geographic raster round-tripping and cancellation alongside the
  existing Android decoder check. Per-study tile stores now serialize rendering, bound PNG caches
  by bytes and tile count, and cancel obsolete rendering on invalidation on both platforms.
  Isolated MapKit and Google Maps tile adapters now bridge those stores to provider callbacks.
  MapLibre now has bounded local-file pyramid preparation and an isolated raster-layer adapter.
  Its dedicated cache now locks ownership, recovers abandoned pyramids and limits active leases.
  iOS setup now uses a dedicated MapKit host with overlay replacement/teardown support.
  Android setup now owns provider/style attachment effects, worker preparation and ordered cleanup.
  Study execution now requires a validated immutable input snapshot, including frequency and both
  antenna heights, passes it to model callbacks and retains it in results. Observable run owners
  now enforce single-operation admission, cancellation and stale-result rejection through worker
  cleanup. A shared preparation operation now validates work, resolves terrain, owns cache/readers
  through calculation and cleanup, and returns selected terrain descriptors with stage progress.
  Offline fixture tests cover success, model failure and cancellation on both platforms.
  Run owners now expose preparation progress on the UI context, reject obsolete callbacks and
  clear progress when work completes, fails, is cancelled or becomes invalid.
  Prepared studies now publish selected terrain source snapshots with the result itself, retaining
  attribution when results become stale and preventing source metadata from leaking into a new run.
  Publication also verifies returned input values against the captured request, rejecting mismatched
  radio assumptions, transmitter coordinates or grid layouts even with the correct execution ID.
  Review inputs now validates the complete setup, including combined radio arithmetic and grid
  limits, and only reports initial success after the current study area's work check passes.
  Setup map placement now respects the coverage latitude limit (±85°); unsupported proposals
  explain the limit and cannot be confirmed, and invalid manual coordinates do not select a transmitter.
  Explicit Use current location now reuses foreground location helpers on both platforms, with
  cancellation, permission/service feedback and supported-coordinate checks; device validation remains.
  Both antenna-height fields now honor the preferred distance unit, frozen for each open setup,
  with unit-aware validation and conversion to meters in calculation snapshots.
  Pending map proposals now expire on coordinate edits or current-location updates, preventing
  an old confirmation from overwriting a newer transmitter selection.
  Calculate now runs the production worker after explicit model-assumption acceptance, with phase
  progress, cancellation, actionable failures and stale-result removal. Coverage overlays, sample
  counts, legends, known-node predictions and model/terrain provenance are connected on both apps.
  See the [beta test guide](docs/node-planner/coverage-beta-testing.md). iOS saves input setups to Saved Plans;
  Android saving and result persistence remain pending;
  physical-device performance and broader rendering/layout checks remain.
  iOS Estimated Coverage now uses Link Profile's layout: a full-screen map with a collapsing bottom
  panel (side column on iPad/Duo), touch & hold placement with Undo and known-node snapping, and
  presets after meshpeaks.com for region/modem (frequency, power, SF/BW-derived sensitivity), antenna
  type and antenna height. Android keeps the previous form layout for now.
  iOS Saved Plans now reopens both tools without automatic terrain/calculation, preserving legacy
  sites through a backed-up version-2 migration and keeping saved coverage node snapshots offline.
- **Release gate:** coverage integration and physical-device qualification remain incomplete.
  Do not ship the site library as a substitute for coverage or silently relax model fidelity.
- **Candidate Sites progress:** merged the 0.10.2 baseline from `main`; development release
  versions remain 0.10.2 until release preparation. Isolated terrain studies now include a bounded
  coverage scheduler, a download/cache contract, and Swift/Kotlin leased terrain readers. The
  readers pass host tests against 576,505 reference samples each; native cache/network preparation
  is now integrated, while full coverage execution and mobile validation remain outstanding. See the [reader study](docs/node-planner/native-terrain-reader-study.md).
- **Candidate Sites data model:** Swift and Kotlin now share a versioned plan/site contract and
  30 validation fixtures. Radio and installation assumptions remain unspecified until entered;
  atomic save/reopen now protects unreadable libraries and detects changed files. The plan/site
  editor is connected on both platforms, with manual coordinates, site duplication and glossary
  explanations. Confirmed map placement/relocation, on-demand foreground location and preferred
  height units are connected on both platforms; device permission and layout checks remain.
- **iPad map layout:** replace the Map tab's `NavigationSplitView` with an app-drawn two-pane
  layout (as the Duo already does), then remove the 0.10.1 launch workaround
  (`RootTabView.settleIPadMapLayout()`). On first launch iPadOS doesn't merge the top tab bar into
  the split view's bar, which pushed both panes 64 pt down until the tab was revisited.
- Builds: iOS 0.10.6 (1), Android 0.10.6 (versionCode 26). 0.10.5 went to Node Check, 0.10.4 to the
  Beacon 2.2 release, and the branch's earlier 0.10.3 numbers to the live map release. Updated from
  `main` after the 0.10.5 Node Check release; the live map beta, Beacon 2.2 and Node Check are included.

Still to come after 0.10.6: Potential Links, comparing and exporting plans, multi-transmitter coverage
and advanced receiver overrides. Saving Link Profile studies belongs in the shared Saved Plans collection,
not a separate library ([saved Link Profiles plan](docs/node-planner/saved-link-profiles.md)).

### Node preview card (planned)

Tapping a node on the map opens a small preview instead of going straight to the full node page, so
a quick look ("who is this, when was it last heard") doesn't take the user off the map or interrupt a
replay. Its own small branch, separate from the live map options.

- Shows name, role colour and short key; last heard with a fresh/stale badge; battery and SNR/RSSI
  when known; region; and whether it's a favourite.
- Actions: **Details** (the full node page, as today), **Favourite**, **Center on Map**.
- iPhone: a short sheet that can be pulled up to the full page. iPad and iPhone Duo: a popover
  anchored to the node. Android to match.

### Localization (planned)

Make NodeScope usable outside English-speaking communities, starting with Brazilian Portuguese
(pt-BR). Requested 2026-11-17 alongside the Mesh Sorocaba community source request. Each phase
ships on its own; the infrastructure phases change nothing a user can see.

Audit (2026-11-17): iOS is mostly ready, Android is not.

- **iOS:** about 950 SwiftUI literals (`Text`, `Button`, `Toggle`, `Label`, `Section`,
  `navigationTitle`…) are already localizable keys, and 308 view-model strings already use
  `String(localized:)`. Gaps: about 243 `Text(variable)` call sites, 88 interpolated `Text` strings
  (plurals), 30 `String(format:)`. `knownRegions` is `Base, en` only; no String Catalog yet.
- **Android:** `strings.xml` holds 63 strings and code calls `stringResource` in only 57 places,
  while about 570 strings are hardcoded in Compose. 35 `Locale.US` and 40 `String.format` uses need review.
- **Content outside the UI code:** `glossary.json`, `whats-new.json` (both platforms), Node Check
  findings text (shared rules with meshtexas.org), community source subtitles, store listings.

**Phase 1 — iOS string infrastructure (English only).**
- Add `Localizable.xcstrings` and let Xcode extract existing keys. Add it to the pbxproj by hand
  (never run xcodegen).
- Audit `Text(variable)` sites. Strings built in code move to `String(localized:)` or
  `LocalizedStringResource`; API data (node names, channel text) stays verbatim.
- Convert count strings to catalog plural variants ("1 hop" / "3 hops"); replace
  `String(format:)` with interpolation or `FormatStyle` where it shows text to the user.
- Done when: an English build is visually unchanged and Xcode's pseudo-language run shows no
  untranslated UI text.

**Phase 2 — Android string extraction (English only).**
- Move the hardcoded Compose strings into `res/values/strings.xml` (`plurals` for counts),
  screen by screen, keeping one commit per feature area so review stays small.
- Keep `Locale.US`/`Locale.ROOT` only for API parsing and machine formats. Anything a user sees
  uses the device locale.
- Done when: a lint check for hardcoded text passes and pseudo-locale (`en-XA`) builds show no raw
  strings.

**Phase 3 — Locale-aware formatting and units (both platforms).**
- Dates, relative times, numbers and decimals follow the device locale.
- Distance default follows the region (km outside the US/UK) unless the user has chosen a unit.
- RF values (dBm, SNR, MHz) keep a fixed format; just localize the decimal separator.

**Phase 4 — Bundled content.**
- `glossary.json` and `whats-new.json` gain per-language entries with English fallback.
- Node Check finding text moves to string resources; the rules stay identical across iOS, Android
  and meshtexas.org.
- Community source `subtitle` can carry an optional per-language map in `sources-v2.json`.

**Phase 5 — First language: pt-BR.**
- Machine-draft the catalog and `strings.xml`, then have a native speaker review it. Ask Mesh
  Sorocaba / MeshCore Brasil to help.
- Leave MeshCore terms (repeater, advert, flood, companion) in English where the community uses them,
  and keep a short shared glossary of term choices for both platforms.
- Verify layout with longer strings (Portuguese runs about 20–30% longer) on iPhone, Duo, iPad and
  Android phone/tablet/foldable.
- Translate App Store and Google Play listings and screenshots.

**After pt-BR:** each further language needs only translation and review. Pick languages based on
which community sources are listed. Every new feature from Phase 2 on must add strings through the
catalog / `strings.xml`, never hardcoded.

### Analyzer Source picker: countries and nearest first (implemented)

- iOS and Android group community sources by localized country name, with the device region first
  when it has a listing. Other countries are alphabetical, source order is preserved within each
  country, and entries without a country go under Other. When there is no local listing, Custom
  Analyzer and the source request appear first.
- The shared Settings and onboarding pickers open grouped by country. They request a
  location fix only when the user taps Sort by nearest, even if permission is already granted.
  Denial or an unavailable fix leaves country grouping in place without another prompt.
  Within Texas, MeshTexas appears first. Other sources remain distance-sorted, with
  unlocated sources last in registry order. The Texas check uses a bundled
  [U.S. Census Bureau boundary](https://tigerweb.geo.census.gov/arcgis/rest/services/Generalized_ACS2024/State_County/MapServer/7).
- First-run onboarding prefers the country's default, then its first listed source. Countries
  without a listing start with an empty selection. The bundled offline registry lists MeshTexas
  for the US. Source request emails include the device country, home area, description, region
  codes, and logo guidance.
- `location` is for sorting only. `mapCenter` and `mapRadiusKm` frame the map’s All regions
  view and must not be added just to enable sorting. Every new entry in
  `CommunitySources/sources-v2.json` needs both `country` (ISO 3166-1 alpha-2) and
  `location` (home area latitude and longitude). Approximate location is enough, and there
  is no IP geolocation.
- The iOS location permission prompt covers map centering, nearest-source sorting, and Field
  Tools in English, Spanish, and Brazilian Portuguese.
- Deferred: distance labels in source rows.

## 1.0.0 — Release candidate

1.0 builds on the live map, Node Analytics, Saved Plans, Link Profile, and
Estimated Coverage shipped through 0.11.0. It includes:

- Watched nodes with a bell on node details and optional push alerts when a node
  goes quiet or is heard again on an analyzer with NodeScope Push enabled.
- Community-reported repeater status and equipment, with antenna height and gain
  available in both planners. Signed-in maintainers can claim repeaters, update
  their reports, and remove claims from the app.
- Country-grouped Analyzer Source picker, a country-aware onboarding default,
  and Sort by nearest when location is available.
- Radio defaults for new Link Profile and Estimated Coverage studies based on
  observer reports, analyzer country, or device region, including the MeshCore
  preset for Brazil. Saved studies keep their recorded radio settings.
- NodeVision camera guidance for discovering nearby mesh nodes or finding a
  selected node.
- A dedicated section for favorite channels and clearer Spanish and Brazilian
  Portuguese Node Check wording.

## 1.0 release candidate checklist

- [x] Before releasing 1.0: analyzer.bostonme.sh and analyzer.newenglandme.sh return JSON on API routes and accept the WebSocket handshake with User-Agent: NodeScope-iOS/1.0.0 (Anubis allow rule ^NodeScope requested from Yellowcooln 2026-11-29; verified 2026-11-29: JSON on /api/config/client, /api/channels and /api/nodes, WebSocket 101 on both hosts).
- [ ] Raise the staging push relay's memory limit before restarting it. Staging
  stopped on 2026-11-20 after running out of memory.
- [ ] Fix the dark-mode Link Profile route bug.
- [ ] Complete the Brazilian Portuguese (pt-BR) native-speaker review.
- [x] Resolve the 11 pre-existing Android unit test failures and the iOS Beacon
  node summary fixture failure. Verify both full unit test suites pass.
- [ ] Test iPhone, iPhone Duo, iPad, and Android phone, tablet, and foldable in
  light and dark mode. Cover onboarding, the Analyzer Source picker (including
  Android's relocated custom analyzer card), Sort by nearest, NodeVision,
  repeater management, watched-node push, Link Profile, and Estimated Coverage.
- [ ] Verify App Store and Google Play privacy answers for location used in
  nearest-source sorting and NodeVision guidance, camera use in NodeVision,
  account-based writes, and the push relay.
- [ ] Prepare the 1.0 store screenshots and listings.

## After 1.0

- Evaluate Core Motion absolute altitude in NodeVision on supported iPhones.
  First, log `CMAbsoluteAltitudeData` altitude and uncertainty alongside Core
  Location readings in DEBUG. Compare stationary jitter, the response to a
  known stair climb, and time spent in direction-only mode. Verify the altitude
  reference matches the terrain data before using the Core Motion reading for
  placement. Keep Core Location and the existing direction-only fallback for
  unavailable, stale, or uncertain readings.
- Expand packet details with raw hex, decoded fields, propagation timing, and a
  clearer per-observer observation timeline.
- Add grouped and observation-level packet views where they improve diagnosis.
- Add useful packet filters such as time range, multiple observers, packet type,
  and favorites/My Nodes.
- Add a node advert timeline where analyzer data supports it.
- Make cached nodes, packets, routes, and analytics deliberately browsable as an
  offline investigation workflow with clear snapshot timestamps.
- Complete analyzer-version compatibility testing and graceful degradation for
  unsupported endpoints.
- Complete large-network, long-running live-feed, offline-cache, accessibility,
  and performance regression passes.

## Deliberately deferred

These may be revisited after 1.0 if user demand justifies them.

- Full historical map playback with continuous VCR-style controls and multiple
  playback speeds.
- Network-wide observer comparison, topology, common-relay, route-pattern, and
  distance/range workspaces.
- Spotlight indexing and App Shortcuts.
- Favorite-node activity or stale-state background notifications.
- Saved network-view presets.
- Field survey breadcrumb recording.
- Route image generation.
- Locally monitored (on-phone decrypted) channels on Beacon sources. Blocked until
  Beacon can list channel payloads without one request per packet.

## Out of scope

CoreScope account writes for personal selections, watched nodes, and claimed
repeaters are in scope. The following remain outside NodeScope's mobile role:

- MQTT broker, ingestion, retention, and server administration.
- Operator/API-key-protected writes and packet injection.
- Theme designers, Matrix mode, and other desktop visual-effect modes.
- Desktop-style resizable packet tables.
- Uploading mobile RF telemetry or location tracks.

## Android implementation

Android ships alongside iOS on Google Play as a native Kotlin/Compose app
following the [Android parity plan](docs/android/README.md). Features land on iOS
first and are ported to Android before the next feature starts; Beacon phases 2
and 3 are at parity. See [implementation progress](docs/android/progress.md).

## Current priority

Validate the 1.0.0 release candidate on iOS and Android and close the
[release candidate checklist](#10-release-candidate-checklist). The last public
release is 0.11.0.
