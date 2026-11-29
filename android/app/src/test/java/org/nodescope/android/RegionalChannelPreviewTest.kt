package org.nodescope.android

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.nodescope.android.core.model.AnalyzerSelection
import org.nodescope.android.core.model.MeshChannel
import org.nodescope.android.core.model.MeshObserver
import org.nodescope.android.core.network.BodySource
import org.nodescope.android.core.network.HttpBrowseRepository
import org.nodescope.android.core.network.ResponseCache
import org.nodescope.android.core.network.endpoint
import org.nodescope.android.core.storage.MonitoredChannelStore
import org.nodescope.android.core.storage.SecretBox
import org.nodescope.android.feature.channels.ChannelsViewModel

@OptIn(ExperimentalCoroutinesApi::class)
class RegionalChannelPreviewTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = AnalyzerSelection("fixture.test", "SAT")
    private val observers = listOf(MeshObserver("sat", "SAT", "SAT"), MeshObserver("dfw", "DFW", "DFW"))
    private val monitor = MonitoredChannelStore(object : SecretBox {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }, { null }, {})

    private fun channel(activity: String) = MeshChannel(hash = "team", name = "Team", lastActivity = activity)

    @Test fun stalePreviewWaitsForCooldownAndRefreshesWithoutAnotherEvent() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        var calls = 0
        val model = ChannelsViewModel(repository({ testScheduler.currentTime }) { calls++ }, monitor, previewNow = { testScheduler.currentTime })
        try {
            model.loadRegionalPreviews(scope, listOf(channel("first")), observers, listVisible = false)
            runCurrent()
            assertEquals(0, calls)
            model.loadRegionalPreviews(scope, listOf(channel("first")), observers, openChannelId = "team")
            runCurrent()
            assertEquals(0, calls)
            model.loadRegionalPreviews(scope, listOf(channel("first")), observers)
            runCurrent()
            assertEquals(1, calls)
            assertEquals("Regional", model.regionalPreviews.value.getValue("team").message?.text)

            advanceTimeBy(10_000)
            model.loadRegionalPreviews(scope, listOf(channel("second")), observers)
            runCurrent()
            advanceTimeBy(49_999)
            runCurrent()
            assertEquals(1, calls)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(2, calls)
        } finally {
            model.stopRegionalPreviewRefresh()
            Dispatchers.resetMain()
        }
    }

    @Test fun reopeningUsesSavedPreviewForUnchangedActivity() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val root = folder.newFolder()
        var calls = 0
        val repository = repository { calls++ }
        val now = { 1000L }
        val first = ChannelsViewModel(repository, monitor, ResponseCache(root, clock = now), now)
        val reopened = ChannelsViewModel(repository, monitor, ResponseCache(root, clock = now), now)
        try {
            first.loadRegionalPreviews(scope, listOf(channel("first")), observers)
            first.regionalPreviews.first { it.containsKey("team") }
            awaitStoredPreview(root, now)
            first.stopRegionalPreviewRefresh()

            reopened.loadRegionalPreviews(scope, listOf(channel("first")), observers)
            val restored = reopened.regionalPreviews.first { it.containsKey("team") }
            assertEquals("Regional", restored.getValue("team").message?.text)
            assertEquals(1, calls)
        } finally {
            first.stopRegionalPreviewRefresh()
            reopened.stopRegionalPreviewRefresh()
            Dispatchers.resetMain()
        }
    }

    @Test fun detailPageKeepsItsOriginalRequest() = runTest {
        val repository = HttpBrowseRepository(BodySource { url ->
            assertEquals(null, url.queryParameter("limit"))
            assertEquals(null, url.queryParameter("offset"))
            """{"messages":[]}"""
        })
        repository.channelMessages(scope.host, "team")
    }

    private suspend fun awaitStoredPreview(root: File, now: () -> Long) {
        val cache = ResponseCache(root, clock = now)
        val key = endpoint(scope.host, "_nodescope", "regional-channel-previews-v2", "SAT")
        while (cache.read(key, ResponseCache.DETAIL_LIFETIME) == null) delay(1)
    }

    private fun repository(clock: () -> Long = { System.nanoTime() / 1_000_000 }, onRequest: () -> Unit) = HttpBrowseRepository(BodySource { url ->
        onRequest()
        assertEquals("/api/channels/team/messages", url.encodedPath)
        assertEquals("500", url.queryParameter("limit"))
        assertEquals("0", url.queryParameter("offset"))
        """{"messages":[
            {"text":"Regional","timestamp":"2026-11-01T00:00:01Z","observers":["SAT"]},
            {"text":"Statewide","timestamp":"2026-11-01T00:00:02Z","observers":["DFW"]}
        ]}"""
    }, channelRequestClock = clock)
}
