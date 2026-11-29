package za.co.cttrains.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.serialization.encodeToString
import za.co.cttrains.app.FeatureViewModel
import za.co.cttrains.core.LabTiming
import za.co.cttrains.core.SafetyTrip
import za.co.cttrains.core.TripFiles

@Composable internal fun ShareJourneyButton(m: FeatureViewModel, make: () -> SafetyTrip) {
    val context = LocalContext.current
    var review by remember { mutableStateOf<SafetyTrip?>(null) }
    TextButton(onClick = {
        runCatching(make).onSuccess { review = it }.onFailure { m.message("Choose a timed journey before sharing.") }
    }) { Text("Share journey") }
    val trip = review ?: return
    val board = trip.steps.firstOrNull { it.kind == "board" } ?: trip.steps.first()
    val end = trip.steps.last()
    AlertDialog(
        onDismissRequest = { review = null },
        title = { Text("Share this journey?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${LabTiming.clock(board.at)} · ${board.label}", style = MaterialTheme.typography.titleSmall)
                Text("${LabTiming.clock(end.at)} · ${end.label}", style = MaterialTheme.typography.titleSmall)
                Text("Shares your planned itinerary.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    m.share(TripFiles.json.encodeToString(trip), "cttrip", "Share journey")
                    review = null
                }) { Text("Share trip file") }
            }
        },
        confirmButton = { TextButton(onClick = { shareText(context, TripFiles.text(trip)); review = null }) { Text("Share text") } },
        dismissButton = { TextButton(onClick = { review = null }) { Text("Cancel") } },
    )
}
