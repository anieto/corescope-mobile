package org.nodescope.android.feature.map

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.nodescope.android.BuildConfig
import org.nodescope.android.R
import org.nodescope.android.core.design.LocalBeaconBackend
import org.nodescope.android.core.design.MonaspaceNeon
import org.nodescope.android.core.design.MeshModalBottomSheet
import org.nodescope.android.core.model.Coordinate
import org.nodescope.android.core.network.BeaconApiException
import org.nodescope.android.core.network.BeaconRecordedRoute
import org.nodescope.android.core.network.recordedRoutes
import org.nodescope.android.feature.explore.NodeBrowser
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BeaconRoutePicker(source: String) {
    val backend = LocalBeaconBackend.current?.takeIf { it.serverInfo.supportsRouteSearch } ?: return
    var selecting by remember(backend, source) { mutableStateOf(false) }
    var target by remember(backend, source) { mutableStateOf<String?>(null) }
    var available by remember(backend, source) { mutableStateOf(true) }
    if (!available) return
    OutlinedButton(onClick = { selecting = true }, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.beacon_routes_to))
    }
    if (selecting || target != null) {
        MeshModalBottomSheet(onDismissRequest = { selecting = false; target = null }) {
            val destination = target
            if (destination == null) {
                var nodes by remember(backend, source) {
                    mutableStateOf<List<org.nodescope.android.core.model.MeshNode>?>(null)
                }
                LaunchedEffect(backend, source) {
                    nodes = try {
                        backend.nodeReader.nodes(null).filter { !it.publicKey.equals(source, true) }.map { it.meshNode() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
                val choices = nodes
                if (choices == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    Box(Modifier.fillMaxWidth().fillMaxHeight(0.8f)) {
                        NodeBrowser(choices, choices.size) { target = it; selecting = false }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().fillMaxHeight(0.8f).verticalScroll(rememberScrollState())) {
                    RecordedRoutesSection(source, destination, region = null) {
                        target = null
                        available = false
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecordedRoutesSection(source: String, target: String, region: String?, onUnsupported: () -> Unit = {}) {
    val backend = LocalBeaconBackend.current?.takeIf { it.serverInfo.supportsRouteSearch } ?: return
    var routes by remember(backend, source, target, region) { mutableStateOf<List<BeaconRecordedRoute>?>(null) }
    var missing by remember(backend, source, target, region) { mutableStateOf(false) }
    var failure by remember(backend, source, target, region) { mutableStateOf<Int?>(null) }
    var selected by remember(backend, source, target, region) { mutableStateOf<BeaconRecordedRoute?>(null) }
    var showsAll by remember(backend, source, target, region) { mutableStateOf(false) }
    val unsupported by rememberUpdatedState(onUnsupported)
    LaunchedEffect(backend, source, target, region) {
        try {
            routes = backend.recordedRoutes(source, target, region)
            if (routes == null) { missing = true; unsupported() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: BeaconApiException.Server) {
            failure = if (e.status == 503) R.string.beacon_routes_busy else R.string.beacon_routes_error
        } catch (_: Exception) {
            failure = R.string.beacon_routes_error
        }
    }
    if (missing) return
    val dates = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.beacon_recorded_routes), style = MaterialTheme.typography.titleMedium)
            val error = failure
            val current = routes
            when {
                error != null -> Text(stringResource(error))
                current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                current.isEmpty() -> {
                    Text(stringResource(R.string.beacon_routes_empty_title), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.beacon_routes_empty))
                }
                else -> {
                    current.take(10).forEach { route ->
                        RecordedRouteRow(route, dates) { selected = route }
                    }
                    if (current.size > 10) {
                        TextButton(onClick = { showsAll = true }) {
                            Text(stringResource(R.string.beacon_routes_show_all, current.size))
                        }
                    }
                }
            }
        }
    }
    if (showsAll) routes?.let { current ->
        MeshModalBottomSheet(onDismissRequest = { showsAll = false }) {
            Text(stringResource(R.string.beacon_recorded_routes),
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(0.8f), contentPadding = PaddingValues(16.dp)) {
                items(current) { route -> RecordedRouteRow(route, dates) { selected = route } }
            }
        }
    }
    selected?.let { route ->
        MeshModalBottomSheet(onDismissRequest = { selected = null }) {
            val points = remember(route) { route.hops.mapNotNull { it.node?.coordinate } }
            if (BuildConfig.MAPS_CONFIGURED && points.isNotEmpty()) {
                RecordedRouteMap(points)
            } else {
                Text(stringResource(R.string.map_unavailable), Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun RecordedRouteRow(route: BeaconRecordedRoute, dates: DateFormat, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Column(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.beacon_route_hops, route.hopCount), fontFamily = MonaspaceNeon)
            Text(route.hops.joinToString(" → ") { it.label }, fontFamily = MonaspaceNeon)
            Text(dates.format(Date(route.lastSeen)), style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun RecordedRouteMap(points: List<Coordinate>) {
    val context = LocalContext.current
    val provider = remember { loadMapProvider(context) }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.3f
    val engine: MapEngineState = if (provider.provider == MapProvider.GOOGLE) rememberGoogleMapEngine() else rememberMapLibreEngine()
    var camera by remember(points) {
        mutableStateOf(listOf(points.first().latitude, points.first().longitude, 10.0, 0.0, 0.0))
    }
    LaunchedEffect(engine.camera, points) {
        if (points.size > 1) engine.camera?.jump(CameraMove.Fit(boundsOf(points), FramingInsets(32, 32, 32, 32)))
    }
    LaunchedEffect(engine.overlays, points) { engine.overlays?.setSampleRoute(points) }
    Box(Modifier.fillMaxWidth().fillMaxHeight(0.72f), contentAlignment = Alignment.Center) {
        when (engine) {
            is MapLibreEngine -> MapLibreEngineHost(engine, provider.cartoStyle(dark), 0, 0,
                camera, { camera = it }, { false }, Modifier.fillMaxSize())
            is GoogleMapEngine -> GoogleMapEngineHost(engine, provider.googleType, dark, 0,
                camera, { camera = it }, { false }, Modifier.fillMaxSize())
        }
        if (engine.failed) Text(stringResource(R.string.map_unavailable))
    }
}
