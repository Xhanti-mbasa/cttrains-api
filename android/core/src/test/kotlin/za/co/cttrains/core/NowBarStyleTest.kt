package za.co.cttrains.core

import org.junit.Assert.*
import org.junit.Test

class NowBarStyleTest {
    private fun step(id: String, kind: DirectionKind, title: String, detail: String = "", at: Long? = null) =
        DirectionStep(id, kind, title, detail, null, scheduledAt = at)

    private val plan = DirectionsPlan("p", "Home to work", listOf(
        step("w1", DirectionKind.WALK, "Walk to Unibell"),
        step("board:0", DirectionKind.BOARD, "Board train 3503", "Unibell · Platform 2 · Central line", at = 1_765_000_800_000),
        step("ride:0", DirectionKind.RIDE, "Get off at Cape Town", "Train 3503 · Unibell → Cape Town"),
        step("board", DirectionKind.BOARD, "Board MyCiTi", "Civic Centre · T01"),
        step("ride", DirectionKind.RIDE, "Get off at Table View", "T01"),
        step("w2", DirectionKind.WALK, "Walk to Work"),
    ), 0, 0)

    @Test fun `each step takes its operator card colour and rides inherit the boarding operator`() {
        assertEquals(listOf(null, TransportService.PRASA, TransportService.PRASA, TransportService.MYCITI, TransportService.MYCITI, null), NowBarStyle.modes(plan))
        val segments = NowBarStyle.segments(plan)
        assertEquals(100, segments.sumOf { it.length })
        assertEquals(TransportService.MYCITI.color, segments[4].color)
        assertEquals(NowBarStyle.WALK_COLOR, segments[0].color)
    }

    @Test fun `boarding markers sit where each vehicle starts`() {
        assertEquals(listOf(16 to TransportService.PRASA.color, 48 to TransportService.MYCITI.color), NowBarStyle.boardingPoints(plan))
    }

    @Test fun `chip shows pause, boarding time or minutes and stays short`() {
        val session = DirectionsSession(plan, index = 1, startedAt = 0)
        assertEquals("Paused", NowBarStyle.chip(session.copy(paused = true), null))
        assertTrue(NowBarStyle.chip(session, null).matches(Regex("\\d\\d:\\d\\d")))
        assertEquals("7m", NowBarStyle.chip(session.copy(index = 0), DirectionGuidance("Walk", "", minutes = 7)))
        assertTrue(listOf(session, session.copy(index = 0), session.copy(index = 9)).all { NowBarStyle.chip(it, null).length <= 7 })
    }

    @Test fun `accent follows the current or next vehicle`() {
        assertEquals(TransportService.PRASA.color, NowBarStyle.accent(DirectionsSession(plan, 0, 0)))
        assertEquals(TransportService.MYCITI.color, NowBarStyle.accent(DirectionsSession(plan, 3, 0)))
    }
}
