package org.nodescope.android

import androidx.compose.material3.Surface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.nodescope.android.app.AppViewModel
import org.nodescope.android.app.NodeScopeApplication
import org.nodescope.android.core.design.NodeScopeTheme
import org.nodescope.android.core.model.RoamingArea
import org.nodescope.android.core.model.RoamingTravel
import org.nodescope.android.core.storage.AndroidPreferences
import org.nodescope.android.core.storage.AppPreferences
import org.nodescope.android.core.storage.Appearance
import org.nodescope.android.feature.roaming.MeshRoamingScreen
import java.io.File
import java.util.UUID

class MeshRoamingUiTest {
    @get:Rule val compose = createAndroidComposeRule<UiTestActivity>()

    @Test fun manualBrowsingAndTravelSetupHaveSeparateControls() {
        val app = compose.activity.application as NodeScopeApplication
        val model = AppViewModel(app.container)
        val context = compose.activity
        compose.setContent {
            NodeScopeTheme(Appearance.LIGHT) {
                Surface {
                    MeshRoamingScreen(model, AppPreferences(host = "custom.example", savedHost = "custom.example",
                        roamingTravel = RoamingTravel(enabled = true)))
                }
            }
        }

        compose.onNodeWithText(context.getString(R.string.roaming_search_sources)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.roaming_enable)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.roaming_suggestions)).performClick()
        compose.onNodeWithText(context.getString(R.string.roaming_enable)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.roaming_search_sources)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.roaming_choose_home)).performClick()
        compose.onNodeWithText(context.getString(R.string.roaming_home_list_explanation)).assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText(context.getString(R.string.roaming_home_list_explanation)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.roaming_browse)).performClick()
        compose.onNodeWithText(context.getString(R.string.roaming_search_sources)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.roaming_search_sources)).performTextInput("MeshTexas")
        compose.onNode(hasText("MeshTexas") and hasClickAction() and !hasSetTextAction()).performClick()
        compose.onNode(
            hasText(context.getString(R.string.roaming_try_temporarily)) and
                hasAnyAncestor(hasClickAction() and hasAnyDescendant(hasText("MeshTexas"))),
            useUnmergedTree = true,
        ).assertIsDisplayed()
    }

    @Test fun switchingVisitsAndReturningPreservesHomeRegion() = runBlocking {
        val context = compose.activity.applicationContext
        val storage = File(context.cacheDir, "roaming-${UUID.randomUUID()}.preferences_pb")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { storage }
            val preferences = AndroidPreferences(context, store = store)
            preferences.selectSource("home.example")
            preferences.setRegion("AUS")
            preferences.setDestination("SETTINGS")
            preferences.beginVisit("first.example", null, openMap = true)
            val first = preferences.values.first()
            assertEquals("first.example", first.host)
            assertEquals("home.example", first.homeHost)
            assertEquals("MAP", first.destination)
            assertNull(first.region)
            preferences.setRegion("ORD")
            preferences.setDestination("CHANNELS")
            val area = RoamingArea("US:denver", "Denver", 39.74, -104.99, 30_000.0)
            preferences.beginVisit("second.example", area, openMap = false)
            val reopened = AndroidPreferences(context, store = store)
            assertEquals("CHANNELS", reopened.values.first().destination)
            assertEquals(area, reopened.values.first().visitingArea)
            reopened.returnHome()
            val returned = reopened.values.first()
            assertEquals("home.example", returned.host)
            assertEquals("AUS", returned.region)
            assertNull(returned.visitingHost)
            assertNull(returned.visitingArea)
        } finally {
            scope.cancel()
            storage.delete()
        }
    }
}
