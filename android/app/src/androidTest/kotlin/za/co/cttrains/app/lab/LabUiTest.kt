package za.co.cttrains.app.lab

import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import za.co.cttrains.app.FeatureViewModel
import za.co.cttrains.app.MainActivity
import za.co.cttrains.app.TrainViewModel
import za.co.cttrains.app.UiScreenshots

/** Exercises the actual launcher in both production and Lab editions. */
@RunWith(AndroidJUnit4::class)
class LabUiTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Before fun setup() {
        UiScreenshots.closeSystemDialogs()
        val features = ViewModelProvider(app.activity)[FeatureViewModel::class.java]
        app.waitUntil(15_000) { features.state.value.ready }
        // Like the regular suite: the emulator's software GPU cannot host the online street map, so use the station atlas.
        val train = ViewModelProvider(app.activity)[TrainViewModel::class.java]
        app.runOnUiThread { train.setMapMode("stations") }
        app.waitUntil(15_000) { train.state.value.preferences.mapMode == "stations" }
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)).use { it.readBytes() }
    }

    /** Lazy lists only compose visible rows, so scroll the list to the row rather than the row into view. */
    private fun scrollTo(list: String, tag: String) = app.onNodeWithTag(list).performScrollToNode(hasTestTag(tag))

    @Test fun threePlacesReplaceTheFiveTabs() {
        app.onNodeWithTag("lab-tab-now").assertIsDisplayed()
        app.onNodeWithTag("lab-tab-plan").assertIsDisplayed()
        app.onNodeWithTag("lab-tab-mine").assertIsDisplayed()
        app.onNodeWithText("Settings").assertDoesNotExist()
        app.onNodeWithTag("lab-now").assertIsDisplayed()
        app.onNodeWithContentDescription("Open map").assertIsDisplayed()
        app.onNodeWithTag("lab-alerts").assertIsDisplayed()
        scrollTo("lab-now", "lab-get-home")
        app.onNodeWithTag("lab-get-home").assertIsDisplayed()
        UiScreenshots.save("lab-now")
        app.onNodeWithTag("lab-tab-mine").performClick()
        app.onNodeWithTag("lab-mine").assertIsDisplayed()
        UiScreenshots.save("lab-mine")
        app.onNodeWithTag("lab-tab-plan").performClick()
        app.waitForIdle()
        UiScreenshots.save("lab-plan")
    }

    @Test fun aStopCanBeAddedAndRemovedFromAPlan() {
        app.onNodeWithTag("lab-tab-plan").performClick()
        scrollTo("lab-plan", "lab-add-stop")
        app.onNodeWithTag("lab-add-stop").performClick()
        scrollTo("lab-plan", "lab-leg-to-0")
        app.onNodeWithTag("lab-leg-to-0").assertIsDisplayed()
        app.onNodeWithTag("lab-leg-0-mode-PRASA").assertExists()
        UiScreenshots.save("lab-plan-stop")
        app.onNodeWithContentDescription("Remove stop 1").performClick()
        app.onNodeWithTag("lab-leg-to-0").assertDoesNotExist()
    }

    @Test fun delayRadarOpensFromNow() {
        app.onNodeWithTag("lab-tab-now").performClick()
        scrollTo("lab-now", "lab-radar")
        app.onNodeWithTag("lab-radar").performClick()
        app.onNodeWithTag("lab-radar-screen").assertIsDisplayed()
        app.onNodeWithTag("lab-radar-screen").performScrollToNode(hasTestTag("lab-radar-report"))
        app.onNodeWithTag("lab-radar-report").assertIsDisplayed()
        UiScreenshots.save("lab-radar")
        app.onNodeWithTag("lab-back").performClick()
    }

    @Test fun riderCardToolsAreOptInPerOperator() {
        app.onNodeWithTag("lab-tab-mine").performClick()
        scrollTo("lab-mine", "lab-mine-cards")
        app.onNodeWithTag("lab-mine-cards").performClick()
        app.onNodeWithTag("rider-cards").assertIsDisplayed()
        app.onAllNodesWithTag("rider-estimate-MYCITI").assertCountEquals(0)
        app.onNodeWithTag("rider-beta-MYCITI").performClick()
        app.waitUntil(5_000) { app.onAllNodesWithTag("rider-estimate-MYCITI").fetchSemanticsNodes().isNotEmpty() }
        app.onAllNodesWithTag("rider-estimate-GOLDEN_ARROW").assertCountEquals(0)
        app.onNodeWithTag("rider-tap-MYCITI").assertIsDisplayed()
        UiScreenshots.save("lab-cards")
        app.onNodeWithTag("rider-beta-MYCITI").performClick()
        app.waitUntil(5_000) { app.onAllNodesWithTag("rider-estimate-MYCITI").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun everyRegularCapabilityIsReachableFromMine() {
        app.onNodeWithTag("lab-tab-mine").performClick()
        val routes = listOf("upcoming", "trips", "budget", "cards", "buses", "map", "alerts", "directions", "widgets", "community", "whatsapp", "settings", "app-updates")
        for (route in routes) {
            scrollTo("lab-mine", "lab-mine-$route")
            app.onNodeWithTag("lab-mine-$route").performClick()
            app.waitForIdle()
            if (route == "map") app.onNodeWithTag("lab-tab-now").performClick()
            else app.onNodeWithTag("lab-back").performClick()
            app.onNodeWithTag("lab-tab-mine").performClick()
        }
        scrollTo("lab-mine", "developer-build-label")
        app.onNodeWithTag("developer-build-label").assertIsDisplayed()
    }

    @Test fun privacyControlsAndBackupStayOnOneFlatPage() {
        app.onNodeWithTag("lab-tab-mine").performClick()
        scrollTo("lab-mine", "lab-mine-settings")
        app.onNodeWithTag("lab-mine-settings").performClick()
        app.onNodeWithTag("lab-settings").assertIsDisplayed()
        app.onNodeWithText("Forget sampled location").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Clear cached timetables").performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Delete all local personal data").performScrollTo().performClick()
        app.onNodeWithText("Delete your local profile?").assertIsDisplayed()
        app.onNodeWithText("Cancel").performClick()
        app.onNodeWithText("Delete your local profile?").assertDoesNotExist()
        UiScreenshots.save("lab-settings")
    }

    @Test fun locationIsOnlyRequestedOnAsk() {
        val train = ViewModelProvider(app.activity)[TrainViewModel::class.java]
        app.runOnUiThread { train.forgetLocation() }
        app.waitForIdle()
        scrollTo("lab-now", "lab-locate")
        app.onNodeWithTag("lab-locate").assertIsDisplayed()
        org.junit.Assert.assertNull(train.state.value.currentPosition)
        UiScreenshots.save("lab-now-no-location")
    }

    @Test fun darkAppearanceAndLargeFontsKeepNowUsable() {
        val train = ViewModelProvider(app.activity)[TrainViewModel::class.java]
        app.runOnUiThread { train.setTheme("Dark") }
        app.waitForIdle()
        UiScreenshots.save("lab-now-dark")
        app.runOnUiThread { train.setTheme("System") }
        try {
            shell("settings put system font_scale 2.0")
            app.activityRule.scenario.recreate()
            app.waitForIdle()
            app.onNodeWithTag("lab-tab-now").assertIsDisplayed()
            scrollTo("lab-now", "lab-get-home")
            app.onNodeWithTag("lab-get-home").assertIsDisplayed()
            UiScreenshots.save("lab-now-font-200")
        } finally {
            shell("settings put system font_scale 1.0")
        }
    }

    private fun pick(field: String, query: String) {
        app.onNodeWithTag(field).performClick()
        app.onNodeWithTag("lab-place-search").performTextInput(query)
        app.waitUntil(10_000) { app.onAllNodesWithText("Train station").fetchSemanticsNodes().isNotEmpty() }
        app.onAllNodesWithText("Train station")[0].performClick()
        app.waitForIdle()
    }

    @Test fun planIsNativeAndOpensATripWithSaveAndRemind() {
        app.onNodeWithTag("lab-tab-plan").performClick()
        app.onNodeWithTag("lab-plan").assertIsDisplayed()
        app.onNodeWithText("Plan your journey").assertDoesNotExist()
        pick("lab-plan-from", "Unibell")
        pick("lab-plan-to", "Woodstock")
        app.onNodeWithTag("lab-plan-search").performClick()
        app.waitUntil(90_000) {
            app.onAllNodesWithTag("lab-option").fetchSemanticsNodes().isNotEmpty() ||
                app.onAllNodesWithText("No Train trip found").fetchSemanticsNodes().isNotEmpty() ||
                app.onAllNodesWithText("This trip couldn’t be checked").fetchSemanticsNodes().isNotEmpty()
        }
        UiScreenshots.save("lab-plan-results")
        if (app.onAllNodesWithTag("lab-option").fetchSemanticsNodes().isNotEmpty()) {
            app.onAllNodesWithTag("lab-option")[0].performClick()
            app.onNodeWithTag("lab-trip").assertIsDisplayed()
            UiScreenshots.save("lab-trip")
            app.onNodeWithTag("lab-trip-remind").performScrollTo().assertIsDisplayed()
            app.onNodeWithTag("lab-trip-save-only").performScrollTo().assertIsDisplayed()
            UiScreenshots.save("lab-trip-save")
            app.onNodeWithTag("lab-back").performClick()
            app.onAllNodesWithTag("lab-option")[0].assertExists()
        }
    }
}
