package za.co.cttrains.app.ui.lab

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import za.co.cttrains.app.PlannerOption
import za.co.cttrains.app.ui.money
import za.co.cttrains.core.LabTiming
import za.co.cttrains.core.OperatorComparison
import za.co.cttrains.core.OperatorComparisonResult
import za.co.cttrains.core.TransportService
import za.co.cttrains.core.TripSummary

internal fun PlannerOption.summary() = TripSummary(
    service, estimate.departureAt, estimate.arrivalAt, estimate.totalMinutes, fares.firstOrNull()?.cents,
    timed = estimate.totalMinutes != null,
)

internal fun compareOperators(options: List<PlannerOption>, order: List<TransportService>): OperatorComparisonResult =
    OperatorComparison.compare(options.map { it.summary() }, order)

/** Side-by-side figures for each operator in this search. Shown only when two or more operators have trips. */
@Composable
internal fun OperatorCompareCard(result: OperatorComparisonResult, allDay: Boolean, modifier: Modifier = Modifier) {
    val c = LocalLab.current
    LabCard(modifier.testTag("lab-compare")) {
        LabSectionTitle("Compare operators")
        result.rows.forEach { row ->
            val badges = buildList {
                if (result.fastest == row.service) add("Fastest")
                if (result.earliestArrival == row.service) add("Arrives first")
                if (result.cheapest == row.service) add("Cheapest")
                if (allDay && result.mostTrips == row.service) add("Most trips")
            }
            val first = row.firstDepartureAt?.let(LabTiming::clock)
            val last = row.lastDepartureAt?.let(LabTiming::clock)
            val facts = buildList {
                add("${row.trips} ${if (row.trips == 1) "trip" else "trips"}")
                if (first != null) add(if (allDay && last != null && last != first) "$first–$last" else "first $first")
                row.fastestMinutes?.let { add("from $it min door to door") }
                row.cheapestCents?.let { add("single ${money(it)}") }
            }
            Column(Modifier.fillMaxWidth().testTag("lab-compare-${row.service.name}").semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModeBadge(row.service.labMode())
                    if (badges.isNotEmpty()) Text(badges.joinToString(" · "), style = LabType.label, color = c.ink)
                }
                Text(facts.joinToString(" · "), style = LabType.small, color = c.muted)
            }
        }
        Text("Fastest and first arrival count only complete, timed trips. Prices are published single fares or your own corrections.",
            style = LabType.small, color = c.muted)
    }
}

/** A tappable operator header in the full-day view; the arrow turns as the section opens and closes. */
@Composable
internal fun DaySectionHeader(service: TransportService, count: Int, first: Long?, last: Long?, open: Boolean, onToggle: () -> Unit) {
    val c = LocalLab.current
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "daySectionArrow")
    val span = if (first != null && last != null) " · ${LabTiming.clock(first)}–${LabTiming.clock(last)}" else ""
    Row(
        Modifier.fillMaxWidth().heightIn(min = LabTouch).animateContentSize()
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics {
                contentDescription = "${service.labMode().label}, $count trips$span"
                stateDescription = if (open) "Expanded" else "Collapsed"
            }
            .testTag("lab-day-section-${service.name}")
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ModeBadge(service.labMode())
        Text("$count ${if (count == 1) "trip" else "trips"}$span", style = LabType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
        Icon(Icons.Filled.ExpandMore, contentDescription = null, tint = c.ink, modifier = Modifier.rotate(turn))
    }
}
