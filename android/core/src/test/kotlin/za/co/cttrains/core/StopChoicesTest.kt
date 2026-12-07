package za.co.cttrains.core

import org.junit.Assert.*
import org.junit.Test

class StopChoicesTest {
    private val here = GeoPoint(-33.92, 18.42)
    private val near = GeoPoint(-33.921, 18.421)
    private val far = GeoPoint(-34.05, 18.60)

    @Test fun `operators are told apart by endpoint id`() {
        assertEquals(TransportService.MYCITI, StopChoices.service("bus:MYCITI:1001"))
        assertEquals(TransportService.GOLDEN_ARROW, StopChoices.service("bus:GOLDEN_ARROW:44"))
        assertEquals(TransportService.PRASA, StopChoices.service("station:cape town"))
        assertNull(StopChoices.service("spot:home"))
    }

    @Test fun `a stop becomes a quick pick only after more than five choices`() {
        var list = emptyList<StopChoice>()
        repeat(5) { list = StopChoices.record(list, "bus:MYCITI:1", "Civic Centre", here, it.toLong()) }
        assertTrue(StopChoices.quickPicks(list).isEmpty())
        list = StopChoices.record(list, "bus:MYCITI:1", "Civic Centre", here, 9)
        assertEquals(listOf("bus:MYCITI:1"), StopChoices.quickPicks(list).map { it.id })
        assertEquals(6, list.single().count)
    }

    @Test fun `pins show first and unpinning an unused stop forgets it`() {
        var list = StopChoices.record(emptyList(), "bus:MYCITI:1", "Civic Centre", here, 1)
        repeat(6) { list = StopChoices.record(list, "bus:MYCITI:1", "Civic Centre", here, 2) }
        list = StopChoices.setPinned(list, "bus:GOLDEN_ARROW:9", "Unibell", far, true, 3)
        assertEquals(listOf("bus:GOLDEN_ARROW:9", "bus:MYCITI:1"), StopChoices.quickPicks(list).map { it.id })
        list = StopChoices.setPinned(list, "bus:GOLDEN_ARROW:9", "Unibell", far, false, 4)
        assertEquals(listOf("bus:MYCITI:1"), list.map { it.id })
    }

    @Test fun `matches rank exact names first then nearest first`() {
        val matches = listOf(
            StopMatch("far prefix", 880, far), StopMatch("near prefix", 870, near),
            StopMatch("exact far", 1000, far), StopMatch("loose near", 300, here))
        assertEquals(listOf("exact far", "near prefix", "far prefix", "loose near"), StopChoices.rank(matches, here).map { it.item })
        // Without a location the better name wins inside each group.
        assertEquals(listOf("exact far", "far prefix", "near prefix", "loose near"), StopChoices.rank(matches, null).map { it.item })
    }

    @Test fun `own places lead their group`() {
        val matches = listOf(StopMatch("stop", 900, near), StopMatch("home", 880, far, ownPlace = true))
        assertEquals("home", StopChoices.rank(matches, here).first().item)
    }

    @Test fun `history stays bounded but keeps pins`() {
        var list = StopChoices.setPinned(emptyList(), "pin", "Pinned", here, true, 0)
        for (i in 0 until StopChoices.MAX_KEPT + 20) list = StopChoices.record(list, "s$i", "Stop $i", here, i.toLong())
        assertEquals(StopChoices.MAX_KEPT, list.size)
        assertTrue(list.any { it.id == "pin" })
    }
}
