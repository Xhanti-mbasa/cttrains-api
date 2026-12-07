package za.co.cttrains.core

import org.junit.Assert.*
import org.junit.Test

class DelayRadarTest {
    private val now = 1_765_000_000_000L
    private val min = 60_000L
    private fun report(sender: String, minsAgo: Long, route: String = "T01", category: ReportCategory = ReportCategory.DELAYED,
                       service: TransportService = TransportService.MYCITI, hosted: Boolean = true) =
        ReceivedReport(CommunityReport(id = "$sender-$minsAgo", service = service, stop = "Civic Centre", route = route, direction = "",
            observedAt = now - minsAgo * min, category = category), sender, "e-$sender-$minsAgo", now, hosted)

    @Test fun `three different riders within half an hour make a line likely delayed`() {
        val s = DelayRadar.signals(null, listOf(report("a", 5), report("b", 10), report("c", 20)), now).single()
        assertEquals(DelayLevel.LIKELY, s.level); assertEquals(3, s.reporters)
        assertEquals(TransportService.MYCITI, s.service); assertEquals("T01", s.line)
    }

    @Test fun `one rider reporting many times is one vote`() {
        val s = DelayRadar.signals(null, (1..6L).map { report("a", it) }, now).single()
        assertEquals(DelayLevel.POSSIBLE, s.level); assertEquals(1, s.reporters)
    }

    @Test fun `old, unshared and non-problem reports don't count`() {
        val signals = DelayRadar.signals(null, listOf(report("a", 200), report("b", 5, hosted = false),
            report("c", 5, category = ReportCategory.OTHER)), now)
        assertTrue(signals.isEmpty())
    }

    @Test fun `reports from earlier in the chart show without raising the level`() {
        val s = DelayRadar.signals(null, listOf(report("a", 50), report("b", 70)), now).single()
        assertEquals(DelayLevel.NORMAL, s.level)
        assertEquals(DelayRadar.BUCKETS, s.chart.size); assertEquals(2, s.chart.sum())
        assertFalse(s.rising)
    }

    @Test fun `published notices win and lines sort by severity`() {
        val alerts = AlertSnapshot("today", now, listOf(ServiceAlert("1", "Central Line", "Train 3503 delayed 20 minutes", now - 30 * min, "07:40", "delay", listOf("3503"))))
        val signals = DelayRadar.signals(alerts, listOf(report("a", 5, route = "Bus 2"), report("x", 3, route = "central line", service = TransportService.PRASA)), now)
        assertEquals(DelayLevel.OFFICIAL, signals.first().level)
        assertEquals("Central Line", signals.first().line)
        assertEquals(1, signals.first().reporters) // a rider report on the same line joins it
        assertEquals("Train 3503 delayed 20 minutes", signals.first().latestNotice)
        assertEquals("1 line with notices · 1 line with possible delays", DelayRadar.headline(signals))
    }

    @Test fun `a fresh burst is rising`() {
        val s = DelayRadar.signals(null, listOf(report("a", 2), report("b", 4), report("c", 20)), now).single()
        assertTrue(s.rising)
    }

    @Test fun `quiet radar says so`() {
        assertEquals("No delays reported right now", DelayRadar.headline(emptyList()))
    }
}
