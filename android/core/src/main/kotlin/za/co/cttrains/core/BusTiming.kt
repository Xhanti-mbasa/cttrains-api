package za.co.cttrains.core

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong

internal data class BusProjection(val distance: Double, val along: Double, val point: GeoPoint, val segment: Int)

internal class BusRouteLine(val points: List<GeoPoint>) {
    val length = points.zipWithNext(NearbySuggestions::distance).sum()

    fun project(point: GeoPoint): BusProjection? {
        val latScale = 111_195.0
        val lonScale = latScale * cos(Math.toRadians(point.latitude))
        var passed = 0.0
        var best: BusProjection? = null
        for (index in 0 until points.lastIndex) {
            val a = points[index]
            val b = points[index + 1]
            val ax = (a.longitude - point.longitude) * lonScale
            val ay = (a.latitude - point.latitude) * latScale
            val dx = (b.longitude - a.longitude) * lonScale
            val dy = (b.latitude - a.latitude) * latScale
            val segment = hypot(dx, dy)
            if (segment == 0.0) continue
            val fraction = (-(ax * dx + ay * dy) / (segment * segment)).coerceIn(0.0, 1.0)
            val distance = hypot(ax + fraction * dx, ay + fraction * dy)
            if (best == null || distance < best.distance) {
                best = BusProjection(distance, passed + fraction * segment,
                    GeoPoint(a.latitude + fraction * (b.latitude - a.latitude), a.longitude + fraction * (b.longitude - a.longitude)), index)
            }
            passed += NearbySuggestions.distance(a, b)
        }
        return best
    }

    fun between(start: BusProjection, end: BusProjection): List<GeoPoint> =
        (listOf(start.point) + points.subList(start.segment + 1, end.segment + 1) + end.point).distinct()
}

@Serializable data class BusTimingSample(
    val corridor: String, val originSlot: Long, val boardedAt: Long, val alightedAt: Long,
    val checkpointsSeconds: Map<Int, Int> = emptyMap(),
)

@Serializable data class BusStopTiming(
    val corridor: String,
    val originAt: Long,
    val boardingAt: Long,
    val alightingAt: Long,
    val board: WalkEndpoint,
    val alight: WalkEndpoint,
    val route: List<GeoPoint>,
    val boardingPublished: Boolean = false,
    val alightingPublished: Boolean = false,
    val sampleCount: Int = 0,
) {
    val minutes get() = ((alightingAt - boardingAt) / 60_000.0).roundToLong().toInt().coerceAtLeast(1)
}

data class BusStopReminder(val boardingAt: Long, val stop: String, val walkMinutes: Int?) {
    val readyAt = boardingAt - 3 * 60_000L
    val leaveAt = if (walkMinutes == null) null else readyAt - walkMinutes * 60_000L
    val checkAt = minOf(boardingAt - 10 * 60_000L, leaveAt ?: Long.MAX_VALUE)
}

object BusTiming {
    private const val LOCAL_METRES_PER_MINUTE = 25_000.0 / 60
    private const val MINUTE = 60_000L
    private const val RETENTION = 56 * 24 * 60 * MINUTE

    /** Both requested poles and the timed bounds must line up with the same directed surveyed corridor. */
    internal fun estimate(
        journey: BusJourney, line: BusRouteLine, date: LocalDate,
        start: WalkEndpoint, end: WalkEndpoint,
        firstPoint: GeoPoint, lastPoint: GeoPoint,
        boardingPublished: Boolean, alightingPublished: Boolean,
        samples: List<BusTimingSample>, now: Long,
    ): BusStopTiming? {
        val first = line.project(firstPoint)?.takeIf { it.distance <= 400 } ?: return null
        val last = line.project(lastPoint)?.takeIf { it.distance <= 400 } ?: return null
        val board = line.project(start.point)?.takeIf { it.distance <= 65 } ?: return null
        val alight = line.project(end.point)?.takeIf { it.distance <= 65 } ?: return null
        if (last.along <= first.along || first.along > board.along + 60 || alight.along > last.along + 60 || alight.along - board.along < 450) return null
        val firstAt = JourneyComparison.requestedAt(date.toString(), journey.departure.time)
        val lastAt = firstAt + journey.minutes * MINUTE
        if (lastAt <= firstAt) return null
        val distance = last.along - first.along
        fun clock(point: BusProjection): Long {
            val offset = (point.along - first.along).coerceIn(0.0, distance)
            val remaining = distance - offset
            val duration = (lastAt - firstAt).toDouble()
            val interpolated = duration * offset / distance
            val localOffset = when {
                distance <= 10_000 -> interpolated
                offset <= 5_000 -> offset / LOCAL_METRES_PER_MINUTE * MINUTE
                remaining <= 5_000 -> duration - remaining / LOCAL_METRES_PER_MINUTE * MINUTE
                else -> interpolated
            }
            return firstAt + (localOffset.coerceIn(0.0, duration) / MINUTE).roundToLong() * MINUTE
        }
        val originAt = JourneyComparison.requestedAt(date.toString(), journey.trip.calls.first().time)
        val boardAt = if (boardingPublished) firstAt else clock(board)
        val alightAt = if (alightingPublished) lastAt else clock(alight)
        if (alightAt <= boardAt) return null
        // Use the timetable number, actual trip ends and direction-specific poles across timetable revisions.
        fun pin(point: GeoPoint) = "${(point.latitude * 10_000).roundToLong()}:${(point.longitude * 10_000).roundToLong()}"
        val corridor = listOf(journey.timetable.service.name, journey.trip.route,
            journey.trip.calls.first().id, journey.trip.calls.last().id, pin(start.point), pin(end.point)).joinToString("|")
        val path = line.between(board, alight).let { points ->
            if (points.size <= 1_000) points
            else points.filterIndexed { index, _ -> index % ((points.size + 998) / 999) == 0 || index == points.lastIndex }
        }
        if (path.size < 2) return null
        return applyHistory(BusStopTiming(corridor, originAt, boardAt, alightAt, start, end, path, boardingPublished, alightingPublished), samples, now)
    }

    fun applyHistory(timing: BusStopTiming, samples: List<BusTimingSample>, now: Long): BusStopTiming {
        val slot = Instant.ofEpochMilli(timing.originAt).atZone(CapeTownZone)
        val recent = samples.filter { sample ->
            sample.corridor == timing.corridor && now - sample.alightedAt in 0..RETENTION &&
                sample.alightedAt - sample.boardedAt in MINUTE..(180 * MINUTE) &&
                abs(sample.boardedAt - sample.originSlot - (timing.boardingAt - timing.originAt)) <= 30 * MINUTE &&
                Instant.ofEpochMilli(sample.originSlot).atZone(CapeTownZone).let {
                    it.dayOfWeek == slot.dayOfWeek && abs(it.toLocalTime().toSecondOfDay() - slot.toLocalTime().toSecondOfDay()) <= 15 * 60
                }
        }.takeLast(15)
        if (recent.isEmpty()) return timing
        fun median(values: List<Long>) = values.sorted()[values.size / 2]
        fun blend(baseline: Long, observed: Long): Long =
            baseline + ((observed - baseline) * minOf(recent.size, 3) / 3.0 / MINUTE).roundToLong() * MINUTE
        val board = if (timing.boardingPublished) timing.boardingAt else timing.originAt +
            blend(timing.boardingAt - timing.originAt, median(recent.map { it.boardedAt - it.originSlot })).coerceAtLeast(0)
        val end = if (timing.alightingPublished) timing.alightingAt else board +
            blend(timing.alightingAt - timing.boardingAt, median(recent.map { it.alightedAt - it.boardedAt }))
        if (end <= board) return timing
        return timing.copy(boardingAt = board, alightingAt = end, sampleCount = recent.size)
    }
}

data class BusRideFix(val point: GeoPoint, val at: Long, val accuracy: Double, val speedMps: Double?)
enum class BusRideStage { WAITING, BOARD_PROMPT, RIDING, ARRIVAL_PROMPT }

/** A bounded session recognises evidence and asks the rider to confirm both events. */
class BusRideEvidence(private val timing: BusStopTiming) {
    private val line = BusRouteLine(timing.route)
    var stage = BusRideStage.WAITING
        private set
    var boardedAt: Long? = null
        private set
    private var arrivedAt: Long? = null
    private var dwellSince: Long? = null
    private var waitedAt: Long? = null
    private var movement: Pair<Long, Double>? = null
    private var last: BusRideFix? = null
    private var lastProgress: Pair<Long, Double>? = null
    private val checkpoints = mutableMapOf<Int, Int>()

    fun check(fix: BusRideFix): BusRideStage {
        if (!fix.point.valid || fix.accuracy !in 0.0..35.0 || fix.at <= (last?.at ?: 0)) return stage
        val previous = last
        last = fix
        val gap = previous?.let { fix.at - it.at }
        val speed = fix.speedMps?.takeIf { it.isFinite() && it >= 0 } ?: previous?.takeIf { gap!! in 2_000..45_000 }
            ?.let { NearbySuggestions.distance(it.point, fix.point) / (gap!! / 1_000.0) }
        val progress = line.project(fix.point)
        if (stage == BusRideStage.WAITING) {
            val inFence = NearbySuggestions.distance(fix.point, timing.board.point) <= 42
            if (inFence && speed != null && speed <= 1.2) {
                if (dwellSince == null || gap == null || gap > 45_000) dwellSince = fix.at
                if (fix.at - dwellSince!! >= 120_000) waitedAt = fix.at
                movement = null
                return stage
            }
            dwellSince = null
            if (waitedAt?.let { fix.at - it in 0..300_000 } != true ||
                abs(fix.at - timing.boardingAt) > 5 * 60_000 || speed == null || speed !in 5.55..8.34 ||
                progress == null || progress.distance > 45 || progress.along > 1_000) {
                movement = null
                lastProgress = null
                return stage
            }
            val first = movement ?: (fix.at to progress.along).also { movement = it }
            val prior = lastProgress
            lastProgress = fix.at to progress.along
            if (prior != null && fix.at - prior.first < 45_000 && progress.along < prior.second - 25) {
                movement = null
                return stage
            }
            if (fix.at - first.first > 65_000) movement = fix.at to progress.along
            if (fix.at - first.first in 12_000..65_000 && progress.along - first.second >= 90) {
                boardedAt = first.first
                stage = BusRideStage.BOARD_PROMPT
            }
        } else if (stage == BusRideStage.RIDING) {
            if (progress != null && progress.distance <= 55 && speed != null && speed > 2.3) {
                val prior = lastProgress
                lastProgress = fix.at to progress.along
                if (prior != null && progress.along > prior.second && fix.at - prior.first in 1..60_000) {
                    for (percent in listOf(25, 50, 75)) {
                        val checkpoint = line.length * percent / 100
                        if (checkpoint <= prior.second || checkpoint > progress.along || percent in checkpoints) continue
                        val fraction = (checkpoint - prior.second) / (progress.along - prior.second)
                        val at = prior.first + ((fix.at - prior.first) * fraction).roundToLong()
                        checkpoints[percent] = ((at - requireNotNull(boardedAt)) / 1000).toInt().coerceAtLeast(0)
                    }
                }
            }
            val near = NearbySuggestions.distance(fix.point, timing.alight.point) <= 140
            if (near && progress != null && line.length - progress.along <= 230 && speed != null && speed <= 2.3) {
                if (arrivedAt == null) arrivedAt = fix.at
            } else if (!near && arrivedAt?.let { fix.at - it in 0..300_000 } == true && speed != null && speed <= 2.3) {
                stage = BusRideStage.ARRIVAL_PROMPT
            } else if (!near && speed != null && speed > 4) {
                arrivedAt = null
            }
        }
        return stage
    }

    fun confirmBoarding() {
        if (stage == BusRideStage.BOARD_PROMPT) stage = BusRideStage.RIDING
    }

    fun confirmedSample(): BusTimingSample? {
        if (stage != BusRideStage.ARRIVAL_PROMPT) return null
        val first = boardedAt ?: return null
        val last = arrivedAt ?: return null
        if (last - first !in 60_000..(180 * 60_000L)) return null
        return BusTimingSample(timing.corridor, timing.originAt, first, last,
            checkpoints.filterValues { it > 0 && it * 1_000L < last - first })
    }
}
