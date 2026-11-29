package za.co.cttrains.app.data

import kotlinx.serialization.encodeToString
import za.co.cttrains.core.BusTimingSample

/** Only confirmed timing pairs. Route samples and this store are local to the installation. */
class BusTimingStore(private val store: FeatureStore) {
    private val key = "personal-bus-timings"

    suspend fun read(): List<BusTimingSample> =
        store.store.readLocal(key)?.let { store.json.decodeFromString<List<BusTimingSample>>(it) }.orEmpty()

    suspend fun save(sample: BusTimingSample) {
        store.store.updateLocal(key, "[]") { raw ->
            val rows = store.json.decodeFromString<List<BusTimingSample>>(raw)
            val cutoff = sample.alightedAt - 56 * 24 * 60 * 60_000L
            store.json.encodeToString(
                (rows.filter { it.alightedAt >= cutoff && (it.corridor != sample.corridor || it.originSlot != sample.originSlot) } + sample)
                    .sortedBy { it.alightedAt }.takeLast(256),
            )
        }
    }

    suspend fun clear() = store.store.writeLocal(key, "[]")
}
