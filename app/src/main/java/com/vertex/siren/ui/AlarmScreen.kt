package com.vertex.siren.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vertex.siren.R
import com.vertex.siren.alarm.AlarmController
import com.vertex.siren.model.Format
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val CriticalBg = Color(0xFFB91C1C)
private val AckBg = Color(0xFF3F1212)
private val Secondary = Color(0xFFFECACA)
private val DarkRed = Color(0xFF7F1D1D)

/** Sue's v1 CRITICAL full-screen alarm (Siren/Docs/design/screens-v1/Main). Fonts: system for now. */
@Composable
fun AlarmScreen(
    ringing: AlarmController.Ringing,
    waiting: List<com.vertex.siren.model.Alert> = emptyList(), // ring next
    onAcknowledge: () -> Unit,
    onSilence: () -> Unit,
    onUnlock: () -> Unit,
    onClose: () -> Unit,
    onButtonDetails: (() -> Unit)? = null, // a freezer button alarm: its view-only card
) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }

    val a = ringing.alert
    val acked = ringing.isAcknowledged
    val silenced = ringing.isSilenced(now)
    val (bigLine, underLine) = Format.headline(a)
    val buttonAlarm = Format.isButtonAlarm(a)

    Column(
        Modifier
            .fillMaxSize()
            .background(if (acked) AckBg else CriticalBg)
            .systemBarsPadding()
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("SIREN", color = Color.White, fontSize = 13.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
                Text("from ${a.source}", color = Secondary, fontSize = 13.sp)
            }
            // TalkBack reads level, place, value first.
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = "Critical alert. $bigLine. $underLine." + (Format.readingAndLimit(a)?.let { " $it." } ?: "")
                },
            ) {
                Icon(painterResource(R.drawable.ic_octagon), contentDescription = null, tint = Color.White, modifier = Modifier.size(40.dp))
                Spacer(Modifier.width(12.dp))
                Text("CRITICAL", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            }
            Column {
                Text(bigLine, color = Color.White, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(6.dp))
                if (buttonAlarm) Text(underLine, color = Color.White, fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
                else Text(underLine, color = Secondary, fontSize = 15.sp)
                if (buttonAlarm && a.message.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(a.message, color = Color.White, fontSize = 16.sp, lineHeight = 22.sp)
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0f, 0f, 0f, 0.28f))
                    .padding(20.dp),
            ) {
                if (!a.value.isNaN()) Row(verticalAlignment = Alignment.Bottom) {
                    Text(Format.reading(a.value, a.unit), color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(12.dp))
                    if (a.trend != com.vertex.siren.model.Trend.UNKNOWN) Text(Format.trendWords(a.trend), color = Secondary, fontSize = 16.sp, modifier = Modifier.padding(bottom = 12.dp))
                }
                Text(
                    (if (a.limit.isNaN()) "Since" else "Limit ${Format.reading(a.limit, a.unit)} · since") +
                        " ${Format.clock(a.startedAt)} · ${Format.ago(a.startedAt, now)}",
                    color = Secondary, fontSize = 15.sp,
                )
            }
            if (acked) {
                val at = Format.clock(ringing.acknowledgedAt!!)
                val stays = Format.afterAck(a)
                val (head, body) = when (ringing.end) {
                    AlarmController.End.CLEARED -> Format.ended(a, at)
                    AlarmController.End.ACK_ELSEWHERE -> "Acknowledged by someone else · $at" to stays
                    else -> "Acknowledged by you · $at" to stays
                }
                Text(head, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(body, color = Secondary, fontSize = 15.sp)
            } else {
                ringing.previous?.let { p ->
                    Text(
                        Format.previousEnded(p.alert, Format.clock(p.acknowledgedAt ?: now),
                            elsewhere = p.end == AlarmController.End.ACK_ELSEWHERE, cleared = p.end == AlarmController.End.CLEARED),
                        color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                    )
                }
                Format.alsoRinging(waiting, a)?.let { Text(it, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                Format.escalation(a, now)?.let { Text(it, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
                Format.alsoAlerted(a)?.let { Text(it, color = Secondary, fontSize = 15.sp) }
                if (silenced) {
                    Text("Silenced for ${Format.countdown(ringing.silencedUntil!! - now)}. Escalation keeps running.", color = Secondary, fontSize = 15.sp)
                }
            }
        }

        if (!acked) {
            // A new hold per alarm: holding for one room can't run on into the next room's alarm.
            key(a.id) { HoldToAcknowledge(onAcknowledge) }
            OutlinedButton(
                onClick = onSilence,
                enabled = !silenced,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                border = BorderStroke(1.5.dp, Color.White.copy(alpha = if (silenced) 0.4f else 1f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.5f)),
            ) { Text("Silence 2 min", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        } else {
            OutlinedButton(
                onClick = onClose,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(26.dp),
                border = BorderStroke(1.5.dp, Color.White),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
            ) { Text("Close", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        }
        if (onButtonDetails != null) {
            TextButton(onClick = onButtonDetails, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text("See the freezer button", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
        TextButton(onClick = onUnlock, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            Text("Unlock for details and notes", color = Secondary, fontSize = 14.sp, textAlign = TextAlign.Center)
        }
    }
}

/** Press and hold about 1 s; the pill fills as you hold. TalkBack gets a plain "Acknowledge" action. */
@Composable
private fun HoldToAcknowledge(onDone: () -> Unit) {
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(
        Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clip(RoundedCornerShape(36.dp))
            .background(Color.White)
            .semantics {
                role = Role.Button
                contentDescription = "Hold to acknowledge"
                onClick(label = "Acknowledge") { onDone(); true }
            }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    val fill = scope.launch {
                        progress.animateTo(1f, tween(durationMillis = 1000, easing = LinearEasing))
                        onDone()
                    }
                    tryAwaitRelease()
                    if (progress.value < 1f) {
                        fill.cancel()
                        scope.launch { progress.animateTo(0f, tween(200)) }
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().fillMaxWidth(progress.value).background(Secondary))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = DarkRed)
            Spacer(Modifier.width(8.dp))
            Text("Hold to acknowledge", color = DarkRed, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        }
    }
}
