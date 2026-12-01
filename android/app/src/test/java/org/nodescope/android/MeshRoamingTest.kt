package org.nodescope.android

import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.nodescope.android.core.model.*
import org.nodescope.android.core.network.decodeSourceRegistryV2

class MeshRoamingTest {
    private val sources = decodeSourceRegistryV2(File("../../CommunitySources/sources-v2.json").readText()).sources
    private val model = MeshRoaming(RoamingBoundaries(File("../../shared/analyzer-sources/us-state-boundaries.json").readText()))
    private val austin = model.homeOptions(sources).single { it.id == "US:austin" }
    private val travel = RoamingTravel(enabled = true, home = austin)

    private fun match(
        lat: Double, lon: Double, host: String = DEFAULT_HOST,
        state: RoamingTravel = travel, time: Long = 0, accuracy: Double = 100.0, visiting: Boolean = false,
    ) = model.evaluate(state, RoamingFix(Coordinate(lat, lon), accuracy), host, sources,
        visiting, showingSuggestion = false, now = time)

    @Test fun metroAndStatewideCoverageUseTheSharedDirectory() {
        assertNull(match(30.27, -97.74).suggestion)
        assertEquals(listOf("chicagoland-mesh"), match(41.88, -87.63).suggestion?.sources?.map { it.id })
        assertEquals(listOf("mesh-sorocaba"), match(-23.50, -47.46, "custom.example").suggestion?.sources?.map { it.id })
        assertEquals(listOf("ct-mesh"), match(41.80, -73.12).suggestion?.sources?.map { it.id })
        assertNull(match(41.80, -73.12, "analyzer.newenglandme.sh").suggestion)
        assertNull(match(41.80, -73.45, accuracy = 10_000.0).suggestion)
        assertNull(match(40.22, -74.76).suggestion)
        assertTrue(model.homeOptions(sources).any { it.id == "US-CT" })
    }

    @Test fun canRemindOnceAfterFourDaysAndSuppressAfterVisiting() {
        val fourDays = 4 * 24 * 60 * 60_000L
        val shown = match(41.88, -87.63)
        assertNotNull(shown.suggestion)
        assertNull(match(41.88, -87.63, state = shown.travel, time = fourDays - 1).suggestion)
        val reminded = match(41.88, -87.63, state = shown.travel, time = fourDays)
        assertNotNull(reminded.suggestion)
        assertNull(match(41.88, -87.63, state = reminded.travel, time = fourDays * 3).suggestion)
        val visited = match(41.88, -87.63, state = shown.travel, visiting = true)
        assertNull(match(41.88, -87.63, state = visited.travel, time = fourDays).suggestion)
        val returned = match(30.27, -97.74, state = visited.travel)
        assertNotNull(match(41.88, -87.63, state = returned.travel).suggestion)
    }
}
