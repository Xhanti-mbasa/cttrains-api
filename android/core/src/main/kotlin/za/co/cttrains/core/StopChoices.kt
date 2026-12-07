package za.co.cttrains.core

import kotlinx.serialization.Serializable

/** A stop, station or place the rider picked in Plan. Kept only on this phone. */
@Serializable
data class StopChoice(
    val id: String,
    val label: String,
    val point: GeoPoint,
    val count: Int = 0,
    val pinned: Boolean = false,
    val lastUsedAt: Long = 0,
)

/** A search match with its fuzzy score and where it is. */
data class StopMatch<T>(val item: T, val score: Int, val point: GeoPoint, val ownPlace: Boolean = false)

object StopChoices {
    /** A stop becomes a quick pick once it has been chosen more than this many times. */
    const val FREQUENT_AFTER = 5
    const val MAX_KEPT = 200
    const val QUICK_PICKS = 12

    /** The operator an endpoint id belongs to: "bus:MYCITI:…", "bus:GOLDEN_ARROW:…" or a train station. */
    fun service(id: String): TransportService? = when {
        id.startsWith("bus:") -> TransportService.entries.firstOrNull { id.startsWith("bus:${it.name}:") }
        id.startsWith("station:") -> TransportService.PRASA
        else -> null
    }

    /** Counts one more choice of [id], keeping the list bounded (pins are never dropped). */
    fun record(choices: List<StopChoice>, id: String, label: String, point: GeoPoint, now: Long): List<StopChoice> {
        val existing = choices.firstOrNull { it.id == id }
        val updated = (existing ?: StopChoice(id, label, point)).copy(label = label, point = point, count = (existing?.count ?: 0) + 1, lastUsedAt = now)
        return bounded(listOf(updated) + choices.filter { it.id != id })
    }

    fun setPinned(choices: List<StopChoice>, id: String, label: String, point: GeoPoint, pinned: Boolean, now: Long): List<StopChoice> {
        val existing = choices.firstOrNull { it.id == id }
        val updated = (existing ?: StopChoice(id, label, point, lastUsedAt = now)).copy(pinned = pinned)
        val rest = choices.filter { it.id != id }
        return bounded(if (!pinned && updated.count == 0) rest else listOf(updated) + rest)
    }

    /** What an empty search shows: pins first, then stops chosen more than [FREQUENT_AFTER] times. */
    fun quickPicks(choices: List<StopChoice>, limit: Int = QUICK_PICKS): List<StopChoice> {
        val pins = choices.filter { it.pinned }.sortedBy { it.label.lowercase() }
        val frequent = choices.filter { !it.pinned && it.count > FREQUENT_AFTER }
            .sortedWith(compareByDescending<StopChoice> { it.count }.thenByDescending { it.lastUsedAt })
        return (pins + frequent).take(limit)
    }

    /**
     * Orders matches: exact names first, then whole-word or prefix matches, then loose matches. Within
     * each group the rider's own places come first and, when [reference] is known, nearer stops come
     * before farther ones; without a reference the better-scoring name wins.
     */
    fun <T> rank(matches: List<StopMatch<T>>, reference: GeoPoint?, limit: Int = 30): List<StopMatch<T>> {
        fun tier(score: Int) = when { score >= 1000 -> 0; score >= 550 -> 1; else -> 2 }
        val order = compareBy<StopMatch<T>> { tier(it.score) }.thenBy { if (it.ownPlace) 0 else 1 }
            .let { base -> if (reference != null) base.thenBy { NearbySuggestions.distance(reference, it.point) } else base }
            .thenByDescending { it.score }
        return matches.sortedWith(order).take(limit)
    }

    private fun bounded(list: List<StopChoice>): List<StopChoice> {
        if (list.size <= MAX_KEPT) return list
        val keep = list.filter { it.pinned } + list.filter { !it.pinned }
            .sortedWith(compareByDescending<StopChoice> { it.count }.thenByDescending { it.lastUsedAt })
        return keep.take(MAX_KEPT)
    }
}
