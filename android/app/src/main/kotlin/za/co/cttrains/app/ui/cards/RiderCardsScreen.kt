package za.co.cttrains.app.ui.cards

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import za.co.cttrains.app.FeatureState
import za.co.cttrains.app.FeatureViewModel
import za.co.cttrains.core.BalanceSource
import za.co.cttrains.core.CapeTownZone
import za.co.cttrains.core.CardEstimate
import za.co.cttrains.core.CardOperator
import za.co.cttrains.core.RideRecord
import za.co.cttrains.core.RiderTools
import za.co.cttrains.core.TransportService

private val When = DateTimeFormatter.ofPattern("EEE d MMM · HH:mm", Locale.ENGLISH).withZone(CapeTownZone)
private fun rand(cents: Long) = "R%d.%02d".format(cents / 100, cents % 100)

/** Official pages for card services. CT Trains only links to them. */
private fun officialLinks(service: TransportService) = when (service) {
    TransportService.MYCITI -> listOf(
        "Top up myconnect online" to "https://www.myciti.org.za/en/myconnect-fares/top-up-your-myconnect-card/",
        "MyCiTi card services" to "https://www.myciti.org.za/en/contact/card-services/")
    TransportService.GOLDEN_ARROW -> listOf("Golden Arrow Gold Card" to "https://gabs.co.za/GoldCard.aspx")
    TransportService.PRASA -> emptyList()
}

private fun TransportService.operator() = when (this) {
    TransportService.MYCITI -> CardOperator.MYCITI
    TransportService.GOLDEN_ARROW -> CardOperator.GOLDEN_ARROW
    TransportService.PRASA -> CardOperator.UNKNOWN
}

/**
 * Cards & rides (beta): a personal balance estimate and ride log for each bus operator, opted into
 * separately. Everything is the rider's own record on this phone.
 */
@Composable
fun RiderCardsScreen(feature: FeatureState, features: FeatureViewModel) {
    val beta = feature.extras.beta
    val ledger = feature.extras.rider
    var tapFor by remember { mutableStateOf<TransportService?>(null) }
    var balanceFor by remember { mutableStateOf<TransportService?>(null) }
    var rideFor by remember { mutableStateOf<TransportService?>(null) }
    var clearFor by remember { mutableStateOf<TransportService?>(null) }
    val uri = LocalUriHandler.current
    LazyColumn(Modifier.fillMaxSize().testTag("rider-cards"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Cards & rides", style = MaterialTheme.typography.headlineSmall)
            Text("Your own record on this phone. It isn't your MyCiTi or Golden Arrow account, and rides you log aren't validated card transactions.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        listOf(TransportService.MYCITI, TransportService.GOLDEN_ARROW).forEach { service ->
            val on = beta.riderTools(service)
            item(key = "toggle-${service.name}") {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${service.title} card tools", style = MaterialTheme.typography.titleMedium)
                        Text(if (on) "On" else "Off · beta", style = MaterialTheme.typography.labelMedium)
                    }
                    Switch(on, { features.riderBeta(service, it) }, Modifier.testTag("rider-beta-${service.name}"))
                }
            }
            if (on) {
                val estimate = RiderTools.estimate(ledger, service)
                item(key = "card-${service.name}") { EstimateCard(service, estimate) }
                item(key = "actions-${service.name}") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (service == TransportService.MYCITI) Button({ tapFor = service }, Modifier.fillMaxWidth().testTag("rider-tap-${service.name}")) { Text("Check balance with my card") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton({ balanceFor = service }, Modifier.weight(1f)) { Text("Set balance") }
                            OutlinedButton({ rideFor = service }, Modifier.weight(1f).testTag("rider-log-${service.name}")) { Text("Log a ride") }
                        }
                        if (service == TransportService.GOLDEN_ARROW) Text("Reading Gold Cards by tapping is still being researched. Set the balance from your last receipt or sales point.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        officialLinks(service).forEach { (label, url) -> TextButton({ uri.openUri(url) }) { Text("$label ↗") } }
                    }
                }
                val history = RiderTools.history(ledger, service)
                if (history.isNotEmpty()) item(key = "h-${service.name}") { Text("Rides you logged", style = MaterialTheme.typography.titleSmall) }
                items(history.take(50), key = { "ride-${it.id}" }) { ride -> RideRow(ride) { features.deleteRide(ride.id) } }
                if (estimate != null || history.isNotEmpty()) item(key = "clear-${service.name}") {
                    TextButton({ clearFor = service }) { Text("Clear ${service.title} records") }
                }
            }
            item(key = "div-${service.name}") { HorizontalDivider() }
        }
    }
    tapFor?.let { service ->
        CardTapSheet(onDismiss = { tapFor = null }, onSave = { read -> features.setCardBalance(service, read.cents, BalanceSource.CARD_READ) })
    }
    balanceFor?.let { service -> AmountDialog("Set ${service.title} balance", "Balance in rand", onDismiss = { balanceFor = null }) { cents ->
        features.setCardBalance(service, cents, BalanceSource.MANUAL); balanceFor = null } }
    rideFor?.let { service -> RideDialog(service, onDismiss = { rideFor = null }) { from, to, fare ->
        features.recordRide(service, from, to, fare); rideFor = null } }
    clearFor?.let { service ->
        AlertDialog(onDismissRequest = { clearFor = null }, title = { Text("Clear ${service.title} records?") },
            text = { Text("Removes this phone's ${service.title} balances and logged rides. Your card and operator account aren't affected.") },
            confirmButton = { TextButton({ features.clearRider(service); clearFor = null }) { Text("Clear") } },
            dismissButton = { TextButton({ clearFor = null }) { Text("Keep") } })
    }
}

/** The estimate as a card face. The figure counts to its new value whenever it changes. */
@Composable
private fun EstimateCard(service: TransportService, estimate: CardEstimate?) {
    val shown = remember(service) { Animatable(estimate?.cents?.toFloat() ?: 0f) }
    LaunchedEffect(estimate?.cents) { estimate?.let { shown.animateTo(it.cents.toFloat(), tween(700, easing = FastOutSlowInEasing)) } }
    val label = when {
        estimate == null -> "No balance yet"
        else -> rand(shown.value.toLong())
    }
    val detail = when {
        estimate == null -> "Set a balance or check it with your card to start an estimate."
        else -> buildString {
            append(if (estimate.base.source == BalanceSource.CARD_READ) "Read from card " else "Set by you ")
            append(When.format(Instant.ofEpochMilli(estimate.base.setAt)))
            if (estimate.ridesSince > 0) append(" · minus ${estimate.ridesSince} logged ${if (estimate.ridesSince == 1) "ride" else "rides"}")
            if (estimate.unpricedSince > 0) append(" (${estimate.unpricedSince} without a fare, so it may be lower)")
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.9f).clip(RoundedCornerShape(18.dp)).background(cardBrush(service.operator())).padding(18.dp)
            .semantics(mergeDescendants = true) { contentDescription = "${service.title} estimated balance $label" }
            .testTag("rider-estimate-${service.name}")) {
            Text(if (service == TransportService.MYCITI) "MyCiTi myconnect · estimate" else "Golden Arrow Gold Card · estimate",
                color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.TopStart))
            Text(label, color = Color.White, fontWeight = FontWeight.Bold, fontSize = if (estimate == null) 22.sp else 36.sp, modifier = Modifier.align(Alignment.CenterStart))
        }
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RideRow(ride: RideRecord, onDelete: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(listOf(ride.from, ride.to).filter { it.isNotBlank() }.joinToString(" → ").ifBlank { "Ride" }, style = MaterialTheme.typography.bodyLarge)
                Text(When.format(Instant.ofEpochMilli(ride.at)) + (ride.fareCents?.let { " · ${rand(it)}" } ?: " · no fare"),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onDelete) { Text("Delete") }
        }
    }
}

private fun parseRand(text: String): Long? {
    val clean = text.trim().removePrefix("R").removePrefix("r").replace(",", ".").replace(" ", "")
    if (clean.isEmpty()) return null
    val value = clean.toBigDecimalOrNull() ?: return null
    if (value.signum() < 0 || value.scale() > 2) return null
    return value.movePointRight(2).toLong()
}

@Composable
private fun AmountDialog(title: String, label: String, onDismiss: () -> Unit, onSave: (Long) -> Unit) {
    var text by remember { mutableStateOf("") }
    val cents = parseRand(text)
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = { OutlinedTextField(text, { text = it.take(10) }, label = { Text(label) }, singleLine = true, prefix = { Text("R") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = text.isNotBlank() && cents == null) },
        confirmButton = { TextButton({ cents?.let(onSave) }, enabled = cents != null) { Text("Save") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
private fun RideDialog(service: TransportService, onDismiss: () -> Unit, onSave: (String, String, Long?) -> Unit) {
    var from by remember { mutableStateOf("") }
    var to by remember { mutableStateOf("") }
    var fare by remember { mutableStateOf("") }
    val cents = parseRand(fare)
    val fareOk = fare.isBlank() || cents != null
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Log a ${service.title} ride") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(from, { from = it.take(80) }, label = { Text("From (optional)") }, singleLine = true)
                OutlinedTextField(to, { to = it.take(80) }, label = { Text("To (optional)") }, singleLine = true)
                OutlinedTextField(fare, { fare = it.take(10) }, label = { Text("Fare you paid (optional)") }, singleLine = true, prefix = { Text("R") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), isError = !fareOk)
                AnimatedVisibility(fare.isBlank()) {
                    Text("Without a fare the ride is listed but doesn't lower the estimate.", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton({ onSave(from, to, cents) }, enabled = fareOk) { Text("Log ride") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
