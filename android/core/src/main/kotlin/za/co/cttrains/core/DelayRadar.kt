package za.co.cttrains.core

/**
 * Delay radar: a Down Detector style view of trains and buses. It combines published service notices
 * with recent rider reports and judges each line by how many different riders reported a problem
 * recently. Rider reports are observations, not official confirmation, and are labelled that way.
 */
enum class DelayLevel(val title: String) {
    NORMAL("No problems reported"),
    POSSIBLE("Possible delays"),
    LIKELY("Likely delayed"),
    OFFICIAL("Published notice"),
}

data class DelaySignal(
    val service: TransportService,
    val line: String,
    val level: DelayLevel,
    /** Different riders reporting a problem in the last [DelayRadar.WINDOW] minutes. */
    val reporters: Int,
    val officialNotices: Int,
    val latestAt: Long,
    /** Problem reports per 15-minute slot over the last two hours, oldest first. */
    val chart: List<Int>,
    /** More reports in the latest 15 minutes than in the 15 before. */
    val rising: Boolean,
    val categories: Map<ReportCategory, Int>,
    val latestNotice: String? = null,
)

object DelayRadar {
    const val WINDOW = 30 * 60_000L
    const val BUCKET = 15 * 60_000L
    const val BUCKETS = 8
    const val CHART = BUCKET * BUCKETS
    /** Published notices count for three hours; most describe a disruption on the day. */
    const val NOTICE_AGE = 3 * 60 * 60_000L
    const val LIKELY_REPORTERS = 3

    private val problems = setOf(ReportCategory.DELAYED, ReportCategory.NOT_ARRIVED, ReportCategory.CANCELLED, ReportCategory.ROAD_OBSTRUCTION)

    /** The line a report is about: its route when given, otherwise its stop. */
    fun lineOf(report: CommunityReport): String = report.route.trim().ifBlank { report.stop.trim() }

    private fun key(service: TransportService, line: String) = service to line.trim().lowercase().replace(Regex("\\s+"), " ")

    fun signals(alerts: AlertSnapshot?, reports: List<ReceivedReport>, now: Long): List<DelaySignal> {
        val recentReports = reports.filter { r ->
            r.hosted && r.report.category in problems && r.report.observedAt <= now + 30_000 && now - r.report.observedAt <= CHART
        }
        val notices = alerts?.alerts.orEmpty().filter { it.reportedAt <= now + 30_000 && now - it.reportedAt <= NOTICE_AGE }
        val byLine = linkedMapOf<Pair<TransportService, String>, String>()
        // Published notices first, so their line names are the ones shown.
        notices.forEach { byLine.putIfAbsent(key(TransportService.PRASA, it.group), it.group.trim()) }
        recentReports.forEach { byLine.putIfAbsent(key(it.report.service, lineOf(it.report)), lineOf(it.report)) }

        return byLine.map { (k, label) ->
            val (service, _) = k
            val mine = recentReports.filter { key(it.report.service, lineOf(it.report)) == k }
            // One vote per rider: their latest report counts.
            val latestPerRider = mine.groupBy { it.sender }.map { (_, list) -> list.maxBy { it.report.observedAt } }
            val reporters = latestPerRider.count { now - it.report.observedAt <= WINDOW }
            val official = notices.filter { service == TransportService.PRASA && key(TransportService.PRASA, it.group) == k }
            val chart = (0 until BUCKETS).map { i ->
                val start = now - CHART + i * BUCKET
                mine.filter { it.report.observedAt >= start && it.report.observedAt < start + BUCKET }.distinctBy { it.sender }.size
            }
            val level = when {
                official.isNotEmpty() -> DelayLevel.OFFICIAL
                reporters >= LIKELY_REPORTERS -> DelayLevel.LIKELY
                reporters >= 1 -> DelayLevel.POSSIBLE
                else -> DelayLevel.NORMAL
            }
            DelaySignal(
                service = service, line = label, level = level, reporters = reporters, officialNotices = official.size,
                latestAt = (mine.map { it.report.observedAt } + official.map { it.reportedAt }).maxOrNull() ?: 0L,
                chart = chart, rising = chart.last() > chart[BUCKETS - 2],
                categories = latestPerRider.filter { now - it.report.observedAt <= WINDOW }.groupingBy { it.report.category }.eachCount(),
                latestNotice = official.maxByOrNull { it.reportedAt }?.message,
            )
        }.sortedWith(compareByDescending<DelaySignal> { it.level.ordinal }.thenByDescending { it.reporters }.thenByDescending { it.latestAt })
    }

    private fun lines(n: Int) = if (n == 1) "1 line" else "$n lines"

    /** One line for the Now screen. */
    fun headline(signals: List<DelaySignal>): String {
        val official = signals.count { it.level == DelayLevel.OFFICIAL }
        val likely = signals.count { it.level == DelayLevel.LIKELY }
        val possible = signals.count { it.level == DelayLevel.POSSIBLE }
        return when {
            official + likely + possible == 0 -> "No delays reported right now"
            else -> listOfNotNull(
                official.takeIf { it > 0 }?.let { "${lines(it)} with notices" },
                likely.takeIf { it > 0 }?.let { "${lines(it)} likely delayed" },
                possible.takeIf { it > 0 }?.let { "${lines(it)} with possible delays" },
            ).joinToString(" · ")
        }
    }
}
