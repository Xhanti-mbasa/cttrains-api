package za.co.cttrains.app.ui.lab

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import za.co.cttrains.app.ChainState
import za.co.cttrains.app.PlannerOption
import za.co.cttrains.app.PlannerRequest
import za.co.cttrains.core.*

private fun PlannerOption.arriveAt() = estimate.arrivalAt ?: (estimate.departureAt + rideMinutes * 60_000L)

/** Time needed between two legs: the known walks plus five minutes, or ten when walks are unknown. */
private fun changeMinutes(previous: PlannerOption, next: PlannerOption, at: WalkEndpoint): Int {
    val off = previous.walks.firstOrNull { it.to == at }?.minutes
    val on = next.accessMinutes(at)
    return if (off == null && on == null) 10 else (off ?: 0) + (on ?: 0) + 5
}

private fun legOptions(state: ChainState, leg: Int): List<PlannerOption> = state.legs[leg].flatMap { section ->
    // Golden Arrow trips without a surveyed stop still count, using their published major-stop times.
    section.options + section.candidates.flatMap { it.options(state.requests[leg].date) }.distinctBy { it.bus?.trip?.calls }
}

/** Whole trips across every added stop. Tapping a leg opens that leg's ordinary trip screen. */
internal fun LazyListScope.chainResults(
    state: ChainState, current: Boolean, after: Long?, visible: Int, onMore: () -> Unit,
    onOpen: (PlannerOption, PlannerRequest?) -> Unit,
) {
    if (state.loading) item(key = "chain-loading") {
        val c = LocalLab.current
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = c.ink)
            Text(state.progress.ifBlank { "Checking timetables…" }, style = LabType.body, color = c.muted)
        }
    }
    state.error?.let { error -> item(key = "chain-error") { LabStateCard("Couldn’t plan", "This trip couldn’t be checked", error, null) } }
    if (!current || state.loading || state.error != null || state.legs.size != state.requests.size) return

    val all = state.legs.indices.map { legOptions(state, it) }
    val empty = all.indexOfFirst { it.isEmpty() }
    if (empty >= 0) {
        item(key = "chain-empty") {
            val request = state.requests[empty]
            LabStateCard("Stop ${empty + 1}", "No trip from ${request.from.label} to ${request.to.label}",
                state.legs[empty].mapNotNull { it.issue }.joinToString(" ").ifBlank { "Try another mode for this leg." }, null)
        }
        return
    }
    val usable = all.mapIndexed { i, options -> if (i == 0 && after != null) options.filter { it.estimate.departureAt >= after } else options }
    val trips = TripChain.chain(usable, { TripChain.Times(it.estimate.departureAt, it.arriveAt()) }) { previous, next ->
        changeMinutes(previous, next, state.requests[usable.indexOfFirst { previous in it }].to)
    }
    if (trips.isEmpty()) {
        item(key = "chain-none") {
            LabStateCard("No connection", "These legs don’t connect on this day",
                "Each leg has departures, but none leaves late enough after the leg before it. Try an earlier time, another date or another mode.", null)
        }
        return
    }
    items(trips.take(visible), key = { trip -> "chain-" + trip.joinToString("|") { it.id } }) { trip ->
        val c = LocalLab.current
        val start = trip.first().estimate.departureAt
        val end = trip.last().arriveAt()
        LabCard(Modifier.testTag("lab-chain")) {
            Text("${LabTiming.clock(start)} → ${LabTiming.clock(end)}", style = LabType.timeMedium, color = c.ink)
            Text(LabTiming.duration(((end - start) / 60_000L).toInt()) + " in total", style = LabType.bodyStrong, color = c.ink)
            trip.forEachIndexed { i, option ->
                if (i > 0) {
                    val wait = ((option.estimate.departureAt - trip[i - 1].arriveAt()) / 60_000L).toInt()
                    HorizontalDivider(color = c.line)
                    Text("${LabTiming.duration(wait)} to change at ${state.requests[i].from.label}", style = LabType.small, color = c.muted)
                }
                Column(Modifier.fillMaxWidth().heightIn(min = LabTouch)
                    .clickableRow("Open leg ${i + 1}") { onOpen(option, state.requests[i]) }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ModeBadge(option.service.labMode(), option.bus?.trip?.route ?: option.rail?.legs?.first()?.line?.ifBlank { null })
                    val estimated = option.busTiming?.let { !it.boardingPublished || !it.alightingPublished } == true
                    Text("${if (estimated) "≈ " else ""}${LabTiming.clock(option.estimate.departureAt)} ${option.board}", style = LabType.bodyStrong, color = c.ink)
                    Text("${if (estimated) "≈ " else ""}${LabTiming.clock(option.arriveAt())} ${option.alight}", style = LabType.bodyStrong, color = c.ink)
                    option.rail?.takeIf { it.transfers > 0 }?.let { Text(LabTiming.changes(it.transfers), style = LabType.small, color = c.muted) }
                }
            }
        }
    }
    if (trips.size > visible) item(key = "chain-more") { LabSecondaryButton("Show more", onMore, Modifier.fillMaxWidth()) }
    item(key = "chain-note") {
        Text("Published schedules, not live positions. Changes allow 10 minutes, or your walk plus 5 when walking times are on. Check the walk between stops.",
            style = LabType.small, color = LocalLab.current.muted)
    }
}
