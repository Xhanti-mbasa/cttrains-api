package za.co.cttrains.core

/** One planned trip reduced to the figures operators are compared on. */
data class TripSummary(
    val service: TransportService,
    val departureAt: Long,
    val arrivalAt: Long?,
    val totalMinutes: Int?,
    val fareCents: Long?,
    /** False for published reference times that aren't a timed trip from these places. */
    val timed: Boolean = true,
)

data class OperatorSummary(
    val service: TransportService,
    val trips: Int,
    val firstDepartureAt: Long?,
    val lastDepartureAt: Long?,
    val fastestMinutes: Int?,
    val earliestArrivalAt: Long?,
    val cheapestCents: Long?,
)

data class OperatorComparisonResult(
    val rows: List<OperatorSummary>,
    val fastest: TransportService?,
    val earliestArrival: TransportService?,
    val cheapest: TransportService?,
    val mostTrips: TransportService?,
) {
    /** A comparison needs at least two operators with trips. */
    val comparable: Boolean get() = rows.count { it.trips > 0 } >= 2
}

/**
 * Side-by-side summary of each operator's trips for one search. A "best" is only named when at
 * least two operators have a value and one is strictly better; ties name nobody.
 */
object OperatorComparison {
    fun compare(trips: List<TripSummary>, order: List<TransportService> = TransportService.entries): OperatorComparisonResult {
        val rows = order.mapNotNull { service ->
            val mine = trips.filter { it.service == service }
            if (mine.isEmpty()) return@mapNotNull null
            val timed = mine.filter { it.timed }
            OperatorSummary(
                service = service,
                trips = mine.size,
                firstDepartureAt = mine.minOf { it.departureAt },
                lastDepartureAt = mine.maxOf { it.departureAt },
                fastestMinutes = timed.mapNotNull { it.totalMinutes }.minOrNull(),
                earliestArrivalAt = timed.mapNotNull { it.arrivalAt }.minOrNull(),
                cheapestCents = mine.mapNotNull { it.fareCents }.minOrNull(),
            )
        }
        return OperatorComparisonResult(
            rows,
            fastest = strictBest(rows) { it.fastestMinutes?.toLong() },
            earliestArrival = strictBest(rows) { it.earliestArrivalAt },
            cheapest = strictBest(rows) { it.cheapestCents },
            mostTrips = strictBest(rows) { -it.trips.toLong() },
        )
    }

    private fun strictBest(rows: List<OperatorSummary>, value: (OperatorSummary) -> Long?): TransportService? {
        val valued = rows.mapNotNull { row -> value(row)?.let { row.service to it } }
        if (valued.size < 2) return null
        val best = valued.minOf { it.second }
        return valued.filter { it.second == best }.singleOrNull()?.first
    }
}

/** How long saved timetables are reused before the source is asked again. */
object TimetableReuse {
    /** Published bus timetables change rarely; a saved copy from the last 6 hours is reused. */
    const val BUS_MILLIS = 6 * 60 * 60 * 1000L

    fun fresh(fetchedAt: Long, now: Long, maxAgeMillis: Long = BUS_MILLIS): Boolean = now - fetchedAt in 0..maxAgeMillis
}
