package za.co.cttrains.core

import org.junit.Assert.*
import org.junit.Test

class OperatorComparisonTest {
    private val m = 60_000L
    private fun trip(s: TransportService, dep: Long, mins: Int?, fare: Long? = null, timed: Boolean = true) =
        TripSummary(s, dep * m, mins?.let { (dep + it) * m }, mins, fare, timed)

    @Test fun `rows follow the given operator order and skip operators without trips`() {
        val r = OperatorComparison.compare(listOf(trip(TransportService.MYCITI, 10, 40), trip(TransportService.PRASA, 5, 50)),
            listOf(TransportService.PRASA, TransportService.GOLDEN_ARROW, TransportService.MYCITI))
        assertEquals(listOf(TransportService.PRASA, TransportService.MYCITI), r.rows.map { it.service })
        assertTrue(r.comparable)
    }

    @Test fun `best figures are named only when strictly better`() {
        val r = OperatorComparison.compare(listOf(
            trip(TransportService.PRASA, 0, 50, 1_200), trip(TransportService.PRASA, 30, 45, 1_200),
            trip(TransportService.MYCITI, 10, 40, 1_950), trip(TransportService.MYCITI, 20, 40, 1_950)))
        assertEquals(TransportService.MYCITI, r.fastest)
        assertEquals(TransportService.PRASA, r.cheapest)
        assertNull(r.earliestArrival) // both operators' first arrival is minute 50
        assertNull(r.mostTrips) // two trips each
    }

    @Test fun `ties name nobody`() {
        val r = OperatorComparison.compare(listOf(trip(TransportService.PRASA, 0, 50), trip(TransportService.MYCITI, 10, 40)))
        assertNull(r.earliestArrival) // both arrive at minute 50
        assertNull(r.mostTrips)
        assertEquals(TransportService.MYCITI, r.fastest)
    }

    @Test fun `a single operator is not a comparison`() {
        val r = OperatorComparison.compare(listOf(trip(TransportService.PRASA, 0, 50), trip(TransportService.PRASA, 20, 45)))
        assertFalse(r.comparable); assertNull(r.fastest); assertNull(r.cheapest)
        assertEquals(2, r.rows.single().trips)
        assertEquals(45, r.rows.single().fastestMinutes)
    }

    @Test fun `untimed reference trips count but don't claim speed`() {
        val r = OperatorComparison.compare(listOf(trip(TransportService.PRASA, 0, 50), trip(TransportService.GOLDEN_ARROW, 5, 20, timed = false)))
        val golden = r.rows.first { it.service == TransportService.GOLDEN_ARROW }
        assertEquals(1, golden.trips); assertNull(golden.fastestMinutes)
        assertNull(r.fastest)
    }

    @Test fun `saved timetables are reused for six hours`() {
        assertTrue(TimetableReuse.fresh(0, TimetableReuse.BUS_MILLIS))
        assertFalse(TimetableReuse.fresh(0, TimetableReuse.BUS_MILLIS + 1))
        assertFalse(TimetableReuse.fresh(10_000, 0))
    }
}
