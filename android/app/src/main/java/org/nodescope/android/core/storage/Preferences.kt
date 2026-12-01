package org.nodescope.android.core.storage

import android.content.Context
import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.os.Build
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.nodescope.android.core.model.DEFAULT_HOST
import org.nodescope.android.core.model.RoamingArea
import org.nodescope.android.core.model.RoamingTravel

enum class Appearance { SYSTEM, LIGHT, DARK }
/** Until the user chooses a unit, distances follow the device region. */
enum class DistanceUnit {
    IMPERIAL, UK, METRIC;

    val usesMiles: Boolean get() = this != METRIC
    val usesFeet: Boolean get() = this == IMPERIAL

    companion object {
        fun defaultUnit(locale: Locale = Locale.getDefault()): DistanceUnit {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return when (LocaleData.getMeasurementSystem(ULocale.forLocale(locale))) {
                    LocaleData.MeasurementSystem.US -> IMPERIAL
                    LocaleData.MeasurementSystem.UK -> UK
                    else -> METRIC
                }
            }
            // Older Android versions and the host JVM use the region mapping.
            return when (locale.country) {
                "US", "LR" -> IMPERIAL
                "GB", "MM" -> UK
                else -> METRIC
            }
        }
    }
}
data class AppPreferences(
    val host: String = DEFAULT_HOST,
    val onboarded: Boolean = false,
    val appearance: Appearance = Appearance.SYSTEM,
    val region: String? = null,
    val destination: String = "MAP",
    val registry: String? = null,
    val storedDistanceUnit: DistanceUnit? = null,
    val backgroundTexture: Boolean = true,
    /** The persisted host, when one has actually been selected. */
    val savedHost: String? = null,
    val visitingHost: String? = null,
    val visitingArea: RoamingArea? = null,
    val roamingTravel: RoamingTravel = RoamingTravel(),
) {
    val homeHost: String get() = savedHost ?: DEFAULT_HOST
    val distanceUnit: DistanceUnit get() = storedDistanceUnit ?: DistanceUnit.defaultUnit()
}
interface PreferencesStore {
    val values: Flow<AppPreferences>
    suspend fun selectSource(host: String)
    suspend fun setRegion(region: String?)
    suspend fun setAppearance(appearance: Appearance)
    suspend fun setDestination(destination: String)
    suspend fun cacheRegistry(document: String)
    suspend fun setDistanceUnit(unit: DistanceUnit) {}
    suspend fun setBackgroundTexture(enabled: Boolean) {}
    suspend fun setOnboarded(value: Boolean) {}
    /** Records [current] as the last What's New seen and returns the previous one (null if never recorded). */
    suspend fun takeWhatsNewLastSeen(current: String): String? = current
}
private val Context.preferences by preferencesDataStore("nodescope")
class AndroidPreferences(
    context: Context,
    private val appVersion: String = "",
    private val store: DataStore<Preferences> = context.preferences,
) : PreferencesStore {
    private val whatsNewLastSeen = stringPreferencesKey("whats_new_last_seen")
    private val host = stringPreferencesKey("host")
    private val onboarded = booleanPreferencesKey("onboarded")
    private val appearance = stringPreferencesKey("appearance")
    private val region = stringPreferencesKey("region")
    private val destination = stringPreferencesKey("destination")
    /** Typed v2 registry; the old untyped document under "registry" is ignored (iOS does the same). */
    private val registry = stringPreferencesKey("registry_typed_v2")
    private val distanceUnit = stringPreferencesKey("distance_unit")
    private val backgroundTexture = booleanPreferencesKey("background_texture")
    private val visitingHost = stringPreferencesKey("roaming_visiting_host")
    private val visitingArea = stringPreferencesKey("roaming_visiting_area")
    private val travel = stringPreferencesKey("roaming_travel")
    private fun visitRegion(host: String) = stringPreferencesKey("roaming_region_" + host.lowercase())
    private fun Preferences.roamingTravel() = this[travel]?.let { raw ->
        runCatching { Json.decodeFromString<RoamingTravel>(raw) }.getOrNull()
    } ?: RoamingTravel()

    override val values = store.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map {
        val visitor = it[visitingHost]
        AppPreferences(visitor ?: it[host] ?: DEFAULT_HOST, it[onboarded] ?: false,
            Appearance.entries.firstOrNull { mode -> mode.name == it[appearance] } ?: Appearance.SYSTEM,
            if (visitor != null) it[visitRegion(visitor)] else it[region], it[destination] ?: "MAP", it[registry],
            DistanceUnit.entries.firstOrNull { unit -> unit.name == it[distanceUnit] },
            it[backgroundTexture] ?: true, savedHost = it[host], visitingHost = visitor,
            visitingArea = it[visitingArea]?.let { raw -> runCatching { Json.decodeFromString<RoamingArea>(raw) }.getOrNull() },
            roamingTravel = it.roamingTravel())
    }
    override suspend fun selectSource(host: String) {
        store.edit {
            // Finishing onboarding counts as having seen this build's highlights: new installs aren't shown them.
            if (it[onboarded] != true && appVersion.isNotEmpty()) it[whatsNewLastSeen] = appVersion
            if (it[visitingHost] == null || !host.equals(it[this.host] ?: DEFAULT_HOST, ignoreCase = true)) {
                it.remove(region)
            }
            it[this.host] = host
            it[onboarded] = true
            it.remove(visitingHost)
            it.remove(visitingArea)
        }
    }
    override suspend fun setRegion(region: String?) {
        store.edit {
            val key = it[visitingHost]?.let(::visitRegion) ?: this.region
            if (region == null) it.remove(key) else it[key] = region
        }
    }
    suspend fun beginVisit(target: String, mapArea: RoamingArea?, openMap: Boolean) {
        store.edit {
            it[visitingHost] = target
            if (mapArea == null) it.remove(visitingArea) else it[visitingArea] = Json.encodeToString(mapArea)
            if (openMap) it[destination] = "MAP"
            val state = it.roamingTravel()
            if (state.stay != null) it[travel] = Json.encodeToString(state.copy(stay = state.stay.copy(tried = true)))
        }
    }

    suspend fun returnHome() {
        store.edit {
            it.remove(visitingHost)
            it.remove(visitingArea)
        }
    }

    suspend fun updateRoamingTravel(transform: (RoamingTravel) -> RoamingTravel) {
        store.edit {
            val state = it.roamingTravel()
            val updated = transform(state)
            if (updated != state) it[travel] = Json.encodeToString(updated)
        }
    }

    override suspend fun setAppearance(appearance: Appearance) { store.edit { it[this.appearance] = appearance.name } }
    override suspend fun setDestination(destination: String) { store.edit { it[this.destination] = destination } }
    override suspend fun cacheRegistry(document: String) { store.edit { it[registry] = document } }
    override suspend fun setDistanceUnit(unit: DistanceUnit) { store.edit { it[distanceUnit] = unit.name } }
    override suspend fun setBackgroundTexture(enabled: Boolean) { store.edit { it[backgroundTexture] = enabled } }
    override suspend fun setOnboarded(value: Boolean) { store.edit { it[onboarded] = value } }
    override suspend fun takeWhatsNewLastSeen(current: String): String? {
        var previous: String? = null
        store.edit { previous = it[whatsNewLastSeen]; it[whatsNewLastSeen] = current }
        return previous
    }
}
