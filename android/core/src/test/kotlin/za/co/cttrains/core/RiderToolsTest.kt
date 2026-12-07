package za.co.cttrains.core

import org.junit.Assert.*
import org.junit.Test

class RiderToolsTest {
    private val my = TransportService.MYCITI
    private val ga = TransportService.GOLDEN_ARROW

    @Test fun `estimate subtracts fares of rides after the last balance only`() {
        var l = RiderTools.setBalance(RiderLedger(), my, 10_000, at = 100, source = BalanceSource.CARD_READ)
        l = RiderTools.recordRide(l, RideRecord("old", my, at = 50, fareCents = 2_000))
        l = RiderTools.recordRide(l, RideRecord("a", my, at = 200, fareCents = 1_950))
        l = RiderTools.recordRide(l, RideRecord("b", my, at = 300))
        val e = RiderTools.estimate(l, my)!!
        assertEquals(8_050L, e.cents); assertEquals(2, e.ridesSince); assertEquals(1, e.unpricedSince)
        assertEquals(BalanceSource.CARD_READ, e.base.source)
    }

    @Test fun `a newer balance resets the estimate and operators stay independent`() {
        var l = RiderTools.setBalance(RiderLedger(), my, 5_000, 100, BalanceSource.MANUAL)
        l = RiderTools.recordRide(l, RideRecord("a", my, 150, fareCents = 1_000))
        l = RiderTools.setBalance(l, my, 7_000, 200, BalanceSource.CARD_READ)
        l = RiderTools.recordRide(l, RideRecord("g", ga, 250, fareCents = 3_000))
        assertEquals(7_000L, RiderTools.estimate(l, my)!!.cents)
        assertNull(RiderTools.estimate(l, ga))
        assertEquals(listOf("g"), RiderTools.history(l, ga).map { it.id })
        val cleared = RiderTools.clear(l, my)
        assertNull(RiderTools.estimate(cleared, my)); assertEquals(1, cleared.rides.size)
    }

    @Test fun `estimate never goes below zero`() {
        var l = RiderTools.setBalance(RiderLedger(), my, 1_000, 0, BalanceSource.MANUAL)
        l = RiderTools.recordRide(l, RideRecord("a", my, 10, fareCents = 5_000))
        assertEquals(0L, RiderTools.estimate(l, my)!!.cents)
    }

    @Test fun `trains and silly amounts are refused and records stay bounded`() {
        assertThrows(IllegalArgumentException::class.java) { RiderTools.setBalance(RiderLedger(), TransportService.PRASA, 100, 0, BalanceSource.MANUAL) }
        assertThrows(IllegalArgumentException::class.java) { RiderTools.setBalance(RiderLedger(), my, -1, 0, BalanceSource.MANUAL) }
        var l = RiderLedger()
        for (i in 0 until RiderTools.MAX_RIDES + 5) l = RiderTools.recordRide(l, RideRecord("r$i", my, i.toLong()))
        assertEquals(RiderTools.MAX_RIDES, l.rides.size)
        assertEquals("r5", l.rides.first().id)
        assertEquals(RiderTools.MAX_RIDES - 1, RiderTools.deleteRide(l, "r5").rides.size)
    }
}
