package za.co.cttrains.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TripChainTest {
    private fun at(minute: Int, ride: Int) = TripChain.Times(minute * 60_000L, (minute + ride) * 60_000L)
    private fun chain(vararg legs: List<TripChain.Times>) = TripChain.chain(legs.toList(), { it }) { _, _ -> 10 }

    @Test fun takesTheFirstConnectionThatLeavesEnoughTimeToChange() {
        val bus = at(0, 40)
        val tooTight = at(45, 20)
        val next = at(50, 20)
        val later = at(90, 20)
        assertEquals(listOf(listOf(bus, next)), chain(listOf(bus), listOf(tooTight, later, next)))
    }

    @Test fun keepsOnlyTheLatestStartThatReachesTheSameArrival() {
        val early = at(0, 30)
        val late = at(20, 30)
        val train = at(70, 20)
        assertEquals(listOf(listOf(late, train)), chain(listOf(early, late), listOf(train)))
    }

    @Test fun aLegWithoutAConnectionMeansNoTrip() {
        assertEquals(emptyList<List<TripChain.Times>>(), chain(listOf(at(0, 40)), listOf(at(30, 10))))
        assertEquals(emptyList<List<TripChain.Times>>(), chain(listOf(at(0, 40)), emptyList()))
    }

    @Test fun joinsThreeLegsInDepartureOrder() {
        val trips = chain(listOf(at(100, 10), at(0, 10)), listOf(at(20, 10), at(120, 10)), listOf(at(40, 5), at(140, 5)))
        assertEquals(listOf(0L, 100L), trips.map { it.first().departAt / 60_000 })
    }
}
