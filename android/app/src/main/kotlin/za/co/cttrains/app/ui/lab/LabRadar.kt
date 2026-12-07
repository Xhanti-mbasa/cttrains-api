package za.co.cttrains.app.ui.lab

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import za.co.cttrains.app.FeatureState
import za.co.cttrains.app.TrainState
import za.co.cttrains.core.DelayLevel
import za.co.cttrains.core.DelayRadar
import za.co.cttrains.core.DelaySignal
import za.co.cttrains.core.LabTiming

internal fun radarSignals(state: TrainState, feature: FeatureState, now: Long): List<DelaySignal> =
    DelayRadar.signals(state.alerts, feature.extras.reports, now)

private fun levelColor(level: DelayLevel, c: LabColors): Color = when (level) {
    DelayLevel.NORMAL -> c.muted
    DelayLevel.POSSIBLE -> Color(0xFFD69E2E)
    DelayLevel.LIKELY -> Color(0xFFDD6B20)
    DelayLevel.OFFICIAL -> Color(0xFFC53030)
}

/** A pulsing dot: still when nothing is wrong, beating when a line has problems. */
@Composable
private fun PulseDot(color: Color, active: Boolean) {
    val pulse = rememberInfiniteTransition(label = "radarPulse")
    val a by pulse.animateFloat(1f, 0.35f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "radarPulseAlpha")
    Box(Modifier.size(12.dp).alpha(if (active) a else 1f).background(color, CircleShape))
}

/** The Now screen entry: one line summarising every operator. */
@Composable
internal fun RadarStrip(signals: List<DelaySignal>, onOpen: () -> Unit) {
    val c = LocalLab.current
    val worst = signals.firstOrNull()?.level ?: DelayLevel.NORMAL
    Surface(onClick = onOpen, modifier = Modifier.fillMaxWidth().heightIn(min = LabTouch).testTag("lab-radar"), shape = LabControlShape, color = c.surface) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Outlined.Radar, null, tint = c.ink)
            Column(Modifier.weight(1f)) {
                Text("Delay radar", style = LabType.bodyStrong, color = c.ink)
                Text(DelayRadar.headline(signals), style = LabType.small, color = c.muted)
            }
            PulseDot(levelColor(worst, c), worst != DelayLevel.NORMAL)
        }
    }
}

/** Every line with official notices or recent rider reports, worst first, with a two-hour chart each. */
@Composable
fun LabRadarScreen(state: TrainState, feature: FeatureState, now: Long, onReport: () -> Unit, onNotices: () -> Unit) {
    val c = LocalLab.current
    val signals = radarSignals(state, feature, now)
    val sharing = feature.extras.beta.hostedSharing
    LazyColumn(Modifier.fillMaxSize().background(c.ground).testTag("lab-radar-screen"), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Text("Delay radar", style = LabType.title, color = c.ink)
            Text(DelayRadar.headline(signals), style = LabType.body, color = c.muted)
        }
        if (signals.isEmpty()) item {
            LabStateCard("All quiet", "No delays reported", "No published notices and no rider reports in the last two hours.",
                "Report a delay" to onReport, "Published notices" to onNotices)
        }
        items(signals, key = { "${it.service.name}:${it.line}" }) { signal -> SignalCard(signal, now) }
        item {
            LabCard {
                LabSectionTitle("How this works")
                Text("Published notices come from the train status page. Rider reports come from people who share through Community; " +
                    "each rider counts once, and ${DelayRadar.LIKELY_REPORTERS} or more riders in half an hour mark a line as likely delayed. " +
                    "Rider reports are observations, not official confirmation.", style = LabType.small, color = c.muted)
                if (!sharing) Text("Turn on Community to see other riders' reports and send your own.", style = LabType.small, color = c.ink)
                LabPrimaryButton(if (sharing) "Report a delay" else "Set up Community", onReport, Modifier.fillMaxWidth().testTag("lab-radar-report"))
            }
        }
    }
}

@Composable
private fun SignalCard(signal: DelaySignal, now: Long) {
    val c = LocalLab.current
    val color = levelColor(signal.level, c)
    val facts = buildList {
        if (signal.officialNotices > 0) add("${signal.officialNotices} published ${if (signal.officialNotices == 1) "notice" else "notices"}")
        if (signal.reporters > 0) add("${signal.reporters} ${if (signal.reporters == 1) "rider" else "riders"} in 30 min")
        if (signal.rising) add("rising")
        if (signal.latestAt > 0) add("latest ${LabTiming.age(signal.latestAt, now)}")
    }
    LabCard(Modifier.testTag("lab-radar-${signal.service.name}")
        .semantics(mergeDescendants = true) { contentDescription = "${signal.service.title} ${signal.line}: ${signal.level.title}. ${facts.joinToString(", ")}" }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ModeBadge(signal.service.labMode())
            Text(signal.line, style = LabType.route, color = c.ink, modifier = Modifier.weight(1f))
            PulseDot(color, signal.level != DelayLevel.NORMAL)
        }
        Text(signal.level.title, style = LabType.bodyStrong, color = color)
        Text(facts.joinToString(" · "), style = LabType.small, color = c.muted)
        signal.latestNotice?.let { Text("“$it”", style = LabType.small, color = c.ink) }
        if (signal.categories.isNotEmpty()) Text(signal.categories.entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key.title} ${it.value}" },
            style = LabType.small, color = c.muted)
        ReportChart(signal.chart, color)
    }
}

/** Reports per 15 minutes over two hours, like an outage chart. */
@Composable
private fun ReportChart(chart: List<Int>, color: Color) {
    val c = LocalLab.current
    val top = (chart.maxOrNull() ?: 0).coerceAtLeast(3)
    Column {
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            val gap = 4.dp.toPx()
            val w = (size.width - gap * (chart.size - 1)) / chart.size
            chart.forEachIndexed { i, n ->
                val h = if (n == 0) 2.dp.toPx() else size.height * n / top
                drawRoundRect(if (n == 0) c.line else color, Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(3.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            Text("2 h ago", style = LabType.small, color = c.muted, modifier = Modifier.weight(1f))
            Text("now", style = LabType.small, color = c.muted)
        }
    }
}
