@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package za.co.cttrains.app.ui.cards

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import za.co.cttrains.app.nfc.CardScanState
import za.co.cttrains.app.nfc.TransitCardScanner
import za.co.cttrains.core.CardGeneration
import za.co.cttrains.core.CardOperator
import za.co.cttrains.core.CardReadResult

/**
 * Bottom sheet: "hold your card against the back of the phone", then an animated card
 * showing the balance. Listens for cards only while the sheet is open.
 */
@Composable
fun CardTapSheet(onDismiss: () -> Unit, onSave: ((CardReadResult.Balance) -> Unit)? = null) {
    val context = LocalContext.current
    val scanner = remember { TransitCardScanner(context) }
    val activity = remember(context) { context.findActivity() }
    DisposableEffect(activity) {
        activity?.let(scanner::start)
        onDispose { scanner.stop() }
    }
    val state by scanner.state.collectAsState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        CardTapContent(
            state = state,
            onAgain = scanner::again,
            onOpenNfcSettings = { context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
            onClose = onDismiss,
            onSave = onSave,
        )
    }
}

/** The sheet's content without the sheet, so screens and previews can host it directly. */
@Composable
fun CardTapContent(state: CardScanState, onAgain: () -> Unit, onOpenNfcSettings: () -> Unit, onClose: () -> Unit, modifier: Modifier = Modifier,
                   onSave: ((CardReadResult.Balance) -> Unit)? = null) {
    val reduceMotion = rememberReduceMotion()
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp).navigationBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Check card balance", style = MaterialTheme.typography.titleLarge)
        AnimatedContent(
            targetState = state,
            contentKey = { it::class },
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
            label = "cardTapState",
        ) { s ->
            when (s) {
                CardScanState.Idle, CardScanState.Waiting -> TapPrompt(reading = false, reduceMotion = reduceMotion)
                CardScanState.Reading -> TapPrompt(reading = true, reduceMotion = reduceMotion)
                CardScanState.NfcOff -> Message("NFC is off", "Turn on NFC to check a card by holding it against the phone.")
                CardScanState.NoNfc -> Message("No NFC on this phone", "This phone can't read cards. Check your balance at a station card reader or kiosk.")
                is CardScanState.Done -> ResultCard(s.result, reduceMotion)
            }
        }
        when (state) {
            CardScanState.NfcOff -> Button(onClick = onOpenNfcSettings) { Text("Open NFC settings") }
            is CardScanState.Done -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val balance = state.result as? CardReadResult.Balance
                if (balance != null && onSave != null) Button(onClick = { onSave(balance); onClose() }) { Text("Save as my card balance") }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onClose) { Text("Done") }
                    OutlinedButton(onClick = onAgain) { Text("Check another card") }
                }
            }
            else -> OutlinedButton(onClick = onClose) { Text("Cancel") }
        }
        Text(
            "Read-only. CT Trains never writes to your card and doesn't keep card details.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Phone outline with a card gliding to its back and NFC rings pulsing out. */
@Composable
private fun TapPrompt(reading: Boolean, reduceMotion: Boolean) {
    val ringColor = MaterialTheme.colorScheme.primary
    val phoneColor = MaterialTheme.colorScheme.onSurface
    val cardBrush = cardBrush(CardOperator.MYCITI)
    val transition = rememberInfiniteTransition(label = "tapPrompt")
    val period = if (reading) 700 else 1_600
    val ring by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(period, easing = LinearEasing)), label = "ring")
    val glide by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(1_800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "glide")
    val ringPhase = if (reduceMotion) 0.35f else ring
    val glidePhase = if (reduceMotion || reading) 1f else glide
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Canvas(
            Modifier.size(200.dp).semantics { contentDescription = "Hold your card flat against the back of the phone" },
        ) {
            val phone = Size(size.width * 0.38f, size.height * 0.72f)
            val phoneTopLeft = Offset((size.width - phone.width) / 2f, (size.height - phone.height) / 2f)
            val nfcSpot = Offset(size.width / 2f, phoneTopLeft.y + phone.height * 0.32f)
            for (i in 0 until 3) {
                val p = (ringPhase + i / 3f) % 1f
                drawCircle(ringColor.copy(alpha = (1f - p) * 0.55f), radius = size.minDimension * (0.12f + 0.38f * p), center = nfcSpot, style = Stroke(width = 3.dp.toPx()))
            }
            val card = Size(size.width * 0.5f, size.width * 0.32f)
            val cardX = nfcSpot.x - card.width / 2f + (1f - glidePhase) * size.width * 0.32f
            val cardY = nfcSpot.y - card.height / 2f + (1f - glidePhase) * size.height * 0.18f
            drawRoundRect(cardBrush, Offset(cardX, cardY), card, CornerRadius(8.dp.toPx()), alpha = 0.9f)
            drawRoundRect(phoneColor, phoneTopLeft, phone, CornerRadius(18.dp.toPx()), style = Stroke(width = 3.dp.toPx()))
            drawCircle(phoneColor, radius = 3.dp.toPx(), center = Offset(size.width / 2f, phoneTopLeft.y + 12.dp.toPx()))
        }
        Text(
            if (reading) "Reading… keep the card still" else "Hold your card against the back of the phone",
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (reading) LinearProgressIndicator(Modifier.width(160.dp)) else Spacer(Modifier.height(4.dp))
    }
}

/** The card flips round to reveal the balance, which counts up; failures give a short shake. */
@Composable
private fun ResultCard(result: CardReadResult, reduceMotion: Boolean) {
    val haptics = LocalHapticFeedback.current
    val flip = remember(result) { Animatable(if (reduceMotion) 0f else 180f) }
    val shake = remember(result) { Animatable(0f) }
    val shown = remember(result) { Animatable(0f) }
    val cents = (result as? CardReadResult.Balance)?.cents ?: 0L
    LaunchedEffect(result) {
        when (result) {
            is CardReadResult.Balance -> haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            is CardReadResult.Failed -> haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            else -> Unit
        }
        if (reduceMotion) { shown.snapTo(cents.toFloat()); return@LaunchedEffect }
        flip.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 160f))
        if (result is CardReadResult.Failed) shake.animateTo(0f, keyframes { durationMillis = 420; 14f at 60; -12f at 140; 8f at 220; -4f at 300; 0f at 420 })
        if (cents > 0) shown.animateTo(cents.toFloat(), tween(900, easing = FastOutSlowInEasing))
    }
    val operator = when (result) {
        is CardReadResult.Balance -> result.operator
        is CardReadResult.Unsupported -> result.operator
        else -> CardOperator.UNKNOWN
    }
    val (title, headline, detail) = when (result) {
        is CardReadResult.Balance -> Triple(cardName(result.operator, result.generation), rands(shown.value.toLong()), "Mover balance read from the card just now")
        is CardReadResult.Unsupported -> Triple(cardName(result.operator, result.generation), "Can't show balance", result.reason)
        is CardReadResult.NotTransitCard -> Triple("Card not recognised", "Not a transit card", result.reason)
        is CardReadResult.Failed -> Triple("Try again", "Read interrupted", result.reason)
    }
    val spoken = if (result is CardReadResult.Balance) "${cardName(result.operator, result.generation)} balance ${result.rands}" else "$headline. $detail"
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier
                .fillMaxWidth(0.86f)
                .aspectRatio(1.586f)
                .graphicsLayer {
                    rotationY = flip.value
                    translationX = shake.value.dp.toPx()
                    cameraDistance = 14f * density
                    alpha = if (flip.value > 90f) 0.35f else 1f
                }
                .clip(RoundedCornerShape(18.dp))
                .background(cardBrush(operator))
                .padding(20.dp)
                .semantics(mergeDescendants = true) { contentDescription = spoken; liveRegion = LiveRegionMode.Polite },
        ) {
            if (flip.value <= 90f) {
                Text(title, color = Color.White.copy(alpha = 0.9f), style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.TopStart))
                Text(
                    headline,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = if (result is CardReadResult.Balance) 40.sp else 24.sp,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
                ChipMark(Modifier.align(Alignment.TopEnd))
            }
        }
        Text(detail, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChipMark(modifier: Modifier) {
    Canvas(modifier.size(width = 38.dp, height = 28.dp)) {
        drawRoundRect(Color(0xFFE8D28A), cornerRadius = CornerRadius(5.dp.toPx()))
        val line = Color(0xFFB59A45)
        drawLine(line, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 1.5.dp.toPx())
        drawLine(line, Offset(size.width / 2f, 0f), Offset(size.width / 2f, size.height), 1.5.dp.toPx())
    }
}

@Composable
private fun Message(title: String, body: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 24.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(body, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun cardName(operator: CardOperator, generation: CardGeneration) = when (operator) {
    CardOperator.MYCITI -> if (generation == CardGeneration.MYCONNECT_DESFIRE) "MyCiTi myconnect (new card)" else "MyCiTi myconnect"
    CardOperator.GOLDEN_ARROW -> "Golden Arrow Gold Card"
    CardOperator.UNKNOWN -> "Card"
}

private fun rands(cents: Long) = "R%d.%02d".format(cents / 100, cents % 100)

internal fun cardBrush(operator: CardOperator): Brush = when (operator) {
    CardOperator.MYCITI -> Brush.linearGradient(listOf(Color(0xFF0B4F6C), Color(0xFF138A8A), Color(0xFF2BB3A3)))
    CardOperator.GOLDEN_ARROW -> Brush.linearGradient(listOf(Color(0xFF8A5A00), Color(0xFFC99A2E), Color(0xFFF0C75E)))
    CardOperator.UNKNOWN -> Brush.linearGradient(listOf(Color(0xFF3A3F47), Color(0xFF5B626D)))
}

/** True when the phone's animation scale is off, so motion is replaced by still frames. */
@Composable
private fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) { runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
