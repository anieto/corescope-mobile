package org.nodescope.android.feature.roaming

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.nodescope.android.R
import org.nodescope.android.app.AppViewModel
import org.nodescope.android.core.design.MeshModalBottomSheet
import org.nodescope.android.core.design.UiText
import org.nodescope.android.core.model.*
import org.nodescope.android.core.storage.AppPreferences
import org.nodescope.android.feature.map.LocationResult
import org.nodescope.android.feature.map.currentLocation
import org.nodescope.android.feature.map.hasLocationPermission
import org.nodescope.android.feature.onboarding.CommunitySourceRow
import java.util.Locale

private data class DirectoryRegion(val country: String?, val subdivision: String?) {
    fun label(locale: Locale, other: String): String = listOfNotNull(
        country?.let { Locale.forLanguageTag("und-$it").getDisplayCountry(locale).ifBlank { it } } ?: other, subdivision,
    ).joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeshRoamingScreen(model: AppViewModel, preferences: AppPreferences) {
    val sources by model.sources.collectAsStateWithLifecycle()
    val saving by model.saving.collectAsStateWithLifecycle()
    val error by model.roamingError.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val locale = LocalConfiguration.current.locales[0]
    val coroutine = rememberCoroutineScope()
    val other = stringResource(R.string.roaming_other)
    var mode by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var homeQuery by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedHost by remember { mutableStateOf<AnalyzerSource?>(null) }
    var location by remember { mutableStateOf<Coordinate?>(null) }
    var locating by remember { mutableStateOf(false) }
    var homeSheet by rememberSaveable { mutableStateOf(false) }
    var localError by rememberSaveable { mutableIntStateOf(0) }
    var allowed by remember { mutableStateOf(hasLocationPermission(context)) }
    var permissionRequested by rememberSaveable { mutableStateOf(false) }
    val travel = preferences.roamingTravel

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = hasLocationPermission(context) }

    fun locate(nearest: Boolean) {
        locating = true
        localError = 0
        coroutine.launch {
            try {
                val fix = currentLocation(context, useCached = false) as? LocationResult.Found
                if (fix == null) {
                    localError = R.string.roaming_location_unavailable
                } else if (nearest) {
                    location = fix.coordinate
                } else if (!model.setApproximateRoamingHome(
                    RoamingFix(fix.coordinate, fix.accuracyMeters), context.getString(R.string.roaming_approximate_home),
                )) {
                    localError = R.string.roaming_home_unavailable
                }
            } finally {
                locating = false
            }
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted || hasLocationPermission(context)
        if (allowed && mode == 0) locate(nearest = true)
    }

    val term = query.trim()
    val entries = remember(sources, term, locale, other) {
        sources.flatMap { source ->
            val matchesSource = term.isEmpty() || listOf(source.name, source.host).any { it.contains(term, true) }
            val areas = source.serviceAreas.orEmpty()
            val regions = if (areas.isEmpty()) {
                val region = DirectoryRegion(source.country, null)
                listOf(region).filter { matchesSource || it.label(locale, other).contains(term, true) }
            } else {
                areas.mapNotNull { area ->
                    val region = DirectoryRegion(area.country, area.subdivisionName ?: area.subdivision)
                    val labels = listOfNotNull(region.label(locale, other), area.country, area.subdivision) + area.metros.map { it.name }
                    region.takeIf { matchesSource || labels.any { label -> label.contains(term, true) } }
                }
            }
            regions.distinct().map { it to source }
        }
    }
    val userCountry = AnalyzerSourceChoices.countryCode(Locale.getDefault().country)
    val groups = remember(entries, locale, other, userCountry) {
        val collator = java.text.Collator.getInstance(locale)
        entries.groupBy({ it.first }, { it.second }).entries.sortedWith { first, second ->
            if (userCountry != null && (first.key.country == userCountry) != (second.key.country == userCountry)) {
                if (first.key.country == userCountry) -1 else 1
            } else if ((first.key.country == null) != (second.key.country == null)) {
                if (first.key.country == null) 1 else -1
            } else collator.compare(first.key.label(locale, other), second.key.label(locale, other))
        }
    }
    val nearest = location?.let { coordinate ->
        val ids = entries.mapTo(mutableSetOf()) { it.second.id }
        AnalyzerSourceChoices(sources).nearest(coordinate).filter { it.id in ids }
    }

    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = mode, containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)) {
            Tab(selected = mode == 0, onClick = { mode = 0 }, enabled = !saving,
                text = { Text(stringResource(R.string.roaming_browse)) })
            Tab(selected = mode == 1, onClick = { mode = 1 }, enabled = !saving,
                text = { Text(stringResource(R.string.roaming_suggestions)) })
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (saving) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (localError != 0) item { Text(stringResource(localError), color = MaterialTheme.colorScheme.error) }
            if (error != null) item {
                Text(error!!.asString(), color = MaterialTheme.colorScheme.error)
                selectedHost?.let { source ->
                    TextButton(enabled = !saving, onClick = { model.tryRoamingSource(source, manual = true) }) {
                        Text(stringResource(R.string.retry))
                    }
                }
            }
            if (mode == 0) {
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.roaming_search_sources)) },
                        placeholder = { Text(stringResource(R.string.roaming_search)) },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    )
                    TextButton(enabled = !locating && !saving, onClick = {
                        if (location != null) location = null
                        else if (allowed) locate(nearest = true)
                        else permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    }) {
                        Text(stringResource(if (location == null) R.string.roaming_sort_nearest else R.string.roaming_group_country))
                    }
                    if (term.isEmpty()) {
                        Text(stringResource(R.string.roaming_try_analyzer), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.roaming_browse_description), style = MaterialTheme.typography.bodyMedium)
                    }
                }

                fun LazyListScope.sourceRows(section: String, rows: List<AnalyzerSource>, country: String?) {
                    items(rows, key = { "$section:${it.id}" }) { source ->
                        val key = "$section:${source.id}"
                        val isActive = source.host.equals(preferences.host, true)
                        val actions: (@Composable () -> Unit)? = if (expanded == key && !isActive) {
                            {
                                if (source.host.equals(preferences.homeHost, true) && preferences.visitingHost != null) {
                                    Button(enabled = !saving, onClick = model::returnFromRoaming) {
                                        Text(stringResource(R.string.roaming_return, source.name))
                                    }
                                } else {
                                    Button(enabled = !saving, onClick = {
                                        selectedHost = source
                                        model.tryRoamingSource(source, manual = true)
                                    }) { Text(stringResource(R.string.roaming_try_temporarily)) }
                                }
                            }
                        } else null
                        CommunitySourceRow(
                            source, preferences.host, saving || isActive, { expanded = if (expanded == key) null else key },
                            model.sourceIcons, country, actions = actions,
                        )
                    }
                }
                if (nearest != null) {
                    item { Text(stringResource(R.string.roaming_nearest), style = MaterialTheme.typography.titleSmall) }
                    sourceRows("nearest", nearest, null)
                } else {
                    groups.forEach { (region, rows) ->
                        item { Text(region.label(locale, other), style = MaterialTheme.typography.titleSmall) }
                        sourceRows(region.toString(), rows.sortedBy { it.name.lowercase() }, region.country)
                    }
                }
                if (entries.isEmpty()) item { Text(stringResource(R.string.roaming_no_sources)) }
            } else {
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.roaming_enable), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        Switch(travel.enabled, model::setTravelEnabled)
                    }
                    Text(stringResource(R.string.roaming_explanation), style = MaterialTheme.typography.bodyMedium)
                }
                if (travel.enabled) {
                    item {
                        if (allowed) {
                            Text(stringResource(R.string.roaming_location_allowed))
                        } else {
                            Button(onClick = { permissionRequested = true; permission.launch(Manifest.permission.ACCESS_COARSE_LOCATION) }) {
                                Text(stringResource(R.string.roaming_allow_location))
                            }
                            if (permissionRequested) OutlinedButton(onClick = {
                                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                            }) { Text(stringResource(R.string.roaming_open_location_settings)) }
                        }
                    }
                    item {
                        Text(travel.home?.let { stringResource(R.string.roaming_home, it.name) }
                            ?: stringResource(R.string.roaming_set_home))
                        if (allowed) OutlinedButton(enabled = !locating, onClick = { locate(nearest = false) }) {
                            Text(stringResource(R.string.roaming_use_approximate))
                        }
                        OutlinedButton(onClick = { homeQuery = ""; homeSheet = true }) {
                            Text(stringResource(if (travel.home == null) R.string.roaming_choose_home else R.string.roaming_change_home))
                        }
                    }
                }
                item {
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                    TextButton(onClick = { uriHandler.openUri("https://nodescope.app/mesh-roaming/") }) {
                        Text(stringResource(R.string.roaming_guide), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
    if (homeSheet) {
        val options = remember(sources) { model.roamingHomeOptions(sources) }
        MeshModalBottomSheet(onDismissRequest = { homeSheet = false }) {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(stringResource(R.string.roaming_choose_home), style = MaterialTheme.typography.headlineSmall)
                    Text(stringResource(R.string.roaming_home_list_explanation), style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(homeQuery, { homeQuery = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.roaming_search)) })
                }
                val matches = options.filter { it.name.contains(homeQuery.trim(), ignoreCase = true) }
                if (matches.isEmpty()) item { Text(stringResource(R.string.roaming_no_home_areas)) }
                items(matches, key = { it.id }) { area ->
                    TextButton(onClick = { model.setRoamingHome(area); homeSheet = false }) { Text(area.name) }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
fun MeshRoamingStatus(
    homeName: String, visitorName: String?, suggestion: RoamingSuggestion?, saving: Boolean, error: UiText?,
    onReturn: () -> Unit, onTry: (AnalyzerSource) -> Unit, onDismiss: () -> Unit,
) {
    if (visitorName == null && suggestion == null) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (visitorName != null) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(R.string.roaming_visiting, visitorName), Modifier.padding(vertical = 12.dp),
                    style = MaterialTheme.typography.bodyMedium)
                TextButton(enabled = !saving, onClick = onReturn) { Text(stringResource(R.string.roaming_return, homeName)) }
            }
        } else if (suggestion != null) {
            Text(stringResource(R.string.roaming_explore, suggestion.area.name), style = MaterialTheme.typography.titleSmall)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (suggestion.sources.size == 1) {
                    val source = suggestion.sources.first()
                    TextButton(enabled = !saving, onClick = { onTry(source) }) { Text(stringResource(R.string.roaming_try, source.name)) }
                } else {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        TextButton(enabled = !saving, onClick = { open = true }) { Text(stringResource(R.string.roaming_view_sources)) }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            suggestion.sources.forEach { source ->
                                DropdownMenuItem(text = { Text(source.name) }, onClick = { open = false; onTry(source) })
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(enabled = !saving, onClick = onDismiss) { Text(stringResource(R.string.roaming_dismiss)) }
            }
        }
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}
