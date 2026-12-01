package org.nodescope.android.app

import android.app.Application
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.nodescope.android.BuildConfig
import org.nodescope.android.feature.map.CartoRequests
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import org.nodescope.android.core.model.SourceDocument
import org.nodescope.android.core.network.*
import org.nodescope.android.core.storage.AndroidPreferences
import org.nodescope.android.core.storage.MonitoredChannelStore

class NodeScopeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PushPlatform.initialize(this)
        MapLibre.getInstance(this)
        // Do not log authenticated tile URLs. This client is separate from analyzer requests.
        HttpRequestUtil.setLogEnabled(false)
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder()
            .addNetworkInterceptor(CartoRequests(BuildConfig.CARTO_API_KEY, packageName, AppIdentity.signingSha1(this)))
            .build())
    }

    val container: AppContainer by lazy { AppContainer(this) }
}
class AppContainer(application: Application) {
    val preferences = AndroidPreferences(application, BuildConfig.VERSION_NAME)
    val client = OkHttpClient.Builder().nodeScopeUserAgent()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
    /** Public-domain OurAirports IATA positions, used where an analyzer lacks region centers. */
    private val airports by lazy {
        runCatching { parseAirportTable(application.assets.open("iata-airports.csv").bufferedReader().use { it.readText() }) }.getOrDefault(emptyMap())
    }
    /** Last successful analyzer responses, shown immediately on launch and when offline. */
    val responses = ResponseCache(java.io.File(application.cacheDir, "api-responses"))
    /** Verified Beacon servers by origin, kept between launches (iOS `BeaconServerCatalog`). */
    private val beaconServers = application.getSharedPreferences("beacon-servers", android.content.Context.MODE_PRIVATE).let { prefs ->
        object : BeaconServerStore {
            override fun load(): String? = prefs.getString(BeaconServerCatalog.STORAGE_KEY, null)
            override fun save(value: String) { prefs.edit().putString(BeaconServerCatalog.STORAGE_KEY, value).apply() }
        }
    }
    /** Picks CoreScope or Beacon for the selected host; nothing goes to a source still being identified. */
    val beaconCatalog = BeaconServerCatalog(beaconServers)
    val sourceRouter = AnalyzerSourceRouter(client, beaconCatalog)
    val roaming by lazy {
        val boundaries = application.assets.open("us-state-boundaries.json").bufferedReader().use { it.readText() }
        org.nodescope.android.core.model.MeshRoaming(org.nodescope.android.core.model.RoamingBoundaries(boundaries))
    }
    val backend: AnalyzerBackend = RoutingAnalyzerBackend(
        AnalyzerBackendFactory.createCoreScope(client, responses) { airports }, sourceRouter,
    )
    val repository: AnalyzerRepository = backend
    val packetSource: PacketSource = backend.liveFeed
    val browse: BrowseRepository = org.nodescope.android.core.network.CapabilityBrowseRepository(backend) { backend.capabilities }
    val fieldCatalog = FieldCatalogRepository(browse)
    val diagnostics = AnalyzerDiagnostics(client) { host ->
        (sourceRouter.route(host) as? AnalyzerSourceRouter.Route.Beacon)?.backend
    }
    val myNodesStorage = org.nodescope.android.core.storage.MyNodesStorage(application.cacheDir)
    val cacheStorage = org.nodescope.android.core.storage.CacheStorage(application, myNodesStorage)
    val sourceIcons = org.nodescope.android.core.storage.SourceIcons(application, client)
    /** Opened on first use: reading sealed channel keys touches the Android Keystore. */
    val monitoredChannels by lazy { MonitoredChannelStore.forDevice(application) }
    val bundledSources: SourceDocument = application.assets.open("sources-v2.json").bufferedReader().use {
        decodeSourceRegistryV2(it.readText())
    }
}
