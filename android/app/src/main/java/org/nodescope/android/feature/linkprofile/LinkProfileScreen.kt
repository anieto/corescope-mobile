package org.nodescope.android.feature.linkprofile

import org.nodescope.android.core.design.parseDecimalInput
import androidx.compose.ui.res.stringResource
import org.nodescope.android.R
import org.nodescope.android.core.design.withDescription
import org.nodescope.android.feature.learn.*
import org.nodescope.android.feature.coverage.AntennaPresetMenu
import org.nodescope.android.feature.coverage.CoverageHeightPreset
import androidx.compose.foundation.Canvas
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.border
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import org.nodescope.android.core.design.MonaspaceNeon
import org.nodescope.android.core.design.ActivityAmber
import androidx.compose.runtime.*
import org.nodescope.android.core.design.meshCardColors
import org.nodescope.android.core.design.meshCardColor
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import org.nodescope.android.core.design.LocalDistanceUnit
import org.nodescope.android.core.design.formatDistance
import org.nodescope.android.core.storage.DistanceUnit
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.nodescope.android.core.design.meshPageBackground
import org.nodescope.android.core.design.PaneGap
import org.nodescope.android.core.design.firstPaneWidth
import org.nodescope.android.core.design.rememberFoldSplit
import org.nodescope.android.core.design.rememberTabletopSplit
import androidx.compose.ui.platform.LocalDensity
import androidx.core.content.edit
import org.nodescope.android.BuildConfig
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkProfileScreen(model: LinkProfileViewModel, distanceUnit: DistanceUnit = LocalDistanceUnit.current, nodes: List<org.nodescope.android.core.model.MeshNode> = emptyList(),
    snapshot: org.nodescope.android.core.model.AnalyzerSnapshot? = null, selectedRegion: String? = null,
    sourceViewport: org.nodescope.android.core.model.RegionCoordinate? = null, onOpenSaved: () -> Unit = {},
    onCoverage: (org.nodescope.android.feature.coverage.LinkCoverageSeed) -> Unit = {},
    analyzerHost: String? = null) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model, analyzerHost, state.selections) {
        model.applySelectedReportedDefaults(analyzerHost)
    }
    // A point chosen anew from its card or pin; otherwise the next touch & hold places the first
    // missing point, so a new profile needs no arming at all.
    var selecting by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    fun coordinate(endpoint: String): ProfileCoordinate? = runCatching {
        val latitude = state.fields.getValue("Latitude $endpoint").parseDecimalInput() ?: return@runCatching null
        val longitude = state.fields.getValue("Longitude $endpoint").parseDecimalInput() ?: return@runCatching null
        ProfileCoordinate(latitude, longitude)
    }.getOrNull()
    val placing = selecting ?: listOf("A", "B").firstOrNull { coordinate(it) == null }?.takeIf { BuildConfig.MAPS_CONFIGURED }
    // The Open-Meteo notice stays in the prompt until the first point is ever placed.
    val context = androidx.compose.ui.platform.LocalContext.current
    val preferences = remember { context.getSharedPreferences("link-profile", android.content.Context.MODE_PRIVATE) }
    var hasPlacedPoint by remember { mutableStateOf(preferences.getBoolean("placed-point", false)) }
    androidx.activity.compose.BackHandler(enabled = selecting != null) { selecting = null }
    // Held here, above the layout branches below, so folding, rotating or changing posture keeps
    // the camera and the scroll position (rememberSaveable restores by position).
    val mapState = rememberLinkProfileMapState(coordinate("A") ?: coordinate("B"))
    val scroll = rememberScrollState()
    val currentNodes by rememberUpdatedState(nodes)
    val currentSnapshot by rememberUpdatedState(snapshot)
    val currentRegion by rememberUpdatedState(selectedRegion)
    val currentViewport by rememberUpdatedState(sourceViewport)
    val currentAnalysis by rememberUpdatedState(state.result)
    val currentPlacing by rememberUpdatedState(placing)
    val currentNames by rememberUpdatedState(state.names)
    val currentUndo by rememberUpdatedState(state.undo)
    var mapInset by remember { mutableStateOf(0.dp) }
    // One map instance moves between layouts on a live posture change instead of being rebuilt.
    val map = remember {
        movableContentOf { modifier: Modifier ->
            LinkProfileMap(currentPlacing, coordinate("A"), coordinate("B"), currentNodes, modifier, mapState,
                currentSnapshot, currentRegion, currentViewport, currentAnalysis, mapInset, currentNames, currentUndo,
                onPlace = { endpoint, point, name, publicKey ->
                    val selection = if (analyzerHost != null && publicKey != null)
                        org.nodescope.android.core.model.ReportedRepeaterSelection(analyzerHost, publicKey) else null
                    model.place(endpoint, point, name, selection)
                    selecting = null
                    if (!hasPlacedPoint) { hasPlacedPoint = true; preferences.edit { putBoolean("placed-point", true) } }
                },
                onCoverage = { endpoint -> model.coverageSeed(endpoint)?.let(onCoverage) },
                onChooseNew = { selecting = it },
                onRemove = { selecting = null; model.remove(it) },
                onUndo = { selecting = null; mapState.fittedPath.value = null; model.undo() },
                onUndoExpired = model::dismissUndo)
        }
    }
    fun choose(endpoint: String) {
        selecting = endpoint
    }
    val header: @Composable () -> Unit = {
        LinkHeader(state, selecting, placing, showsElevationNotice = !hasPlacedPoint, distanceUnit,
            onCancel = { selecting = null },
            onRetry = model::analyze,
            usesDefaultEquipment = model.usesDefaultEquipment,
            onReset = {
                model.startOver()
                mapState.fittedPath.value = null
                selecting = null
            })
    }
    val details: @Composable () -> Unit = {
        LinkDetails(model, state, distanceUnit, analyzerHost, onMove = ::choose, onOpenSaved = onOpenSaved, onCoverage = { endpoint -> model.coverageSeed(endpoint)?.let(onCoverage) })
        val a = state.selections["A"]
        val b = state.selections["B"]
        if (analyzerHost != null && a?.analyzerHost == analyzerHost && b?.analyzerHost == analyzerHost &&
            a.publicKey != b.publicKey) {
            org.nodescope.android.feature.map.RecordedRoutesSection(a.publicKey, b.publicKey, selectedRegion)
        }
    }
    val fold = rememberFoldSplit()
    val tabletop = rememberTabletopSplit()
    BoxWithConstraints(Modifier.fillMaxSize().then(fold.modifier).then(tabletop.modifier)) {
        val wide = maxWidth >= if (LocalDensity.current.fontScale >= 1.5f) 1000.dp else 840.dp
        // Unfolded: the panes meet at the crease, the gap between them sitting on the hinge.
        val editorAtFold = fold.firstPaneWidth(maxWidth, 280.dp)?.minus(PaneGap / 2)
        val mapAboveFold = tabletop.offset?.takeIf { it >= 160.dp && maxHeight - it >= 160.dp }?.minus(PaneGap / 2)
        // Side and lower panels: the header stays put while everything under it scrolls.
        val panel: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier.meshPageBackground()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!BuildConfig.MAPS_CONFIGURED) {
                        Text(stringResource(R.string.map_unavailable), style = MaterialTheme.typography.bodySmall)
                    }
                    header()
                }
                Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp).padding(bottom = 16.dp)) { details() }
            }
        }
        if (!BuildConfig.MAPS_CONFIGURED) {
            SideEffect { mapInset = 0.dp }
            panel(Modifier.fillMaxSize())
        } else if (editorAtFold != null) {
            SideEffect { mapInset = 0.dp }
            // Editor before the hinge, map after it; the editor is not squeezed into a side column.
            Row(Modifier.fillMaxSize()) {
                panel(Modifier.width(editorAtFold).fillMaxHeight())
                Spacer(Modifier.width(PaneGap))
                map(Modifier.weight(1f).fillMaxHeight())
            }
        } else if (mapAboveFold != null) {
            SideEffect { mapInset = 0.dp }
            // Tabletop: map on the upper half, controls on the lower, nothing under the crease.
            Column(Modifier.fillMaxSize()) {
                map(Modifier.height(mapAboveFold).fillMaxWidth())
                Spacer(Modifier.height(PaneGap))
                panel(Modifier.weight(1f).fillMaxWidth())
            }
        } else if (wide) {
            SideEffect { mapInset = 0.dp }
            // Tablets and wide windows: the editor first, sized as on iPad; the map takes the larger right side.
            val editorWidth = (maxWidth * 0.34f).coerceIn(340.dp, 420.dp)
            Row(Modifier.fillMaxSize()) {
                panel(Modifier.width(editorWidth).fillMaxHeight())
                map(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            // Phones: the map fills the screen under a floating panel, as on iPhone. Collapsed, the
            // panel is just its header (the prompt, or the verdict); opened, it also holds the
            // points, radio and results, covering the map rather than moving it. A plain overlay
            // instead of BottomSheetScaffold, which was the likely cause of pinch-zoom not working.
            val density = LocalDensity.current
            var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
            var headerHeight by remember { mutableStateOf(0.dp) }
            SideEffect { mapInset = headerHeight + 16.dp }
            val detailsMax = (maxHeight - headerHeight - 88.dp).coerceAtLeast(160.dp)
            // Choosing a point needs the map.
            LaunchedEffect(selecting) { if (selecting != null) expanded = false }
            Box(Modifier.fillMaxSize()) {
                map(Modifier.fillMaxSize())
                // As on iPhone: a deeper shadow, a hairline edge and, in light mode, a cool grey-blue
                // wash over the mesh, which on its own blends into the light map.
                val panelShape = RoundedCornerShape(28.dp)
                val light = MaterialTheme.colorScheme.background.luminance() >= 0.3f
                Column(Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth()
                    .shadow(14.dp, panelShape).clip(panelShape).meshPageBackground()
                    .background(if (light) Color(0.62f, 0.70f, 0.82f, 0.25f) else Color.Transparent)
                    .border(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f), panelShape)
                    .animateContentSize()) {
                    // The handle and header: tap the handle, or drag either, to open or close.
                    Column(Modifier.fillMaxWidth()
                        .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
                        .pointerInput(Unit) {
                            var dragged = 0f
                            detectVerticalDragGestures(onDragStart = { dragged = 0f }, onDragEnd = {
                                if (dragged < -30 * density.density) expanded = true
                                if (dragged > 30 * density.density) expanded = false
                            }) { _, amount -> dragged += amount }
                        }) {
                        Box(Modifier.fillMaxWidth().clickable(onClickLabel = if (expanded) stringResource(R.string.link_profile_collapse) else stringResource(R.string.link_profile_expand)) { expanded = !expanded }
                            .withDescription(stringResource(if (expanded) R.string.link_profile_result_collapse else R.string.link_profile_result_expand)) { desc -> contentDescription = desc },
                            contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
                        Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 14.dp)) {
                            header()
                            if (!expanded && selecting == null && state.result != null && !state.loading && state.error == null) {
                                Button(onClick = { expanded = true }) { Text(stringResource(R.string.link_profile_adjust_antennas_radio)) }
                            }
                        }
                    }
                    if (expanded) {
                        // Open nearly to the top, leaving the back button and a strip of map.
                        Column(Modifier.heightIn(max = detailsMax)
                            .verticalScroll(scroll).padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
                            details()
                        }
                    }
                }
            }
        }
    }
}

/**
 * The sheet's always-visible line: what to do next while points are being placed (a touch & hold
 * on the map places [placing]), then the verdict. Reset sits beside it once a point is placed, so
 * starting over never needs the sheet opened.
 */
@Composable
private fun LinkHeader(state: LinkProfileViewModel.State, selecting: String?, placing: String?, showsElevationNotice: Boolean,
    distanceUnit: DistanceUnit, onCancel: () -> Unit, onRetry: () -> Unit, usesDefaultEquipment: Boolean, onReset: () -> Unit) {
    fun placed(endpoint: String) = state.fields.getValue("Latitude $endpoint").isNotBlank() && state.fields.getValue("Longitude $endpoint").isNotBlank()
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val anyPlaced = listOf("Latitude A", "Longitude A", "Latitude B", "Longitude B").any { state.fields.getValue(it).isNotBlank() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val result = state.result
        when {
            selecting != null && placed(selecting) -> {
                Text(stringResource(R.string.link_profile_choose_new_point_2, selecting), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.link_profile_touch_hold_the_map_to_place_it), color = secondary)
                TextButton(onClick = onCancel) { Text(stringResource(R.string.common_cancel)) }
            }
            !placed("A") || !placed("B") -> {
                Text(stringResource(R.string.link_profile_place_your_points_to_analyze_the_link), style = MaterialTheme.typography.titleMedium)
                if (placing != null) Text(stringResource(R.string.link_profile_touch_hold_the_map_to_place_point, placing), color = secondary)
                if (placing != null && showsElevationNotice) Text(stringResource(R.string.link_profile_placing_a_point_sends_its_coordinates_to_open),
                    style = MaterialTheme.typography.bodySmall, color = secondary)
            }
            // Reopened from Saved Plans: no elevation or analysis until asked for.
            state.awaitingCalculation && result == null -> {
                Text(state.savedResultNote?.asString() ?: stringResource(R.string.link_profile_saved_inputs_no_calculated_result), style = MaterialTheme.typography.titleMedium)
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = ActivityAmber, contentColor = Color.White)) { Text(stringResource(R.string.link_profile_calculate)) }
            }
            state.loading -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.link_profile_analyzing_link), style = MaterialTheme.typography.titleMedium)
            }
            state.error != null -> {
                Text(state.error.asString(), color = MaterialTheme.colorScheme.error)
                Button(onClick = onRetry, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = ActivityAmber, contentColor = Color.White)) { Text(stringResource(R.string.link_profile_try_again)) }
            }
            result != null -> {
                val (title, icon) = verdict(result.result.clearanceStatus)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(icon, null, Modifier.size(22.dp), tint = Color(result.result.clearanceStatus.pathClearance.argb(
                        MaterialTheme.colorScheme.background.luminance() < 0.3f)))
                    Text(title, style = MaterialTheme.typography.titleMedium)
                }
                val distance = formatDistance(result.result.distanceMeters / 1000, distanceUnit)
                val summary = result.result.linkMarginDB?.let {
                    stringResource(R.string.link_profile_margin_and_distance, String.format("%.1f", it), distance)
                } ?: distance
                Text(summary, color = secondary)
                // Still waiting for Calculate, so this is the result saved with the study.
                if (state.awaitingCalculation) Text(stringResource(R.string.link_profile_saved_result_at, java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(result.calculatedAt))),
                    style = MaterialTheme.typography.bodySmall, color = secondary)
                Text(if (usesDefaultEquipment) stringResource(R.string.link_profile_using_default_antenna_and_radio_settings)
                    else stringResource(R.string.link_profile_using_your_antenna_and_radio_settings),
                    style = MaterialTheme.typography.bodySmall, color = secondary)
            }
            else -> Text(stringResource(R.string.link_profile_analyzing_link), style = MaterialTheme.typography.titleMedium)
        }
    }
    if (selecting == null && anyPlaced) {
        // A blue tonal fill keeps Reset subordinate to calculation.
        FilledTonalButton(onClick = onReset, colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
            contentPadding = PaddingValues(horizontal = 12.dp)) {
            Icon(Icons.Filled.Refresh, contentDescription = null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.link_profile_reset))
        }
    }
    }
}

@Composable
private fun verdict(status: ClearanceStatus) = when (status) {
    ClearanceStatus.CLEAR -> stringResource(R.string.link_profile_clear_terrain_path) to Icons.Filled.CheckCircle
    ClearanceStatus.MARGINAL -> stringResource(R.string.link_profile_marginal_clearance) to Icons.Filled.Error
    ClearanceStatus.PARTIAL_OBSTRUCTION -> stringResource(R.string.link_profile_partially_obstructed) to Icons.Filled.Contrast
    ClearanceStatus.BLOCKED -> stringResource(R.string.link_profile_blocked_by_terrain) to Icons.Filled.Block
}

/** The verdict's colour, matching the path: both obstructed statuses read as obstructed. */
private val ClearanceStatus.pathClearance get() = when (this) {
    ClearanceStatus.CLEAR -> PathClearance.CLEAR
    ClearanceStatus.MARGINAL -> PathClearance.MARGINAL
    ClearanceStatus.PARTIAL_OBSTRUCTION, ClearanceStatus.BLOCKED -> PathClearance.OBSTRUCTED
}

/** Everything under the header: the two points, the radio and the full result. */
@Composable
private fun LinkDetails(model: LinkProfileViewModel, state: LinkProfileViewModel.State, distanceUnit: DistanceUnit, analyzerHost: String?,
    onMove: (String) -> Unit, onOpenSaved: () -> Unit, onCoverage: (String) -> Unit) {
    var customizing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Read state so Save enables as soon as both points are placed.
        org.nodescope.android.feature.candidatesites.SavedStudyActions(
            snapshot = { state.fields.let { model.savedSnapshot() } }, didSave = { model.savedStudy = it; model.markClean() }, onOpen = onOpenSaved,
            suggestedPlanID = model.suggestedPlanID)
        listOf("A", "B").forEach { endpoint -> PointCard(model, state, endpoint, distanceUnit, analyzerHost, onMove, onCoverage) }
        Card(Modifier.fillMaxWidth(), colors = meshCardColors()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.link_profile_radio_settings), style = MaterialTheme.typography.titleMedium)
                // Editing a value below clears the selected preset.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinkProfileViewModel.selectablePresets.forEach { (key, label) ->
                        FilterChip(selected = state.preset == key, onClick = { model.preset(key) }, label = { Text(stringResource(label)) })
                    }
                }
                if (LinkProfileViewModel.selectablePresets.none { (key, _) -> key == state.preset }) {
                    org.nodescope.android.feature.coverage.CoverageRadioPreset.preset(state.preset)?.let { preset ->
                        Text(preset.title.asString(), style = MaterialTheme.typography.titleSmall)
                    }
                }
                state.radioDefaultLabel?.let { label ->
                    Text(stringResource(label), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { customizing = !customizing }) {
                    Text(when {
                        customizing -> stringResource(R.string.link_profile_hide_radio_values)
                        state.preset == "Custom" -> stringResource(R.string.link_profile_customize_radio_edited)
                        else -> stringResource(R.string.link_profile_customize_radio)
                    })
                }
                if (customizing) LinkProfileViewModel.presetKeys.forEach { key -> ProfileField(key, state.fields.getValue(key)) { model.edit(key, it) } }
            }
        }
        state.result?.let { ProfileResult(it, distanceUnit) }
        Text(stringResource(R.string.link_profile_planning_estimates_only_terrain_does_not_account_for),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * One endpoint: its name (the known node, or a dropped pin), ground elevation and antenna height.
 * Tapping opens the antenna settings, moving the point, and typed coordinates.
 */
@Composable
private fun PointCard(model: LinkProfileViewModel, state: LinkProfileViewModel.State, endpoint: String, distanceUnit: DistanceUnit, analyzerHost: String?, onMove: (String) -> Unit, onCoverage: (String) -> Unit) {
    var expanded by androidx.compose.runtime.saveable.rememberSaveable(endpoint) { mutableStateOf(false) }
    // Without a map, typing is the only way to place a point.
    var coordinatesShown by androidx.compose.runtime.saveable.rememberSaveable(endpoint) { mutableStateOf(!BuildConfig.MAPS_CONFIGURED) }
    val placed = state.fields.getValue("Latitude $endpoint").isNotBlank() && state.fields.getValue("Longitude $endpoint").isNotBlank()
    val meters = state.fields.getValue("Height $endpoint (m)").parseDecimalInput() ?: 0.0
    val elevation = state.elevations[endpoint]
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Card(Modifier.fillMaxWidth(), colors = meshCardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val expansionState = stringResource(if (expanded) R.string.link_profile_expanded else R.string.link_profile_collapsed)
            Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.semantics(mergeDescendants = true) {
                stateDescription = expansionState
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(28.dp).background(if (endpoint == "A") PointABlue else PointBOrange, androidx.compose.foundation.shape.CircleShape),
                    contentAlignment = Alignment.Center) {
                    Text(endpoint, color = Color.White, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.weight(1f)) {
                    Text(when {
                        !placed -> stringResource(R.string.link_profile_point_not_placed, endpoint)
                        else -> state.names[endpoint] ?: stringResource(R.string.link_profile_dropped_pin_2)
                    }, style = MaterialTheme.typography.titleMedium)
                    val ground = when {
                        elevation?.loading == true -> stringResource(R.string.link_profile_ground_elevation_loading)
                        elevation?.meters != null -> stringResource(R.string.link_profile_ground_elevation, formatProfileHeight(elevation.meters, distanceUnit))
                        placed -> stringResource(R.string.link_profile_ground_elevation_unavailable)
                        else -> null
                    }
                    Text(listOfNotNull(ground, stringResource(R.string.link_profile_antenna, formatProfileHeight(meters, distanceUnit))).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = secondary)
                    org.nodescope.android.core.design.reportedAntennaSourceText(
                        height = endpoint in state.reportedHeights, gain = endpoint in state.reportedGains,
                    )?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = secondary) }
                }
                Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null)
            }
            if (expanded) {
                ProfileHeightControl(endpoint, meters, distanceUnit) { model.edit("Height $endpoint (m)", it.toString()) }
                val height = state.fields.getValue("Height $endpoint (m)").parseDecimalInput()?.takeIf { it.isFinite() && it >= 0 }
                val total = elevation?.meters?.let { ground -> height?.let { ground + it } }
                Text(stringResource(R.string.link_profile_total_height, total?.let { formatProfileHeight(it, distanceUnit) } ?: "—"), style = MaterialTheme.typography.bodyMedium)
                AntennaPresetMenu(state.fields.getValue("Gain $endpoint (dBi)").parseDecimalInput()) {
                    model.edit("Gain $endpoint (dBi)", it.toString())
                }
                org.nodescope.android.core.design.ReportedRepeaterAntennaControl(
                    state.selections[endpoint]?.takeIf { it.analyzerHost == analyzerHost },
                    load = model::repeaterMetadata,
                    applyHeight = { height, source -> model.applyReportedHeight(endpoint, height, source) },
                    applyGain = { gain, source -> model.applyReportedGain(endpoint, gain, source) },
                )
                listOf("Gain $endpoint (dBi)", "Loss $endpoint (dB)").forEach { key -> ProfileField(key, state.fields.getValue(key)) { model.edit(key, it) } }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (BuildConfig.MAPS_CONFIGURED) Button(onClick = { onMove(endpoint) }) { Text(if (placed) stringResource(R.string.link_profile_choose_new_point_3) else stringResource(R.string.link_profile_choose_on_map)) }
                    Button(onClick = { coordinatesShown = !coordinatesShown }) { Text(if (coordinatesShown) stringResource(R.string.link_profile_hide_coordinates) else stringResource(R.string.link_profile_enter_coordinates)) }
                }
                if (placed) Button(onClick = { onCoverage(endpoint) }, enabled = model.coverageSeed(endpoint) != null) {
                    Text(stringResource(R.string.link_profile_estimate_coverage_from_here))
                }
                if (coordinatesShown) listOf("Latitude $endpoint", "Longitude $endpoint").forEach { key -> ProfileField(key, state.fields.getValue(key)) { model.edit(key, it) } }
            }
        }
    }
}

@Composable
private fun ProfileField(key: String, value: String, edit: (String) -> Unit) {
    val label = profileFieldLabel(key).asString()
    OutlinedTextField(value, edit, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text), modifier = Modifier.fillMaxWidth())
}


@Composable
private fun ProfileResult(analysis: LinkAnalysis, distanceUnit: DistanceUnit) {
    val result = analysis.result
    fun dB(value: Double, digits: Int = 1) = String.format("%.${digits}f", value)
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = meshCardColor().copy(alpha = 1f))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TerrainChart(analysis, distanceUnit)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MetricRow(stringResource(R.string.link_profile_distance), formatDistance(result.distanceMeters / 1000, distanceUnit))
                MetricRow(stringResource(R.string.link_profile_initial_bearing), stringResource(R.string.link_profile_true, dB(analysis.bearing, 0)))
                MetricRow(stringResource(R.string.link_profile_free_space_path_loss), stringResource(R.string.link_profile_db, dB(result.freeSpacePathLossDB)))
                MetricRow(stringResource(R.string.link_profile_diffraction_loss), stringResource(R.string.link_profile_db, dB(result.peakDiffractionLossDB)))
                MetricRow(stringResource(R.string.link_profile_total_path_loss), stringResource(R.string.link_profile_db, dB(result.totalPathLossDB)))
                result.receivePowerDBm?.let { MetricRow(stringResource(R.string.link_profile_predicted_receive_level), stringResource(R.string.link_profile_dbm, dB(it))) }
                result.linkMarginDB?.let { MetricRow(stringResource(R.string.link_profile_link_margin), stringResource(R.string.link_profile_db, dB(it)), GlossaryTerm.LINK_MARGIN) }
                MetricRow(stringResource(R.string.link_profile_worst_fresnel_clearance), stringResource(R.string.link_profile_value_2, dB(result.worstClearancePercent, 0)), GlossaryTerm.CLEARANCE)
                MetricRow(stringResource(R.string.link_profile_terrain_source), stringResource(R.string.link_profile_copernicus_glo_90_open_meteo))
                MetricRow(stringResource(R.string.link_profile_calculated), DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(analysis.calculatedAt)))
            }
            HorizontalDivider()
            Text(stringResource(R.string.link_profile_assumptions), style = MaterialTheme.typography.titleSmall)
            val request = analysis.request
            Text(request.linkBudget?.let { budget ->
                stringResource(R.string.link_profile_budget_assumptions, dB(budget.transmitPowerDBm), dB(budget.gainADB),
                    dB(budget.gainBDB), dB(budget.lossADB), dB(budget.lossBDB), dB(budget.receiverSensitivityDBm))
            } ?: stringResource(R.string.link_profile_no_complete_link_budget_was_supplied), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.link_profile_model_v, LinkProfileEngine.ENGINE_ID, LinkProfileEngine.ENGINE_VERSION), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            TextButton(onClick = { uri.openUri("https://open-meteo.com/en/docs/elevation-api") }) { Text(stringResource(R.string.link_profile_terrain_data_attribution)) }
        }
    }
}

/** A label/value row as on iOS: secondary label, value aligned to the trailing edge. */
@Composable
private fun MetricRow(label: String, value: String, learn: GlossaryTerm? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        if (learn != null) LearnLabel(label, learn, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

// This terrain-profile renderer is adapted from MeshCore One by Avi0n, via NodeScope iOS:
// https://github.com/Avi0n/MeshCoreOne
// Upstream commit: 9fba8e45ca14c38f4ed20e5ede157944fa1c246d
// Source: MC1/Views/Tools/LineOfSight/TerrainProfileCanvas.swift and
// MC1/Views/Tools/LineOfSight/ChartCoordinateSpace.swift
// Licensed under GNU GPL v3.0. Modified for NodeScope's analysis types,
// styling, accessibility, endpoint-only workflow, and adaptive layouts.
private class ChartSample(val distanceMeters: Double, val terrainMeters: Double, val lineOfSightMeters: Double, val fresnelRadiusMeters: Double) {
    val fresnelTop get() = lineOfSightMeters + fresnelRadiusMeters
    val fresnelBottom get() = lineOfSightMeters - fresnelRadiusMeters
    val fresnelTop60 get() = lineOfSightMeters + fresnelRadiusMeters * 0.6
    val fresnelBottom60 get() = lineOfSightMeters - fresnelRadiusMeters * 0.6
    /** Fresnel bands stop at the ground rather than being drawn through it. */
    val visibleFresnelBottom get() = terrainMeters.coerceAtLeast(fresnelBottom).coerceAtMost(fresnelTop)
    val visibleFresnelBottom60 get() = terrainMeters.coerceAtLeast(fresnelBottom60).coerceAtMost(fresnelTop60)
    val isObstructed get() = terrainMeters > fresnelBottom60
}

private val TerrainBrown = Color(0xFFA2845E)
private val FresnelTeal = Color(0xFF30B0C7)
private val PointABlue = Color(0xFF007AFF)
private val PointBOrange = Color(0xFFFF9500)

@Composable
private fun TerrainChart(analysis: LinkAnalysis, distanceUnit: DistanceUnit) {
    val points = analysis.terrain.points
    val request = analysis.request
    val length = analysis.result.distanceMeters
    val stretches = remember(analysis) { LinkProfileEngine.clearanceStretches(request) }
    val samples = remember(analysis) {
        val start = points.first().elevationMeters + request.heightAMeters
        val end = points.last().elevationMeters + request.heightBMeters
        points.map { point ->
            val a = point.distanceMeters
            val b = (length - a).coerceAtLeast(0.0)
            ChartSample(a, point.elevationMeters + LinkProfileEngine.earthBulge(a, b, request.refractionK),
                start + (if (length > 0) a / length else 0.0) * (end - start), LinkProfileEngine.fresnelRadius(request.frequencyMHz, a, b))
        }
    }
    // The terrain sets the floor; the Fresnel zone's top sets the ceiling, with headroom for both.
    val minimum = samples.minOf { it.terrainMeters }
    val maximum = samples.maxOf { it.fresnelTop }
    val span = maxOf(10.0, maximum - minimum)
    val low = minimum - span * 0.12
    val high = maximum + span * 0.2
    val xMax = maxOf(1.0, samples.last().distanceMeters)
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.3f
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val axisStyle = TextStyle(fontSize = 9.sp, color = secondary)
    val markerStyle = TextStyle(fontSize = 8.sp, fontWeight = FontWeight.Bold, color = Color.White)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        LearnLabel(stringResource(R.string.link_profile_terrain_profile), GlossaryTerm.FRESNEL_ZONE, style = MaterialTheme.typography.titleSmall)
        Canvas(Modifier.fillMaxWidth().height(240.dp).withDescription(stringResource(R.string.link_profile_chart_description,
            formatDistance(length / 1000, distanceUnit), analysis.result.worstClearancePercent.roundToInt())) { desc -> contentDescription = desc }) {
            val left = 42.dp.toPx(); val right = 14.dp.toPx(); val top = 22.dp.toPx(); val bottom = 28.dp.toPx()
            val plotWidth = (size.width - left - right).coerceAtLeast(1f)
            val plotHeight = (size.height - top - bottom).coerceAtLeast(1f)
            fun point(x: Double, y: Double) = Offset(left + plotWidth * (x / xMax).toFloat(), size.height - bottom - plotHeight * ((y - low) / (high - low)).toFloat())
            fun line(value: (ChartSample) -> Double) = Path().apply {
                samples.forEachIndexed { index, sample -> point(sample.distanceMeters, value(sample)).let { if (index == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
            }
            fun band(upper: (ChartSample) -> Double, lower: (ChartSample) -> Double) = line(upper).apply {
                samples.asReversed().forEach { sample -> point(sample.distanceMeters, lower(sample)).let { lineTo(it.x, it.y) } }
                close()
            }
            val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()))
            // Grid with elevation labels (left) and distance labels (below), in the app's units.
            for (index in 0..4) {
                val y = low + (high - low) * index / 4
                drawLine(secondary.copy(alpha = 0.22f), point(0.0, y), point(xMax, y), 0.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
                val height = profileDisplayHeight(y, distanceUnit).toInt()
                val label = measurer.measure(if (index == 4) "$height ${if (distanceUnit.usesFeet) "ft" else "m"}" else "$height", axisStyle)
                val at = point(0.0, y)
                drawText(label, topLeft = Offset(at.x - label.size.width - 3.dp.toPx(), at.y - label.size.height / 2f))
            }
            for (index in 0..4) {
                val x = xMax * index / 4
                val distance = if (distanceUnit.usesMiles) x / 1_609.344 else x / 1_000
                val number = String.format("%.${if (xMax < 10_000) 1 else 0}f", distance)
                val label = measurer.measure(if (index == 4) "$number ${if (distanceUnit.usesMiles) "mi" else "km"}" else number, axisStyle)
                val at = point(x, low)
                val textLeft = (at.x - label.size.width / 2f).coerceIn(0f, size.width - label.size.width)
                drawText(label, topLeft = Offset(textLeft, at.y + 2.dp.toPx()))
            }
            // Fresnel zone: the full zone faint, the 60% band stronger, both stopping at the ground.
            drawPath(band({ it.fresnelTop }, { it.visibleFresnelBottom }), FresnelTeal.copy(alpha = 0.2f))
            drawPath(band({ it.fresnelTop60 }, { it.visibleFresnelBottom60 }), FresnelTeal.copy(alpha = 0.42f))
            drawPath(line { it.fresnelTop }, FresnelTeal.copy(alpha = 0.65f), style = Stroke(1.dp.toPx(), pathEffect = dash))
            drawPath(line { it.fresnelBottom }, FresnelTeal.copy(alpha = 0.65f), style = Stroke(1.dp.toPx(), pathEffect = dash))
            // Terrain.
            val terrain = line { it.terrainMeters }
            drawPath(Path().apply {
                addPath(terrain)
                point(xMax, low).let { lineTo(it.x, it.y) }
                point(0.0, low).let { lineTo(it.x, it.y) }
                close()
            }, TerrainBrown.copy(alpha = 0.35f))
            drawPath(terrain, TerrainBrown, style = Stroke(1.dp.toPx()))
            // Terrain reaching into the 60% zone.
            val obstructedRed = Color(PathClearance.OBSTRUCTED.argb(dark))
            samples.filter { it.isObstructed }.forEach { drawCircle(obstructedRed, 2.5.dp.toPx(), point(it.distanceMeters, it.terrainMeters)) }
            // Line of sight dashed and coloured by clearance, as on the map.
            val sightStart = samples.first().lineOfSightMeters
            val sightEnd = samples.last().lineOfSightMeters
            fun sight(meters: Double) = sightStart + (meters / xMax).coerceIn(0.0, 1.0) * (sightEnd - sightStart)
            // One dash pattern along the whole line, so the dashes run on across colour changes.
            val sightDash = floatArrayOf(5.dp.toPx(), 3.dp.toPx())
            stretches.forEach { stretch ->
                val phase = (point(stretch.startMeters, 0.0).x - point(0.0, 0.0).x) % (sightDash[0] + sightDash[1])
                drawLine(Color(stretch.clearance.argb(dark)), point(stretch.startMeters, sight(stretch.startMeters)),
                    point(stretch.endMeters, sight(stretch.endMeters)), 2.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(sightDash, phase))
            }
            // Antenna masts from the ground to the line of sight, lettered as on the map.
            listOf(Triple("A", samples.first(), PointABlue), Triple("B", samples.last(), PointBOrange)).forEach { (name, sample, color) ->
                val ground = point(sample.distanceMeters, sample.terrainMeters)
                val antenna = point(sample.distanceMeters, sample.lineOfSightMeters)
                drawLine(color, ground, antenna, 2.dp.toPx())
                drawCircle(color, 7.dp.toPx(), antenna)
                val label = measurer.measure(name, markerStyle)
                drawText(label, topLeft = Offset(antenna.x - label.size.width / 2f, antenna.y - label.size.height / 2f))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            ChartLegend(TerrainBrown, stringResource(R.string.link_profile_terrain))
            ChartLegend(FresnelTeal.copy(alpha = 0.55f), stringResource(R.string.link_profile_fresnel_zone))
            // The line of sight's three clearances, matching the map.
            PathClearance.entries.forEach { ClearanceSwatch(Color(it.argb(dark)), it.title) }
        }
    }
}

@Composable
private fun ChartLegend(color: Color, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(18.dp, 4.dp).background(color, RoundedCornerShape(2.dp)))
        Text(title, style = MaterialTheme.typography.bodySmall)
    }
}

/** Slider range and one-unit increments match iOS; switching units never rewrites the input. */
@Composable
internal fun ProfileHeightControl(endpoint: String, meters: Double, unit: DistanceUnit, onMetersChanged: (Double) -> Unit) {
    val presets = listOf(CoverageHeightPreset.HANDHELD, CoverageHeightPreset.VEHICLE,
        CoverageHeightPreset.ROOFTOP, CoverageHeightPreset.MAST, CoverageHeightPreset.TOWER)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        presets.forEach { preset ->
            FilterChip(selected = CoverageHeightPreset.matching(meters, presets) == preset,
                onClick = {
                    val value = if (unit.usesFeet)
                        profileHeightMeters(profileDisplayHeight(preset.meters, unit).roundToInt().toDouble(), unit)
                    else preset.meters
                    onMetersChanged(value)
                }, label = { Text(stringResource(R.string.link_profile_value, preset.title.asString(), formatProfileHeight(preset.meters, unit))) })
        }
    }
    val maximum = profileHeightMaximum(unit)
    val displayed = profileDisplayHeight(meters, unit)
    Text(stringResource(R.string.link_profile_additional_antenna_height, endpoint, formatProfileHeight(meters, unit)), style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = displayed.toFloat().coerceIn(0f, maximum),
        onValueChange = { onMetersChanged(profileHeightMeters(it.roundToInt().toDouble(), unit)) },
        valueRange = 0f..maximum,
        steps = maximum.toInt() - 1,
        modifier = Modifier.fillMaxWidth().withDescription(stringResource(R.string.link_profile_additional_antenna_height_2, endpoint)) { description ->
            contentDescription = description
            stateDescription = formatProfileHeight(meters, unit)
        },
    )
    var exact by remember(unit) { mutableStateOf(profileDisplayHeight(meters, unit).toString()) }
    var editingExact by remember { mutableStateOf(false) }
    LaunchedEffect(meters, unit, editingExact) {
        if (!editingExact) exact = profileDisplayHeight(meters, unit).toString()
    }
    OutlinedTextField(value = exact, onValueChange = { text ->
        exact = text
        text.parseDecimalInput()?.takeIf { it.isFinite() && it >= 0 }?.let {
            onMetersChanged(profileHeightMeters(it, unit))
        }
    }, label = { Text(stringResource(R.string.link_profile_above_ground, if (unit.usesFeet) "ft" else "m")) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        textStyle = TextStyle(fontFamily = MonaspaceNeon), modifier = Modifier.fillMaxWidth()
            .onFocusChanged { editingExact = it.isFocused })
}
