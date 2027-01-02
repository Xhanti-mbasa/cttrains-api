package za.co.cttrains.core

/** Joins separately planned legs (Blue Downs → Woodstock, then Woodstock → Newlands) into whole trips. */
object TripChain {
    data class Times(val departAt: Long, val arriveAt: Long)

    /**
     * One chain per first-leg departure: every later leg takes the connection that arrives earliest after
     * the previous arrival plus [changeMinutes]. Of chains that finish together only the latest start is kept.
     */
    fun <T> chain(legs: List<List<T>>, times: (T) -> Times, changeMinutes: (previous: T, next: T) -> Int): List<List<T>> {
        if (legs.isEmpty() || legs.any { it.isEmpty() }) return emptyList()
        val chains = legs.first().mapNotNull { first ->
            val trip = mutableListOf(first)
            for (options in legs.drop(1)) {
                val previous = trip.last()
                val next = options
                    .filter { times(it).departAt >= times(previous).arriveAt + changeMinutes(previous, it) * 60_000L }
                    .minWithOrNull(compareBy<T> { times(it).arriveAt }.thenByDescending { times(it).departAt })
                    ?: return@mapNotNull null
                trip += next
            }
            trip.toList()
        }
        return chains
            .sortedWith(compareBy<List<T>> { times(it.last()).arriveAt }.thenByDescending { times(it.first()).departAt })
            .distinctBy { times(it.last()).arriveAt }
            .sortedBy { times(it.first()).departAt }
    }
}
