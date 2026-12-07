package org.nodescope.android

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.nodescope.android.app.PendingLink
import org.nodescope.android.core.model.NodeScopeLink
import org.nodescope.android.core.network.LiveConnection
import org.nodescope.android.app.AppShell
import org.nodescope.android.core.network.SessionState
import org.nodescope.android.core.design.NodeScopeTheme
import org.nodescope.android.core.model.*
import org.nodescope.android.core.storage.*
import org.nodescope.android.feature.explore.NodeBrowser
import org.nodescope.android.feature.onboarding.OnboardingScreen
import org.nodescope.android.feature.onboarding.SourceScreen
import org.nodescope.android.feature.settings.SettingsScreen

class FoundationUiTest {
    @get:Rule val compose = createAndroidComposeRule<UiTestActivity>()

    @Test fun approvedMeshTexasArtworkDecodesOffline() = kotlinx.coroutines.runBlocking {
        val context = compose.activity.applicationContext
        val bundled = context.assets.open("sources-v2.json").bufferedReader().use {
            org.nodescope.android.core.network.decodeSourceRegistryV2(it.readText())
        }.sources.single()
        val icons = SourceIcons(context, okhttp3.OkHttpClient.Builder().addInterceptor {
            throw java.io.IOException("The fixture is offline")
        }.build())
        for (dark in listOf(false, true)) {
            val theme = if (dark) "dark" else "light"
            assertEquals(listOf("icons/meshtexas-emblem-$theme-v5.png", "icons/meshtexas.png"),
                bundled.iconCandidates(dark, animate = false))
            org.junit.Assert.assertTrue(icons.loadDrawable("icons/meshtexas-emblem-$theme-v5.png")
                is android.graphics.drawable.BitmapDrawable)
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                for (format in listOf("webp", "gif")) {
                    org.junit.Assert.assertTrue(icons.loadDrawable("icons/meshtexas-emblem-$theme-v5.$format")
                        is android.graphics.drawable.AnimatedImageDrawable)
                }
            }
        }
    }

    @Test fun bundledSourceIconsScrollAndRespondToThemeChanges() {
        val context = compose.activity.applicationContext
        val bundled = context.assets.open("sources-v2.json").bufferedReader().use {
            org.nodescope.android.core.network.decodeSourceRegistryV2(it.readText())
        }.sources.single()
        val sources = List(24) { index -> bundled.copy(id = "test-$index", name = "MeshTexas ${index + 1}") }
        val icons = SourceIcons(context, okhttp3.OkHttpClient.Builder().addInterceptor {
            throw java.io.IOException("The fixture is offline")
        }.build())
        var appearance by mutableStateOf(Appearance.LIGHT)
        compose.setContent {
            NodeScopeTheme(appearance) { SourceScreen(sources, bundled.host, false, null, {}, icons) }
        }
        fun saveScreenshot(theme: String) {
            val screenshot = checkNotNull(androidx.test.platform.app.InstrumentationRegistry
                .getInstrumentation().uiAutomation.takeScreenshot())
            java.io.File(context.filesDir, "source-icons-android-$theme.png").outputStream().use {
                check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        compose.onNodeWithText("MeshTexas 1").assertIsDisplayed()
        saveScreenshot("light")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("MeshTexas 20"))
        compose.onNodeWithText("MeshTexas 20").assertIsDisplayed()
        compose.runOnIdle { appearance = Appearance.DARK }
        compose.onNodeWithText("MeshTexas 20").assertIsDisplayed()
        saveScreenshot("dark")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("MeshTexas 1"))
        compose.onNodeWithText("MeshTexas 1").assertIsDisplayed()
    }

    @Test fun shortWideNavigationRailCanReachSettings() {
        compose.setContent {
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(1f, 1f)) {
                NodeScopeTheme(Appearance.LIGHT) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(900.dp, 300.dp)) {
                        AppShell(AppPreferences(onboarded = true, destination = "EXPLORE"), SessionState(), {}, {}, {}, {}, {}, nodeLibrary = NodeLibrary())
                    }
                }
            }
        }
        compose.onNode(hasText("Settings") and hasClickAction()).performScrollTo()
        compose.onNode(hasText("Settings") and hasClickAction()).performClick()
        compose.onNode(hasText("Settings") and hasClickAction()).assertIsSelected()
        compose.onNode(hasText("Settings") and hasClickAction()).performScrollTo().assertIsDisplayed()
    }

    @Test fun largeTextNavigationAndUnitsRemainUsable() {
        var chosenUnit: DistanceUnit? = null
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, 2f)) {
                NodeScopeTheme(Appearance.LIGHT) {
                    AppShell(AppPreferences(onboarded = true, destination = "EXPLORE"), SessionState(), {}, {}, {}, {}, {},
                        nodeLibrary = NodeLibrary(), onDistanceUnit = { chosenUnit = it })
                }
            }
        }
        compose.onNodeWithText("Navigate: Explore").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Navigate: Settings").assertIsDisplayed()
        compose.onNodeWithText("Metric (km)").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(DistanceUnit.METRIC, chosenUnit) }
        compose.onNodeWithText("Navigate: Settings").performClick()
        compose.onNodeWithText("Channels").performClick()
        compose.onNodeWithText("Navigate: Channels").assertIsDisplayed()
    }

    @Test fun chartValuesExposeExactCountsAndCanBeDismissed() {
        compose.setContent { NodeScopeTheme(Appearance.LIGHT) {
            org.nodescope.android.core.design.TimeChart("Packet activity",
                listOf(org.nodescope.android.core.design.TimeSeries(androidx.compose.ui.graphics.Color.Blue,
                    listOf(0L to 1234.0, 1000L to 5.0))), 0L, 1000L, true, true,
                formatValue = { "rounded" }, formatTime = { "time" })
        } }
        compose.onNodeWithContentDescription("Interactive plot: Packet activity", useUnmergedTree = true)
            .performTouchInput { click(androidx.compose.ui.geometry.Offset(1f, 1f)) }
        compose.onNodeWithText("1970-01-01T00:00:00Z · 1234").assertIsDisplayed()
        compose.onNodeWithText("View chart values").performClick()
        compose.onNodeWithText("1234").assertIsDisplayed()
        compose.onNodeWithText("1970-01-01T00:00:00Z").assertIsDisplayed()
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("Chart values").assertDoesNotExist()
    }

    @Test fun analyticsRangeRemainsAvailableAfterScrolling() {
        compose.setContent { NodeScopeTheme(Appearance.DARK) {
            var range by remember { mutableStateOf(org.nodescope.android.feature.nodes.AnalyticsRange.WEEK) }
            org.nodescope.android.feature.nodes.AnalyticsLayout(range, { range = it }) {
                items(80) { index -> androidx.compose.material3.Text("Analytics row $index") }
            }
        } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(79)
        compose.onNodeWithText("Time range").assertIsDisplayed()
        compose.onNodeWithText("24h").performClick()
        compose.onNodeWithText("24h").assertIsSelected()
    }

    @Test fun tabsAndDetailBackStackRemainIndependent() {
        val preferences = AppPreferences(onboarded = true)
        val snapshot = AnalyzerSnapshot(listOf(MeshNode("test", "Test node", "repeater", lastSeen = "2026-01-01")), 1, emptyMap(), null)
        compose.setContent {
            NodeScopeTheme(Appearance.SYSTEM) {
                AppShell(preferences, SessionState(snapshot = snapshot), {}, {}, {}, {}, { _ -> }, nodeLibrary = NodeLibrary())
            }
        }
        compose.onNodeWithText("Live packets").assertDoesNotExist()
        compose.onNodeWithText("Explore").performClick()
        compose.onNodeWithContentDescription("Search the network").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("Test")
        compose.onNodeWithText("Test node").performClick()
        compose.onNodeWithText("Technical identity").performClick()
        compose.onNodeWithText("TEST").assertIsDisplayed()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("Appearance").assertIsDisplayed()
        compose.onNodeWithText("Channels").performClick()
        compose.onNodeWithText("Channels are unavailable in this preview.").assertIsDisplayed()
        compose.onNodeWithText("Explore").performClick()
        compose.onNodeWithText("TEST").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Recently Viewed").assertIsDisplayed()
        compose.onNodeWithText("Test node").assertIsDisplayed()
    }

    @Test fun pendingLinkOpensItsItemAndIsMarkedHandled() {
        val snapshot = AnalyzerSnapshot(listOf(MeshNode("linked", "Linked node", "room", lastSeen = "2026-09-22")), 1, emptyMap(), null)
        var handled: Long? = null
        compose.setContent { NodeScopeTheme(Appearance.SYSTEM) {
            AppShell(AppPreferences(onboarded = true), SessionState(snapshot = snapshot), {}, {}, {}, {}, { _ -> }, nodeLibrary = NodeLibrary(),
                pendingLink = PendingLink(7, NodeScopeLink.node("linked")), onLinkHandled = { handled = it })
        } }
        compose.waitUntil(5_000) { handled == 7L }
        compose.onNodeWithText("Technical identity").performClick()
        compose.onNodeWithText("LINKED").assertIsDisplayed() // node detail shows the public key
    }

    @Test fun favoritesPageOwnsAddingOpeningAndRemovingSavedNodes() {
        val library = NodeLibrary()
        val snapshot = AnalyzerSnapshot(listOf(MeshNode("favorite", "Saved node", "repeater", lastSeen = "2026-09-22")), 1, emptyMap(), null)
        compose.setContent { NodeScopeTheme(Appearance.DARK) {
            AppShell(AppPreferences(onboarded = true, destination = "EXPLORE"), SessionState(snapshot = snapshot), {}, {}, {}, {}, {}, nodeLibrary = library)
        } }
        compose.onNodeWithText("Favorites").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Add favorite node").performClick()
        compose.onNodeWithText("Saved node").performClick()
        compose.onNodeWithText("Favorite Nodes").assertIsDisplayed()
        compose.onNodeWithText("Saved node").performClick()
        compose.onNodeWithContentDescription("Remove favorite").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Favorite Nodes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Recently Viewed").assertIsDisplayed()
        compose.onNodeWithText("Clear").performClick()
        compose.onNodeWithText("Explore Your Mesh").assertIsDisplayed()
    }

    @Test fun savedNodesPersistAndStayScopedToTheirAnalyzer() {
        val context = compose.activity
        val a = "library-a-${System.nanoTime()}.test"
        val b = "library-b-${System.nanoTime()}.test"
        try {
            NodeLibrary.forAnalyzer(context, a).toggle(MeshNode("one", "Saved", "repeater", lastSeen = "2026-09-22"))
            assertEquals(1, NodeLibrary.forAnalyzer(context, a).state.favorites.size)
            assertEquals(0, NodeLibrary.forAnalyzer(context, b).state.favorites.size)
        } finally {
            context.getSharedPreferences("node-library", android.content.Context.MODE_PRIVATE).edit().remove(a).remove(b).commit()
        }
    }

    @Test fun onboardingChoosesAnalyzerThenStartsFromOverview() {
        var saved: String? = null
        val sources = listOf(
            AnalyzerSource("a", "Community A", "a.example", "North"),
            AnalyzerSource("b", "Community B", "b.example", "South"),
        )
        compose.setContent {
            NodeScopeTheme(Appearance.SYSTEM) {
                OnboardingScreen(sources, "a.example", false, null, { saved = it })
            }
        }
        compose.onNodeWithText("Community A").assertIsDisplayed()
        compose.onNodeWithContentDescription("Choose analyzer").performClick()
        compose.onNodeWithText("Community B").performClick()
        compose.onNodeWithText("Community B").assertIsDisplayed() // back on the welcome step, now selected
        compose.onNodeWithText("Continue").performClick()
        compose.onNodeWithText("Follow the mesh").assertIsDisplayed()
        compose.onNodeWithText("Start exploring").performClick()
        compose.runOnIdle { assertEquals("b.example", saved) }
    }

    @Test fun settingsSourcePickerAppliesATapImmediately() {
        var saved: String? = null
        val sources = listOf(AnalyzerSource("a", "Community A", "a.example", "North", isDefault = true), AnalyzerSource("b", "Community B", "b.example", "South"))
        compose.setContent { NodeScopeTheme(Appearance.SYSTEM) { SourceScreen(sources, "a.example", false, null, { saved = it }) } }
        compose.onNodeWithContentDescription("Selected").assertIsDisplayed()
        compose.onNodeWithText("Community B").performClick()
        compose.runOnIdle { assertEquals("b.example", saved) }
    }

    @Test fun customSourceAndValidationErrorStayVisible() {
        var saved: String? = null
        compose.setContent {
            NodeScopeTheme(Appearance.SYSTEM) {
                SourceScreen(emptyList(), "a.example", false, "Enter a valid analyzer hostname.", { saved = it })
            }
        }
        compose.onNodeWithText("Analyzer hostname").performTextReplacement("custom.example:8443")
        compose.onNodeWithText("Enter a valid analyzer hostname.").assertIsDisplayed()
        compose.onNodeWithText("Use custom analyzer").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("custom.example:8443", saved) }
    }

    @Test fun onboardingRejectsAnInvalidCustomHostInThePicker() {
        var saved: String? = null
        compose.setContent { NodeScopeTheme(Appearance.SYSTEM) { OnboardingScreen(emptyList(), "a.example", false, null, { saved = it }) } }
        compose.onNodeWithContentDescription("Choose analyzer").performClick()
        compose.onNodeWithText("Analyzer hostname").performTextReplacement("http://insecure.example/path")
        compose.onNodeWithText("Use custom analyzer").performScrollTo().performClick()
        compose.onNodeWithText("Analyzer source").assertIsDisplayed() // still in the picker, with the error
        compose.runOnIdle { assertEquals(null, saved) }
    }

    @Test fun appearanceUsesNativeSelectionAndCallback() {
        var selected = Appearance.SYSTEM
        compose.setContent {
            var preferences by remember { mutableStateOf(AppPreferences()) }
            NodeScopeTheme(preferences.appearance) {
                SettingsScreen(preferences, LiveConnection.LIVE, null, null, { selected = it; preferences = preferences.copy(appearance = it) },
                    {}, {}, {}, {}, {}, onMapLab = {})
            }
        }
        compose.onNodeWithText("Dark").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(Appearance.DARK, selected) }
    }

    @Test fun nodeSearchFiltersAndOpensMatchingIdentity() {
        var selected: String? = null
        val nodes = listOf(
            MeshNode("one", "North", "repeater", lastSeen = "2026-01-01T00:00:00Z"),
            MeshNode("two", "South", "sensor", lastSeen = "2026-01-01T00:00:00Z"),
        )
        compose.setContent { NodeScopeTheme(Appearance.SYSTEM) { NodeBrowser(nodes, 2, onNode = { selected = it }) } }
        compose.onNodeWithText("Search name, public key, or role").performTextInput("SENSOR")
        compose.onNodeWithText("North").assertDoesNotExist()
        compose.onNodeWithText("South").performClick()
        compose.runOnIdle { assertEquals("two", selected) }
    }
}
