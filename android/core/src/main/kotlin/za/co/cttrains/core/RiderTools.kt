package za.co.cttrains.core

import kotlinx.serialization.Serializable

/**
 * The rider's own card and ride records for MyCiTi and Golden Arrow. Everything here is a personal
 * record kept on the phone: it is not an operator account and not a validated card transaction.
 */
@Serializable
enum class BalanceSource { CARD_READ, MANUAL }

@Serializable
data class CardBalanceEntry(val service: TransportService, val cents: Long, val setAt: Long, val source: BalanceSource)

@Serializable
data class RideRecord(
    val id: String,
    val service: TransportService,
    val at: Long,
    val from: String = "",
    val to: String = "",
    /** What the rider says the trip cost, if they know. */
    val fareCents: Long? = null,
)

@Serializable
data class RiderLedger(val balances: List<CardBalanceEntry> = emptyList(), val rides: List<RideRecord> = emptyList())

data class CardEstimate(
    val service: TransportService,
    /** Last balance set or read, minus fares of rides recorded after it. Never below zero. */
    val cents: Long,
    val base: CardBalanceEntry,
    val ridesSince: Int,
    /** Rides since the base balance that have no fare, so the estimate may be too high. */
    val unpricedSince: Int,
)

object RiderTools {
    const val MAX_RIDES = 500
    const val MAX_BALANCES = 50
    private const val MAX_CENTS = 10_000_00L

    fun setBalance(ledger: RiderLedger, service: TransportService, cents: Long, at: Long, source: BalanceSource): RiderLedger {
        require(service != TransportService.PRASA) { "Card tools are for bus operators." }
        require(cents in 0..MAX_CENTS) { "Enter a balance between R0 and R10 000." }
        val entry = CardBalanceEntry(service, cents, at, source)
        return ledger.copy(balances = (ledger.balances + entry).sortedBy { it.setAt }.takeLast(MAX_BALANCES))
    }

    fun recordRide(ledger: RiderLedger, ride: RideRecord): RiderLedger {
        require(ride.service != TransportService.PRASA) { "Card tools are for bus operators." }
        require(ride.fareCents == null || ride.fareCents in 0..MAX_CENTS) { "Enter a fare between R0 and R10 000." }
        val clean = ride.copy(from = ride.from.trim().take(80), to = ride.to.trim().take(80))
        return ledger.copy(rides = (ledger.rides.filter { it.id != ride.id } + clean).sortedBy { it.at }.takeLast(MAX_RIDES))
    }

    fun deleteRide(ledger: RiderLedger, id: String): RiderLedger = ledger.copy(rides = ledger.rides.filter { it.id != id })

    /** Forgets one operator's balances and rides, leaving the other operator's untouched. */
    fun clear(ledger: RiderLedger, service: TransportService): RiderLedger =
        RiderLedger(ledger.balances.filter { it.service != service }, ledger.rides.filter { it.service != service })

    fun estimate(ledger: RiderLedger, service: TransportService): CardEstimate? {
        val base = ledger.balances.filter { it.service == service }.maxByOrNull { it.setAt } ?: return null
        val since = ledger.rides.filter { it.service == service && it.at > base.setAt }
        val spent = since.sumOf { it.fareCents ?: 0L }
        return CardEstimate(service, (base.cents - spent).coerceAtLeast(0), base, since.size, since.count { it.fareCents == null })
    }

    /** Newest first, one operator. */
    fun history(ledger: RiderLedger, service: TransportService): List<RideRecord> =
        ledger.rides.filter { it.service == service }.sortedByDescending { it.at }
}
