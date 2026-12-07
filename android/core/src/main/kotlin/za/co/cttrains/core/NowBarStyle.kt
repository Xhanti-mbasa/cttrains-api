package za.co.cttrains.core

import java.time.Instant
import java.time.format.DateTimeFormatter

/**
 * How an active journey looks in the Now Bar and other live notification surfaces: one progress
 * segment per step in that step's card colour, markers where you board, and a short status chip.
 */
object NowBarStyle {
    /** Neutral colour for walking segments, between the operator card colours. */
    const val WALK_COLOR = "#7A8A86"

    data class Segment(val mode: TransportService?, val color: String, val length: Int)

    /** The operator each step belongs to; walking is null. A ride inherits the operator it was boarded on. */
    fun modes(plan: DirectionsPlan): List<TransportService?> {
        var current: TransportService? = null
        return plan.steps.map { step ->
            when (step.kind) {
                DirectionKind.WALK -> { current = null; null }
                DirectionKind.BOARD -> operatorOf(step).also { current = it }
                DirectionKind.RIDE -> current ?: operatorOf(step)
            }
        }
    }

    private fun operatorOf(step: DirectionStep): TransportService {
        val text = "${step.title} ${step.detail}"
        return when {
            text.contains(TransportService.MYCITI.title, ignoreCase = true) -> TransportService.MYCITI
            text.contains(TransportService.GOLDEN_ARROW.title, ignoreCase = true) -> TransportService.GOLDEN_ARROW
            else -> TransportService.PRASA
        }
    }

    /** Equal-length segments that add up to exactly 100, matching the guidance progress scale. */
    fun segments(plan: DirectionsPlan): List<Segment> {
        val modes = modes(plan)
        if (modes.isEmpty()) return listOf(Segment(null, WALK_COLOR, 100))
        val base = 100 / modes.size
        return modes.mapIndexed { i, mode ->
            Segment(mode, mode?.color ?: WALK_COLOR, if (i == modes.lastIndex) 100 - base * (modes.size - 1) else base)
        }
    }

    /** Progress positions (0–100) of each boarding, so stops show as markers on the bar. */
    fun boardingPoints(plan: DirectionsPlan): List<Pair<Int, String>> {
        val segments = segments(plan)
        val modes = modes(plan)
        var at = 0
        return plan.steps.mapIndexedNotNull { i, step ->
            val start = at
            at += segments[i].length
            if (step.kind == DirectionKind.BOARD && start in 1..99) start to (modes[i]?.color ?: WALK_COLOR) else null
        }
    }

    private val Clock = DateTimeFormatter.ofPattern("HH:mm").withZone(CapeTownZone)

    /** At most seven characters for the status chip: "Paused", a boarding time, or minutes left. */
    fun chip(session: DirectionsSession?, guidance: DirectionGuidance?): String {
        if (session?.paused == true) return "Paused"
        val step = session?.step
        if (step?.kind == DirectionKind.BOARD && step.scheduledAt != null) return Clock.format(Instant.ofEpochMilli(step.scheduledAt))
        guidance?.minutes?.let { return "${it}m" }
        return if (session?.finished == true) "Done" else "Route"
    }

    /** The current step's card colour, used as the notification accent. */
    fun accent(session: DirectionsSession?): String {
        val plan = session?.plan ?: return TransportService.PRASA.color
        val modes = modes(plan)
        return modes.getOrNull(session.index)?.color
            ?: modes.drop(session.index).firstOrNull { it != null }?.color
            ?: TransportService.PRASA.color
    }
}
