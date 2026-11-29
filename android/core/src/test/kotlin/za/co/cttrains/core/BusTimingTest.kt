package za.co.cttrains.core

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class BusTimingTest {
    private val date = LocalDate.parse("2026-11-30")
    private val origin = GeoPoint(-34.0, 18.71)
    private val city = GeoPoint(-34.0, 18.43)
    private val pickup = GeoPoint(-34.0, 18.68)
    private val dropoff = GeoPoint(-34.0, 18.46)
    private val line = BusRouteLine(listOf(origin, pickup, dropoff, city))
    private val route = BusRouteDocument("009801", "CAPE TOWN-BLUEDOWNS", "https://www.gabs.co.za/example.pdf")
    private val calls = listOf(BusCall("electriccity", "Electric City", "06:00"), BusCall("capetown", "Cape Town", "07:00"))
    private val trip = BusTrip("run", "009801", "CITY", "Monday", calls)
    private val timetable = BusTimetable(TransportService.GOLDEN_ARROW, route, "Monday", 1, listOf(trip))
    private val board = WalkEndpoint("board", "Blue Downs", pickup)
    private val alight = WalkEndpoint("alight", "Woodstock", dropoff)
    private val originAt = JourneyComparison.requestedAt(date.toString(), "06:00")
    private fun timing() = requireNotNull(BusTiming.estimate(BusJourney(timetable, trip, 0, 1, null, null), line, date,
        board, alight, origin, city, false, false, emptyList(), originAt))

    @Test fun estimatesYourStopsAndRejectsAnOppositeOrOffRouteTrip() {
        val estimate = timing()
        assertEquals(originAt + 7 * 60_000, estimate.boardingAt)
        assertEquals(originAt + 53 * 60_000, estimate.alightingAt)
        assertEquals(46, estimate.minutes)
        assertEquals(pickup.longitude, estimate.route.first().longitude, 0.000001)
        assertEquals(dropoff.longitude, estimate.route.last().longitude, 0.000001)
        val journey = BusJourney(timetable, trip, 0, 1, null, null)
        assertNull(BusTiming.estimate(journey, BusRouteLine(line.points.reversed()), date,
            board, alight, origin, city, false, false, emptyList(), originAt))
        assertNull(BusTiming.estimate(journey, line, date,
            board.copy(point = pickup.copy(latitude = -33.98)), alight, origin, city, false, false, emptyList(), originAt))
    }

    @Test fun surveyedStreetStopsMatchThroughServiceInBothDirections() {
        val from = BusStopPoint("A", "Blue Downs Way after Hindle", pickup, emptyList(), "survey")
        val to = BusStopPoint("B", "Woodstock boarding pole", dropoff, emptyList(), "survey")
        val snapshot = BusSnapshot(TransportService.GOLDEN_ARROW, 1, listOf(route), listOf(from, to),
            listOf(BusShape("survey", "Blue Downs to Cape Town", line.points, "survey")), emptyList(), "")
        fun estimate(first: BusStopPoint, last: BusStopPoint, table: BusTimetable): BusStopTiming? {
            val corridor = BusDiscovery.goldenCandidates(snapshot, first.point, last.point, date, fromName = first.name, toName = last.name).single()
            val matches = BusDiscovery.goldenMatches(table, first.name, last.name, date, "00:00", corridor)
            return BusDiscovery.goldenStopTimings(matches, corridor, snapshot, date,
                WalkEndpoint("bus:GOLDEN_ARROW:${first.id}", first.name, first.point),
                WalkEndpoint("bus:GOLDEN_ARROW:${last.id}", last.name, last.point), 500, emptyList(), originAt).values.singleOrNull()
        }
        val outgoing = requireNotNull(estimate(from, to, timetable))
        assertEquals(from.name, outgoing.board.label)
        assertNull(estimate(to, from, timetable))
        val reverse = trip.copy(calls = listOf(
            BusCall("capetown", "Cape Town", "16:00"), BusCall("electriccity", "Electric City", "17:00"),
        ))
        val home = requireNotNull(estimate(to, from, timetable.copy(trips = listOf(reverse))))
        assertEquals(to.name, home.board.label)
        assertEquals("16:07", LabTiming.clock(home.boardingAt))
        assertNotEquals(home.corridor, outgoing.corridor)
    }

    @Test fun usesMedianOfConfirmedRidesOnTheSameWeekdayAndTime() {
        val estimate = timing()
        val week = 7 * 24 * 60 * 60_000L
        val monday = (1..3).map { i ->
            val start = originAt - i * week
            BusTimingSample(estimate.corridor, start, start + (8 + i) * 60_000L, start + (53 + 2 * i) * 60_000L)
        }
        val wrongDay = monday.first().let { it.copy(originSlot = it.originSlot - week / 7,
            boardedAt = it.boardedAt - week / 7, alightedAt = it.alightedAt - week / 7) }
        assertEquals(estimate, BusTiming.applyHistory(estimate, listOf(wrongDay), originAt))
        assertEquals(1, BusTiming.applyHistory(estimate, monday.take(1), originAt).sampleCount)
        val learned = BusTiming.applyHistory(estimate, monday + wrongDay, originAt)
        assertEquals(3, learned.sampleCount)
        assertEquals(originAt + 10 * 60_000, learned.boardingAt)
        assertEquals(originAt + 57 * 60_000, learned.alightingAt)
    }

    @Test fun walkingPastDoesNotCountAndBothPromptsAreRequiredToSave() {
        val timing = timing()
        val monitor = BusRideEvidence(timing)
        fun feed(minutes: Int, seconds: Int, point: GeoPoint, speed: Double): BusRideStage =
            monitor.check(BusRideFix(point, timing.boardingAt + minutes * 60_000 + seconds * 1000L, 5.0, speed))
        assertEquals(BusRideStage.WAITING, feed(-5, 0, pickup, 1.5))
        assertEquals(BusRideStage.WAITING, feed(-5, 20, pickup.copy(longitude = 18.678), 7.0))
        for (second in 0..120 step 15) feed(-3, second, pickup, 0.0)
        assertEquals(BusRideStage.WAITING, feed(0, 0, pickup.copy(longitude = 18.679), 7.0))
        assertEquals(BusRideStage.BOARD_PROMPT, feed(0, 18, pickup.copy(longitude = 18.6775), 7.0))
        assertNull(monitor.confirmedSample())
        monitor.confirmBoarding()
        assertEquals(BusRideStage.RIDING, feed(11, 0, pickup.copy(longitude = 18.626), 7.0))
        assertEquals(BusRideStage.RIDING, feed(11, 30, pickup.copy(longitude = 18.624), 7.0))
        assertEquals(BusRideStage.RIDING, feed(47, 0, dropoff, 1.1))
        assertEquals(BusRideStage.ARRIVAL_PROMPT, feed(48, 30, dropoff.copy(latitude = -33.9984), 1.3))
        val sample = requireNotNull(monitor.confirmedSample())
        assertEquals(timing.boardingAt, sample.boardedAt)
        assertEquals(timing.boardingAt + 47 * 60_000, sample.alightedAt)
        assertTrue(sample.checkpointsSeconds.containsKey(25))
    }

    @Test fun busReminderAllowsForWalkingAndThreeMinutesAtTheStop() {
        val boardAt = JourneyComparison.requestedAt(date.toString(), "16:15")
        val near = BusStopReminder(boardAt, "Woodstock", 3)
        assertEquals("16:12", LabTiming.clock(near.readyAt))
        assertEquals("16:09", LabTiming.clock(near.leaveAt!!))
        assertEquals("16:05", LabTiming.clock(near.checkAt))
        val farther = BusStopReminder(boardAt, "Woodstock", 12)
        assertEquals("16:00", LabTiming.clock(farther.checkAt))
    }

    @Test fun acceptsCoordinatesAndCapeTownPlusCodeWithoutGuessingAnUnqualifiedShortCode() {
        assertEquals(pickup, PrecisePlaces.parse("-34, 18.680000")?.point)
        val full = com.google.openlocationcode.OpenLocationCode.encode(-33.924087, 18.4248897, 11)
        val plus = requireNotNull(PrecisePlaces.parse(full.drop(4) + " Cape Town")).point
        assertTrue(plus.latitude in -33.925..-33.923)
        assertTrue(plus.longitude in 18.424..18.426)
        assertNull(PrecisePlaces.parse(full.drop(4)))
        assertNull(PrecisePlaces.parse("91, 181"))
    }
}
