package za.co.cttrains.app.ui.lab

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import za.co.cttrains.app.data.LocalTransitStore
import za.co.cttrains.core.CapeTownZone
import za.co.cttrains.core.TicketAttention
import za.co.cttrains.core.TicketReminder
import za.co.cttrains.core.TripFiles

internal const val TICKET_KEY = "lab-ticket-reminder"

@Composable
internal fun LabTicketIndicator(ticket: TicketReminder, now: Long, onOpen: () -> Unit) {
    val status = ticket.status(now)
    val c = LocalLab.current
    val warning = when (status.attention) {
        TicketAttention.NONE -> c.chip to c.ink
        TicketAttention.UPCOMING -> Color(0xFFFEF3C7) to Color(0xFF713F12)
        TicketAttention.SOON -> Color(0xFFFFEDD5) to Color(0xFF7C2D12)
        TicketAttention.URGENT -> Color(0xFFFEE2E2) to Color(0xFF7F1D1D)
    }
    TextButton(onClick = onOpen, modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = LabTouch),
        colors = ButtonDefaults.textButtonColors(containerColor = warning.first, contentColor = warning.second)) {
        Text("My ticket · ${status.label}")
    }
}

@Composable
internal fun LabTicketScreen(ticket: TicketReminder?, now: Long, store: LocalTransitStore) {
    val scope = rememberCoroutineScope()
    var editing by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    fun change(record: TicketReminder?) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                if (record == null) store.deleteLocal(TICKET_KEY)
                else store.writeLocal(TICKET_KEY, TripFiles.json.encodeToString(record))
                editing = false
                confirmRemove = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = "Couldn’t update the ticket. Try again."
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("My ticket", style = LabType.title, modifier = Modifier.semantics { heading() })
        Text("A private reminder based on the details you enter. Use your issued ticket when travelling.")
        if (editing) {
            TicketForm(ticket, busy, onSave = ::change, onCancel = { editing = false })
        } else if (ticket == null) {
            LabPrimaryButton("Add ticket", { editing = true })
        } else {
            LabCard {
                Text(ticket.status(now).label, style = LabType.bodyStrong)
                Text("${ticket.from} → ${ticket.to}")
                Text(ticket.type)
                Text("Purchased ${ticket.purchasedOn}")
                Text("Valid from ${ticketDateTime(ticket.validFrom)}")
                Text("Expires ${ticketDateTime(ticket.expiresAt)} (Cape Town time)")
            }
            LabSecondaryButton("Edit or renew ticket", { editing = true })
            TextButton(onClick = { confirmRemove = true }) { Text("Remove ticket") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    if (confirmRemove) AlertDialog(onDismissRequest = { if (!busy) confirmRemove = false },
        title = { Text("Remove this ticket reminder?") },
        confirmButton = { TextButton(enabled = !busy, onClick = { change(null) }) { Text("Remove") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { confirmRemove = false }) { Text("Cancel") } })
}

@Composable
private fun TicketForm(ticket: TicketReminder?, busy: Boolean, onSave: (TicketReminder) -> Unit, onCancel: () -> Unit) {
    val today = LocalDate.now(CapeTownZone)
    var type by rememberSaveable { mutableStateOf(ticket?.type.orEmpty()) }
    var from by rememberSaveable { mutableStateOf(ticket?.from.orEmpty()) }
    var to by rememberSaveable { mutableStateOf(ticket?.to.orEmpty()) }
    var purchased by rememberSaveable { mutableStateOf(ticket?.purchasedOn ?: today.toString()) }
    var validFrom by rememberSaveable { mutableStateOf(ticket?.let { ticketDateTime(it.validFrom) }.orEmpty()) }
    var validUntil by rememberSaveable { mutableStateOf(ticket?.let { ticketDateTime(it.expiresAt) }.orEmpty()) }
    var validation by rememberSaveable { mutableStateOf<String?>(null) }
    TicketInput("Printed ticket type", type, { type = it }, 80)
    TicketInput("From station", from, { from = it }, 100)
    TicketInput("To station", to, { to = it }, 100)
    TicketInput("Purchase date (YYYY-MM-DD)", purchased, { purchased = it }, 10)
    Text("Enter printed validity in Cape Town time. Format YYYY-MM-DD HH:mm, for example $today 06:30.")
    TicketInput("Valid from", validFrom, { validFrom = it }, 16)
    TicketInput("Exact expiry", validUntil, { validUntil = it }, 16)
    validation?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    LabPrimaryButton("Save ticket", {
        try {
            onSave(TicketReminder.create(type, from, to, LocalDate.parse(purchased.trim()),
                LocalDateTime.parse(validFrom.trim().replace(' ', 'T')), LocalDateTime.parse(validUntil.trim().replace(' ', 'T'))))
            validation = null
        } catch (_: DateTimeParseException) {
            validation = "Check the purchase date and both validity dates and times."
        } catch (e: IllegalArgumentException) {
            validation = e.message
        }
    }, enabled = !busy)
    LabSecondaryButton("Cancel", onCancel, enabled = !busy)
}

@Composable
private fun TicketInput(label: String, value: String, onValue: (String) -> Unit, limit: Int) {
    OutlinedTextField(value, { onValue(it.take(limit)) }, label = { Text(label) },
        modifier = Modifier.fillMaxWidth(), singleLine = true)
}

private fun ticketDateTime(at: Long) = TicketReminder.local(at).toString().replace('T', ' ')
