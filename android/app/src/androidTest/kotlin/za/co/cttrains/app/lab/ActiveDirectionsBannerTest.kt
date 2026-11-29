package za.co.cttrains.app.lab

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import za.co.cttrains.app.BuildConfig
import za.co.cttrains.app.MainActivity
import za.co.cttrains.app.directions.DirectionsRuntime
import za.co.cttrains.app.directions.DirectionsState
import za.co.cttrains.core.DirectionKind
import za.co.cttrains.core.DirectionStep
import za.co.cttrains.core.DirectionsPlan
import za.co.cttrains.core.DirectionsSession

class ActiveDirectionsBannerTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    @Test fun opensExistingPausedDirectionsAndHidesTheRedundantBanner() {
        assumeTrue(BuildConfig.EXPERIMENTAL_EDITION)
        val now = System.currentTimeMillis()
        val plan = DirectionsPlan("banner-test", "Salt River → Unibell", listOf(
            DirectionStep("board", DirectionKind.BOARD, "Board train 3500", "Salt River", null, scheduledAt = now),
            DirectionStep("ride", DirectionKind.RIDE, "Get off at Unibell", "Train 3500", null, scheduledAt = now + 600_000),
        ), now, now, "Scheduled times")
        val session = DirectionsSession(plan, startedAt = now, paused = true)
        try {
            app.runOnIdle { DirectionsRuntime.state.value = DirectionsState(session = session) }
            app.onNodeWithTag("lab-tab-plan").performClick()
            app.onNodeWithTag("open-active-directions").assertIsDisplayed().performClick()
            app.onNodeWithTag("directions-boarding-summary").assertIsDisplayed()
            app.onNodeWithText("Get off at Unibell", substring = true).assertExists()
            app.onNodeWithTag("open-active-directions").assertDoesNotExist()
            app.runOnIdle { check(DirectionsRuntime.state.value.session == session) }
        } finally {
            app.runOnIdle { DirectionsRuntime.state.value = DirectionsState() }
        }
    }
}
