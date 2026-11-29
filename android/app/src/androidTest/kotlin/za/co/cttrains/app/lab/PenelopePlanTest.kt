package za.co.cttrains.app.lab

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import za.co.cttrains.app.*
import za.co.cttrains.core.*
import java.time.LocalDate
import java.time.LocalTime

@RunWith(AndroidJUnit4::class)
class PenelopePlanTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private lateinit var train: TrainViewModel
    private lateinit var features: FeatureViewModel
    @Before fun setup() {
        train = ViewModelProvider(app.activity)[TrainViewModel::class.java]
        features = ViewModelProvider(app.activity)[FeatureViewModel::class.java]
        app.waitUntil(20_000) { features.state.value.ready && train.state.value.stations.any { it.name == "Salt River" && it.mapped } && train.state.value.stations.any { it.name == "Unibell" && it.mapped } }
        app.runOnUiThread {
            train.setMapMode("stations")
            features.place(null, true); features.place(null, false)
            train.edit { it.copy(from = "Salt River", to = "Unibell") }
        }
        app.onNodeWithTag("lab-tab-plan").performClick()
    }
    @Test fun switchingTimeModesKeepsRouteDateAndOperators() {
        var date = LocalDate.now(CapeTownZone).plusDays(1)
        while (date.dayOfWeek.value == 7) date = date.plusDays(1)
        app.runOnUiThread { train.chooseDate(date.toString()); train.chooseTime("14:00") }
        app.onNodeWithTag("lab-time-choice-all").assertDoesNotExist()
        app.onNodeWithTag("lab-time-choice-auto").assertDoesNotExist()
        app.onNodeWithTag("lab-time-depart").assertTextContains("Depart after 00:00")
        app.onNodeWithTag("lab-time-depart").performScrollTo().performClick()
        app.onNodeWithTag("lab-time-choice-auto").assertTextContains("Now").assertIsSelected()
        app.onNodeWithTag("lab-time-choice-all").assertTextContains("Any time · All day").performClick().assertIsSelected()
        app.onNodeWithText("Apply").performClick()
        app.onNodeWithTag("lab-time-depart").assertTextContains("All-day departures")
        app.onNodeWithTag("lab-plan-from").assertTextContains("Salt River")
        app.onNodeWithTag("lab-plan-to").assertTextContains("Unibell")
        app.onNodeWithTag("lab-mode-PRASA").performScrollTo().assertIsSelected()
        assertEquals(date.toString(), train.state.value.date)
        app.onNodeWithTag("lab-time-depart").performScrollTo().performClick()
        app.onNodeWithTag("lab-time-choice-auto").performClick()
        app.onNodeWithText("Apply").performClick()
        app.onNodeWithTag("lab-time-depart").assertTextContains("Depart after 00:00")
        assertEquals(date.toString(), train.state.value.date)
        app.onNodeWithTag("lab-time-depart").performClick()
        app.onNodeWithTag("lab-time-choice-depart").performClick().assertIsSelected()
        app.onNodeWithText("Apply").performClick()
        app.onNodeWithTag("lab-time-depart").assertTextContains("Depart after 00:00")
        app.onNodeWithTag("lab-plan-from").assertTextContains("Salt River")
    }
    @Test fun exactCoordinatesSetThePlannerOrigin() {
        app.onNodeWithTag("lab-plan-from").performClick()
        app.onNodeWithTag("lab-place-search").performTextInput("-33.924087, 18.424890")
        app.onNodeWithTag("lab-precise-location").performClick()
        app.waitUntil(5_000) { features.state.value.access?.id?.startsWith("pin:") == true }
        assertEquals(GeoPoint(-33.924087, 18.424890), features.state.value.access?.point)
        app.onNodeWithTag("lab-plan-from").assertTextContains("-33.924087, 18.424890")
    }

    @Test fun cachedAllDayIncludesEarlierAndLaterTransfersAndPagesWithoutAnotherSearch() = allDay(penelopeButton = false)
    @Test fun penelopeButtonForcesEveryTrainAndShowAllTimesListsThemAll() = allDay(penelopeButton = true)
    private fun allDay(penelopeButton: Boolean) {
        val date = LocalDate.now(CapeTownZone).let { today -> if(today.dayOfWeek.value == 7) today.plusDays(1) else today }
        val query = SearchQuery("Salt River", "Unibell", date.toString(), "03:00")
        val journeys = (0 until 40).map { i ->
            val time = LocalTime.of(3,0).plusMinutes(i*25L)
            Journey(listOf(
                Leg("Test", "a-$i", listOf(Stop("Salt River", time.toString()), Stop("Mutual", time.plusMinutes(10).toString()))),
                Leg("Test", "b-$i", listOf(Stop("Mutual", time.plusMinutes(15).toString()), Stop("Unibell", time.plusMinutes(30).toString())))))
        }.reversed()
        runBlocking {
            train.repository.store.cache(CachedSearch(query, journeys, System.currentTimeMillis(), null, train.state.value.preferences.sourceId))
            // Paging continues from the last saved train; an empty saved answer there ends the day without a network request.
            train.repository.store.cache(CachedSearch(query.copy(time = "19:15"), emptyList(), System.currentTimeMillis(), null, train.state.value.preferences.sourceId))
        }
        app.runOnUiThread { train.chooseDate(date.toString()); train.chooseTime("17:00") }
        if (penelopeButton) {
            app.onNodeWithTag("lab-plan-penelope").performScrollTo().performClick()
        } else {
            app.onNodeWithTag("lab-time-depart").performScrollTo().performClick()
            app.onNodeWithTag("lab-time-choice-all").performClick()
            app.onNodeWithText("Apply").performClick()
            app.onNodeWithTag("lab-plan-search").performScrollTo().performClick()
        }
        val planner = ViewModelProvider(app.activity)[JourneyPlannerModel::class.java]
        app.waitUntil(15_000) { !planner.state.value.loading && planner.state.value.sections.isNotEmpty() }
        val options = planner.state.value.sections.getValue(TransportService.PRASA).options
        assertEquals(40, options.size)
        assertEquals("03:00", options.first().rail!!.departure)
        assertEquals("19:15", options.last().rail!!.departure)
        assertTrue(options.all { it.cached && it.rail!!.transfers == 1 })
        if (penelopeButton) {
            app.onNodeWithTag("lab-time-depart").assertTextContains("All-day departures")
            app.onNodeWithTag("lab-plan").performScrollToNode(hasTestTag("lab-all-times"))
            app.onNodeWithTag("lab-all-times").assertTextContains("Show all times (40)").performClick()
            app.onNodeWithTag("lab-all-times").assertDoesNotExist()
        } else {
            app.onNodeWithTag("lab-plan").performScrollToNode(hasTestTag("lab-more-departures"))
            app.onNodeWithTag("lab-more-departures").performClick()
        }
        app.onNodeWithTag("lab-plan").performScrollToNode(hasText("19:15"))
        app.onNodeWithText("19:15").assertIsDisplayed()
        assertEquals(40, planner.state.value.sections.getValue(TransportService.PRASA).options.size)
        if (date == LocalDate.now(CapeTownZone) && System.currentTimeMillis() > options.first().estimate.departureAt) {
            app.onNodeWithTag("lab-plan").performScrollToIndex(0)
            app.onNodeWithTag("lab-plan").performScrollToNode(hasText("Departed · scheduled time has passed"))
            app.onAllNodesWithText("Departed · scheduled time has passed")[0].assertIsDisplayed()
        }
    }
}
