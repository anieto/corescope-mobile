package org.nodescope.android

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test
import org.nodescope.android.core.model.AnalyzerSelection
import org.nodescope.android.core.model.ChannelMessage
import org.nodescope.android.core.model.parseLivePacket
import org.nodescope.android.core.network.BodySource
import org.nodescope.android.core.network.ChannelCrypto
import org.nodescope.android.core.network.HttpBrowseRepository
import org.nodescope.android.feature.channels.ChannelConversation
import org.nodescope.android.feature.channels.ChannelListLiveRefresh
import org.nodescope.android.feature.channels.OlderMessages
import org.nodescope.android.feature.channels.isChannelListVisible
import org.nodescope.android.feature.channels.matchesLiveChannel
import org.nodescope.android.feature.channels.mergeLiveChannelPage

@OptIn(ExperimentalCoroutinesApi::class)
class ChannelLiveTrafficTest {
    @Test fun coreScopeConversationIgnoresUnrelatedFramesAndStopsWhenClosed() {
        fun packet(json: String) = checkNotNull(parseLivePacket(Json.parseToJsonElement(json).jsonObject, live = true))
        val transmission = packet("""{"id":2,"hash":"group","payload_type":5,"decoded":{"header":{"payloadTypeName":"GRP_TXT"},"payload":{"channel":"#test","channelHash":171}},"observer_id":"A"}""")
        val observation = packet("""{"id":2,"hash":"group","observer_id":"B"}""")
        val unrelated = packet("""{"id":1,"hash":"advert","payload_type":4,"decoded":{"header":{"payloadTypeName":"ADVERT"}},"observer_id":"A"}""")
        val state = org.nodescope.android.feature.channels.ChannelConversationLiveRefresh()
        state.isVisible = true
        val packets = mutableListOf<org.nodescope.android.core.model.LivePacket>()
        fun trigger(event: org.nodescope.android.core.model.LivePacket): Boolean {
            packets.add(0, event)
            val relevant = org.nodescope.android.feature.channels.latestCoreScopeChannelPacket(packets, "#test", 171)
                ?: return false
            return state.receive(relevant.hash)
        }
        assertFalse(trigger(unrelated))
        for (id in 4..8) {
            assertFalse(trigger(packet("""{"id":$id,"hash":"unrelated-$id","observer_id":"C"}""")))
        }
        assertFalse(observation.matchesLiveChannel("#test", 171))
        assertTrue(observation.matchesLiveChannel("#test", 171, listOf(transmission)))
        assertTrue(packet("""{"id":3}""").matchesLiveChannel("#test", 171))
        assertTrue(trigger(transmission))
        assertFalse(trigger(observation))
        state.isVisible = false
        val next = packet("""{"id":9,"hash":"next","payload_type":5,"decoded":{"payload":{"channel":"#test"}}}""")
        assertFalse(trigger(next))
        state.isVisible = true
        assertTrue(trigger(next))
    }

    @Test fun closingConversationCancelsLiveRequestWaitingForSpacing() = runTest {
        val loader = org.nodescope.android.core.network.KeyedLoader<String, String>(this, 30_000) { "first" }
        loader.load("channel")
        runCurrent()
        var requests = 0
        loader.refreshInPlace("channel", keepCachedTimestamp = true) {
            kotlinx.coroutines.delay(1_000)
            requests++
            "live"
        }
        runCurrent()
        loader.cancelLiveRefresh("channel")
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(0, requests)
        assertEquals("first", loader.state.value.value)
        assertFalse(loader.state.value.loading)
    }

    @Test fun sightingsOverFiveSecondsScheduleOnlyOneReloadPerHash() = runTest {
        val history = org.nodescope.android.feature.channels.ChannelPacketHistory()
        val schedule = ChannelListLiveRefresh()
        val source = AnalyzerSelection("fixture.test", "SAT")
        schedule.observe(source, null, 0)
        schedule.setVisible(true)
        var reloads = 0
        for ((time, hash) in listOf(0L to "a", 2_500L to "a", 5_000L to "a", 6_000L to "b")) {
            advanceTimeBy(time - testScheduler.currentTime)
            if (history.insert(hash)) reloads++
            schedule.observe(source, "observation-$time", time, hash)
            if (time == 0L || time == 6_000L) {
                val deadline = if (time == 0L) 1_000L else 16_000L
                assertEquals(deadline, schedule.deadline)
                assertTrue(schedule.begin(deadline))
            } else assertNull(schedule.deadline)
        }
        assertEquals(2, reloads)
    }

    @Test fun matchesNameFirstAndHashOnlyWithoutName() {
        fun matches(payload: String): Boolean {
            val json = """{"id":1,"decoded":{"header":{"payloadType":5},"payload":$payload}}"""
            return checkNotNull(parseLivePacket(Json.parseToJsonElement(json).jsonObject, live = true))
                .matchesLiveChannel("#team", 171)
        }
        assertTrue(matches("""{"channel":"#team","channelHash":172}"""))
        assertFalse(matches("""{"channel":"#other","channelHash":171}"""))
        assertTrue(matches("""{"channelHash":171}"""))
        assertFalse(matches("""{"channelHash":172}"""))
    }

    @Test fun hashtagAndPublicLiveHashesUseExistingKeys() {
        val expected = checkNotNull(ChannelCrypto.channelHash(ChannelCrypto.keyHexFor("#test")))
        val derived = ChannelCrypto.liveChannelHash("#test", "ab")
        assertEquals(expected, derived)
        val public = ChannelCrypto.channelHash(ChannelCrypto.PUBLIC_KEY_HEX)
        assertEquals(public, ChannelCrypto.liveChannelHash("Public", "ab"))
        assertEquals(public, ChannelCrypto.liveChannelHash("#test", "ab", ChannelCrypto.PUBLIC_KEY_HEX))
        fun matches(hash: Int): Boolean {
            val json = """{"id":1,"decoded":{"header":{"payloadType":5},"payload":{"channelHash":$hash}}}"""
            return checkNotNull(parseLivePacket(Json.parseToJsonElement(json).jsonObject, live = true))
                .matchesLiveChannel("#test", derived)
        }
        assertTrue(matches(expected))
        assertFalse(matches((expected + 1) % 256))
    }

    @Test fun compactConversationBlocksListUntilSidebarReturns() {
        val schedule = ChannelListLiveRefresh()
        val source = AnalyzerSelection("fixture.test", "SAT")
        schedule.setVisible(isChannelListVisible(twoPanes = false, openChannelId = "#test"))
        schedule.observe(source, "baseline", 0)
        schedule.observe(source, "hidden-1", 1_000)
        schedule.observe(source, "hidden-2", 2_000)
        assertNull(schedule.deadline)
        assertFalse(schedule.begin(3_000))
        schedule.setVisible(isChannelListVisible(twoPanes = false, openChannelId = null))
        assertTrue(schedule.begin(3_000))
        assertFalse(schedule.begin(4_000))
        assertTrue(isChannelListVisible(twoPanes = true, openChannelId = "#test"))
    }

    @Test fun visibleTrafficBurstProducesAtMostThreeReloadsInFortySeconds() {
        val schedule = ChannelListLiveRefresh()
        val source = AnalyzerSelection("fixture.test", "SAT")
        schedule.observe(source, "baseline", 0)
        schedule.setVisible(true)
        var reloads = 0
        for (second in 0..40) {
            val now = second * 1_000L
            if (second % 3 == 0) schedule.observe(source, "packet-$second", now)
            if (schedule.begin(now)) reloads++
        }
        assertEquals(3, reloads)
        assertTrue(schedule.begin(46_000))
    }

    @Test fun liveListHonorsCooldownAfterAnExplicitRequest() {
        val schedule = ChannelListLiveRefresh()
        val source = AnalyzerSelection("fixture.test", "SAT")
        schedule.observe(source, "initial", 0)
        schedule.setVisible(true)
        schedule.recordRequest(source.host, 2_000)
        schedule.observe(source, "packet", 3_000)
        assertEquals(17_000L, schedule.deadline)
        assertFalse(schedule.begin(16_999))
        assertTrue(schedule.begin(17_000))
    }

    @Test fun livePageRequestsFiftyAndMergesWhileRestartingAfterAGap() = runTest {
        val repository = HttpBrowseRepository(BodySource { url ->
            assertEquals("50", url.queryParameter("limit"))
            assertEquals("0", url.queryParameter("offset"))
            assertNull(url.queryParameter("region"))
            """{"messages":[{"packetHash":"new"}],"total":100}"""
        })
        val page = repository.liveChannelMessages("fixture.test", "ab")
        val first = ChannelConversation(listOf(ChannelMessage(packetHash = "first")))
        val older = OlderMessages(messages = listOf(ChannelMessage(packetHash = "older")))
        val merged = mergeLiveChannelPage(first, older, page)
        assertEquals(listOf("new", "first", "older"), (merged.conversation.messages + older.messages).map { it.packetHash })
        assertEquals(1, merged.nextOffset)
        val adjacent = mergeLiveChannelPage(merged.conversation, older.copy(nextOffset = 1),
            page.copy(messages = listOf(ChannelMessage(packetHash = "next"), ChannelMessage(packetHash = "new"))))
        assertEquals(listOf("next", "new", "first"), adjacent.conversation.messages.map { it.packetHash })
        assertEquals(2, adjacent.nextOffset)
    }

    @Test fun openingConversationReusesAnInFlightRegionalFirstPage() = runTest {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val limits = mutableListOf<String?>()
        val repository = HttpBrowseRepository(BodySource { url ->
            limits += url.queryParameter("limit")
            release.await()
            """{"messages":[]}"""
        }, channelRequestClock = { testScheduler.currentTime })
        val preview = async { repository.regionalChannelPreviewMessages("fixture.test", "ab") }
        runCurrent()
        val loader = org.nodescope.android.core.network.KeyedLoader<String, org.nodescope.android.core.model.ChannelMessagesResponse>(
            this, 30_000, restore = { repository.cachedChannelPreview("fixture.test", it) },
        ) { repository.channelMessages("fixture.test", it) }
        preview.cancel()
        loader.load("ab")
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertNotNull(loader.state.value.value)
        assertEquals(listOf("500"), limits)
    }

    @Test fun previewAndDetailShareOneRequestSlotPerSecond() = runTest {
        val limits = mutableListOf<String?>()
        val repository = HttpBrowseRepository(BodySource { url ->
            limits += url.queryParameter("limit")
            """{"messages":[]}"""
        }, channelRequestClock = { testScheduler.currentTime })
        repository.regionalChannelPreviewMessages("fixture.test", "ab")
        val live = async { repository.liveChannelMessages("fixture.test", "ab") }
        runCurrent()
        advanceTimeBy(999)
        runCurrent()
        assertEquals(listOf("500"), limits)
        advanceTimeBy(1)
        live.await()
        assertEquals(listOf("500", "50"), limits)
    }

    @Test fun listKeepsOneTrailingRefreshAndOneHiddenCatchUp() {
        val schedule = ChannelListLiveRefresh()
        val source = AnalyzerSelection("fixture.test", "SAT")
        schedule.setVisible(true)
        schedule.observe(source, "baseline", 0)
        schedule.observe(source, "initial", 1_000)
        assertTrue(schedule.begin(2_000))
        schedule.observe(source, "burst-1", 3_000)
        schedule.observe(source, "burst-2", 4_000)
        assertEquals(17_000L, schedule.deadline)
        assertFalse(schedule.begin(16_999))
        assertTrue(schedule.begin(17_000))
        schedule.setVisible(false)
        schedule.observe(source, "hidden-1", 20_000)
        schedule.observe(source, "hidden-2", 21_000)
        assertNull(schedule.deadline)
        assertFalse(schedule.begin(35_000))
        schedule.setVisible(true)
        assertTrue(schedule.begin(35_000))
        assertFalse(schedule.begin(36_000))
    }
}
