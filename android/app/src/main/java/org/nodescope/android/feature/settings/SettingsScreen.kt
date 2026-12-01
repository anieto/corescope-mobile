package org.nodescope.android.feature.settings

import org.nodescope.android.core.design.UiText

import androidx.compose.ui.platform.LocalResources
import org.nodescope.android.core.design.withDescription
import androidx.compose.ui.platform.LocalContext
import org.nodescope.android.feature.learn.*
import org.nodescope.android.core.design.meshCardColors
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.nodescope.android.BuildConfig
import org.nodescope.android.R
import org.nodescope.android.core.design.*
import org.nodescope.android.core.network.LiveConnection
import org.nodescope.android.core.storage.*

private sealed interface SourceStatus {
    data object Connecting : SourceStatus
    data object Connected : SourceStatus
    data class Failed(val message: String) : SourceStatus
}

/** iOS `SettingsScreen`: appearance, analyzer source, connection and diagnostics, storage, about. */
@Composable
fun SettingsScreen(
    preferences: AppPreferences, connection: LiveConnection, sessionError: UiText?, sourceChangedAt: Long?,
    onAppearance: (Appearance) -> Unit, onSource: () -> Unit, onDiagnostics: () -> Unit, onStorage: () -> Unit,
    onAbout: () -> Unit, onGlossary: () -> Unit, onMapLab: () -> Unit, onSupport: (() -> Unit)? = null,
    onDistanceUnit: (DistanceUnit) -> Unit = {},
    onBackgroundTexture: (Boolean) -> Unit = {},
    /** Shows this build's highlights again; null hides the row. */
    whatsNewVersion: String? = null, onWhatsNew: () -> Unit = {},
    onAccount: (() -> Unit)? = null, accountSourceName: String? = null,
    onRoaming: (() -> Unit)? = null,
) {
    val resources = LocalResources.current
    // After an analyzer change, report whether the new source connects (as iOS does).
    var status by remember { mutableStateOf<SourceStatus?>(null) }
    val currentConnection by rememberUpdatedState(connection)
    val currentError by rememberUpdatedState(sessionError)
    LaunchedEffect(sourceChangedAt) {
        val changedAt = sourceChangedAt ?: return@LaunchedEffect
        if (System.currentTimeMillis() - changedAt > 8_000) return@LaunchedEffect
        status = SourceStatus.Connecting
        while (System.currentTimeMillis() - changedAt < 8_000) {
            if (currentConnection == LiveConnection.LIVE) { status = SourceStatus.Connected; delay(2_000); status = null; return@LaunchedEffect }
            currentError?.let { status = SourceStatus.Failed(resources.getString(R.string.settings_couldn_t_connect, it.resolve(resources))); delay(4_000); status = null; return@LaunchedEffect }
            delay(100)
        }
        status = SourceStatus.Failed(resources.getString(R.string.settings_couldn_t_connect_to, preferences.host))
        delay(4_000)
        status = null
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.settings), style = MaterialTheme.typography.headlineLarge)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(7.dp).background(statusAccent(connection == LiveConnection.LIVE), CircleShape))
                        Text(connectionLabel(connection, stringResource(R.string.settings_analyzer_connected)), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                Panel(stringResource(R.string.settings_display), Icons.Outlined.Contrast) {
                    CaptionedChoice(stringResource(R.string.settings_appearance)) {
                        AdaptiveChoiceRow(Appearance.entries, preferences.appearance, label = { mode ->
                            stringResource(when (mode) { Appearance.SYSTEM -> R.string.system; Appearance.LIGHT -> R.string.light; Appearance.DARK -> R.string.dark })
                        }, onSelect = onAppearance)
                    }
                    CaptionedChoice(stringResource(R.string.settings_units)) {
                        AdaptiveChoiceRow(DistanceUnit.entries, preferences.distanceUnit, label = { unit ->
                            stringResource(when (unit) {
                                DistanceUnit.IMPERIAL -> R.string.settings_units_us
                                DistanceUnit.UK -> R.string.settings_units_uk
                                DistanceUnit.METRIC -> R.string.settings_units_metric
                            })
                        }, onSelect = onDistanceUnit)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_background_texture), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.settings_show_decorative_lines_and_nodes), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = preferences.backgroundTexture, onCheckedChange = onBackgroundTexture,
                            modifier = Modifier.withDescription(stringResource(R.string.settings_background_texture)) { description -> contentDescription = description })
                    }
                    val context = LocalContext.current
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_term_explanations), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.settings_show_beside_terms_like_snr_and_hops), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = org.nodescope.android.feature.learn.LearnSettings.showsExplanations(context),
                            onCheckedChange = { org.nodescope.android.feature.learn.LearnSettings.setShowsExplanations(context, it) },
                            modifier = Modifier.withDescription(stringResource(R.string.settings_term_explanations)) { description -> contentDescription = description })
                    }
                }
            }
            item {
                // Options that only change the live map (iOS Settings → Live Map).
                val context = LocalContext.current
                Panel(stringResource(R.string.settings_live_map), Icons.Outlined.Map) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_group_nearby_nodes), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.settings_combine_close_nodes_into_numbered_bubbles_when_zoomed),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = org.nodescope.android.feature.map.LiveMapSettings.groupsNodes(context),
                            onCheckedChange = { org.nodescope.android.feature.map.LiveMapSettings.setGroupsNodes(context, it) },
                            modifier = Modifier.withDescription(stringResource(R.string.settings_group_nearby_nodes)) { description -> contentDescription = description })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.settings_realistic_propagation), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.settings_collect_a_packet_s_reports_from_different_observers),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = org.nodescope.android.feature.map.LiveMapSettings.realisticPropagation(context),
                            onCheckedChange = { org.nodescope.android.feature.map.LiveMapSettings.setRealisticPropagation(context, it) },
                            modifier = Modifier.withDescription(stringResource(R.string.settings_realistic_propagation)) { description -> contentDescription = description })
                    }
                }
            }
            item {
                Panel(stringResource(R.string.settings_analyzer), Icons.Outlined.Dns) {
                    NavigationRow(stringResource(R.string.settings_choose_source), preferences.homeHost, Icons.Outlined.Hub, onSource)
                    onRoaming?.let {
                        NavigationRow(stringResource(R.string.roaming_title), stringResource(R.string.roaming_subtitle), Icons.Outlined.Map, it)
                    }
                    if (onAccount != null) {
                        val context = LocalContext.current
                        val hasSession = runCatching {
                            org.nodescope.android.core.network.CoreScopeAccountClient.forSource(context, preferences.host).hasSession
                        }.getOrDefault(false)
                        NavigationRow(stringResource(R.string.app_corescope_account),
                            stringResource(if (hasSession) R.string.settings_manage_corescope_account else R.string.explore_sign_in),
                            Icons.Outlined.AccountCircle, onAccount, sourceName = accountSourceName ?: preferences.host)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val live = connection == LiveConnection.LIVE
                        Box(Modifier.size(32.dp).background((statusAccent(live)).copy(alpha = 0.14f), MaterialTheme.shapes.small),
                            contentAlignment = Alignment.Center) {
                            Icon(if (live) Icons.Outlined.CheckCircle else Icons.Outlined.SyncProblem, null, Modifier.size(18.dp), tint = statusAccent(live))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(when (connection) {
                                LiveConnection.LIVE -> stringResource(R.string.settings_connected); LiveConnection.CONNECTING -> stringResource(R.string.settings_connecting)
                                LiveConnection.RECONNECTING -> stringResource(R.string.settings_reconnecting); LiveConnection.PAUSED -> stringResource(R.string.settings_paused)
                            }, style = MaterialTheme.typography.titleSmall)
                            Text(sessionError?.asString() ?: when (connection) {
                                LiveConnection.LIVE -> stringResource(R.string.settings_receiving_live_updates)
                                LiveConnection.CONNECTING -> stringResource(R.string.settings_opening_the_live_connection)
                                LiveConnection.RECONNECTING -> stringResource(R.string.settings_trying_to_restore_live_updates)
                                LiveConnection.PAUSED -> stringResource(R.string.settings_live_updates_are_paused)
                            }, style = MaterialTheme.typography.labelMedium,
                                color = if (sessionError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    LearnLabel(stringResource(R.string.settings_choose_the_network_you_want_to_explore), GlossaryTerm.ANALYZER, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NavigationRow(stringResource(R.string.settings_analyzer_diagnostics), stringResource(R.string.settings_check_connection_and_features), Icons.Outlined.HealthAndSafety, onDiagnostics)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NavigationRow(stringResource(R.string.settings_cache_storage), stringResource(R.string.settings_review_or_clear_downloaded_data), Icons.Outlined.SdStorage, onStorage)
                }
            }
            item {
                Panel(stringResource(R.string.settings_help_support), Icons.Outlined.HelpOutline) {
                    whatsNewVersion?.let { version ->
                        NavigationRow(stringResource(R.string.settings_what_s_new), stringResource(R.string.settings_highlights_in_version, version), Icons.Outlined.AutoAwesome, onWhatsNew)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    NavigationRow(stringResource(R.string.settings_about_how_to_use), stringResource(R.string.settings_nodescope_field_guide), Icons.Outlined.Info, onAbout)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NavigationRow(stringResource(R.string.settings_glossary), stringResource(R.string.settings_what_the_terms_in_nodescope_mean), Icons.AutoMirrored.Outlined.MenuBook, onGlossary)
                    onSupport?.let { open ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NavigationRow(stringResource(R.string.settings_support_development), stringResource(R.string.settings_buy_me_a_coffee), Icons.Outlined.Favorite, open, external = true)
                    }
                }
            }
            if (BuildConfig.DEBUG) item {
                TextButton(onClick = onMapLab) { Icon(Icons.Outlined.Science, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.map_lab)) }
            }
        }
        AnimatedVisibility(status != null, Modifier.align(Alignment.BottomCenter).padding(horizontal = 20.dp, vertical = 16.dp)) {
            val shown = status
            val (icon, text, tone) = when (shown) {
                is SourceStatus.Failed -> Triple(Icons.Outlined.ErrorOutline, shown.message, MaterialTheme.colorScheme.error)
                SourceStatus.Connected -> Triple(Icons.Outlined.CheckCircle, stringResource(R.string.settings_connected_to, preferences.host), statusAccent(true))
                else -> Triple(Icons.Outlined.Sync, stringResource(R.string.settings_connecting_to, preferences.host), MaterialTheme.colorScheme.primary)
            }
            Surface(shape = MaterialTheme.shapes.large, shadowElevation = 6.dp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (shown == SourceStatus.Connecting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(icon, null, tint = tone)
                    Text(text, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun Panel(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    CardRow {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        content()
    }
}

/** A small title above a choice row, kept closer to its row than the panel's spacing. */
@Composable
private fun CaptionedChoice(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun CardRow(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = meshCardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
    }
}

@Composable
fun NavigationRow(title: String, value: String, icon: ImageVector, onClick: () -> Unit, external: Boolean = false,
    /** A short tag after the title, such as "Beta", in a capsule as on iOS. */
    badge: String? = null, sourceName: String? = null, iconBadgeColor: Color? = null) {
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).clickable(onClick = onClick).heightIn(min = 56.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val iconBackground = iconBadgeColor ?: MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
        val iconShape = if (iconBadgeColor == null) MaterialTheme.shapes.small else CircleShape
        Box(Modifier.size(32.dp).background(iconBackground, iconShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(18.dp),
                tint = if (iconBadgeColor == null) MaterialTheme.colorScheme.primary else Color.White)
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall)
                if (badge != null) Text(badge,
                    Modifier.background(MaterialTheme.colorScheme.surfaceVariant, androidx.compose.foundation.shape.CircleShape)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (sourceName != null) {
                Text(sourceName, style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonaspaceNeon),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // A link that leaves the app says so instead of implying another screen.
        Icon(if (external) Icons.AutoMirrored.Outlined.OpenInNew else Icons.Outlined.ChevronRight, if (external) stringResource(R.string.settings_opens_in_your_browser) else null,
            Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

