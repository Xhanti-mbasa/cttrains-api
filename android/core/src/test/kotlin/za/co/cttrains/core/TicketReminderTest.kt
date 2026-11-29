package za.co.cttrains.core

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class TicketReminderTest {
    private fun ticket(start: String, end: String) = TicketReminder.create("Day return", "Unibell", "Cape Town",
        LocalDate.parse("2026-11-28"), LocalDateTime.parse(start), LocalDateTime.parse(end))

    private fun at(time: String) = LocalDateTime.parse(time).atZone(CapeTownZone).toInstant().toEpochMilli()

    @Test fun shortTicketUsesThePrintedOvernightCutoff() {
        val ticket = ticket("2026-11-28T20:00", "2026-11-29T08:00")
        assertEquals("Valid from 2026-11-28T20:00", ticket.status(at("2026-11-28T19:59")).label)
        assertEquals("Expires in 12 h", ticket.status(at("2026-11-28T20:00")).label)
        assertEquals(TicketStatus("Expires in 30 min", TicketAttention.URGENT), ticket.status(at("2026-11-29T07:30")))
        assertEquals("Expired", ticket.status(at("2026-11-29T08:00")).label)
    }

    @Test fun multiDayWarningsUseCapeTownCalendarDays() {
        val ticket = ticket("2026-11-26T06:00", "2026-12-01T09:15")
        assertEquals("Expires in 3 days", ticket.status(at("2026-11-28T23:59")).label)
        assertEquals("Expires in 2 days", ticket.status(at("2026-11-29T00:00")).label)
        assertEquals("Expires tomorrow", ticket.status(at("2026-11-30T21:00")).label)
        assertEquals("Expires today at 09:15", ticket.status(at("2026-12-01T08:00")).label)
        assertEquals("Expired", ticket.status(at("2026-12-01T09:15")).label)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAZeroLengthTicket() {
        ticket("2026-11-29T08:00", "2026-11-29T08:00")
    }
}
