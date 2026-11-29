package za.co.cttrains.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlinx.serialization.Serializable

@Serializable
data class TicketReminder(
    val type: String,
    val from: String,
    val to: String,
    val purchasedOn: String,
    val validFrom: Long,
    val expiresAt: Long,
) {
    fun status(now: Long): TicketStatus {
        if (now >= expiresAt) return TicketStatus("Expired")
        if (now < validFrom) return TicketStatus("Valid from ${local(validFrom)}")
        val remaining = Duration.ofMillis(expiresAt - now)
        if (expiresAt - validFrom <= Duration.ofHours(24).toMillis()) {
            val minutes = remaining.toMinutes()
            val duration = when {
                minutes < 1 -> "under 1 minute"
                minutes < 60 -> "$minutes min"
                minutes % 60 == 0L -> "${minutes / 60} h"
                else -> "${minutes / 60} h ${minutes % 60} min"
            }
            return TicketStatus("Expires in $duration", when {
                minutes < 60 -> TicketAttention.URGENT
                minutes < 180 -> TicketAttention.SOON
                else -> TicketAttention.NONE
            })
        }
        val today = Instant.ofEpochMilli(now).atZone(CapeTownZone).toLocalDate()
        val expiry = Instant.ofEpochMilli(expiresAt).atZone(CapeTownZone).toLocalDate()
        return when (ChronoUnit.DAYS.between(today, expiry)) {
            0L -> TicketStatus("Expires today at ${local(expiresAt).toLocalTime()}", TicketAttention.URGENT)
            1L -> TicketStatus("Expires tomorrow", TicketAttention.URGENT)
            2L -> TicketStatus("Expires in 2 days", TicketAttention.SOON)
            3L -> TicketStatus("Expires in 3 days", TicketAttention.UPCOMING)
            else -> TicketStatus("Expires on $expiry")
        }
    }

    companion object {
        fun local(at: Long): LocalDateTime = Instant.ofEpochMilli(at).atZone(CapeTownZone).toLocalDateTime()

        fun create(type: String, from: String, to: String, purchasedOn: LocalDate,
                   validFrom: LocalDateTime, expiresAt: LocalDateTime): TicketReminder {
            require(type.isNotBlank() && from.isNotBlank() && to.isNotBlank()) { "Enter the ticket type and both stations." }
            require(expiresAt.isAfter(validFrom)) { "Expiry must come after the start of validity." }
            return TicketReminder(type.trim(), from.trim(), to.trim(), purchasedOn.toString(),
                validFrom.atZone(CapeTownZone).toInstant().toEpochMilli(), expiresAt.atZone(CapeTownZone).toInstant().toEpochMilli())
        }
    }
}

enum class TicketAttention { NONE, UPCOMING, SOON, URGENT }
data class TicketStatus(val label: String, val attention: TicketAttention = TicketAttention.NONE)
