package com.vertex.siren.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vertex.siren.model.Format
import com.vertex.siren.rooms.ButtonInfo
import com.vertex.siren.rooms.CardRow
import com.vertex.siren.rooms.Cell
import com.vertex.siren.rooms.Hall
import com.vertex.siren.rooms.Room
import com.vertex.siren.rooms.RoomText
import com.vertex.siren.rooms.RoomsState
import com.vertex.siren.rooms.RowIcon
import com.vertex.siren.rooms.Tone

private val Ink = Color(0xFF1C1917)
private val Muted = Color(0xFF57534E)
private val Faint = Color(0xFF78716C)
private val Border = Color(0xFFE7E5E4)
private val Line = Color(0xFFF5F5F4)
private val Wall = Color(0xFFA8A29E)
private val Green = Color(0xFF15803D)
private val Red = Color(0xFFB91C1C)
private val RedDark = Color(0xFF7F1D1D)
private val RedSub = Color(0xFFFECACA)
private val Amber = Color(0xFFB45309)
private val AmberBg = Color(0xFFFEF3C7)
private val AmberInk = Color(0xFF78350F)

private fun toneColor(t: Tone) = when (t) {
    Tone.GREEN -> Green; Tone.RED -> Red; Tone.AMBER -> Amber; Tone.MUTED -> Faint; Tone.NORMAL -> Ink
}

/** "Live · 14:06:12" or "Not live · last update …" (data older than 60 s is never shown as live). */
@Composable
private fun LiveLine(state: RoomsState?, problem: String?, now: Long) {
    val live = state != null && now - state.fetchedAt <= 60_000
    val text = when {
        live -> "Live · ${clockSec(state!!.fetchedAt)}"
        state != null -> "Not live · last update ${clockSec(state.fetchedAt)}"
        else -> problem ?: "Connecting…"
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).background(if (live) Green else Faint, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, color = Muted, fontSize = 13.sp)
    }
}

private fun clockSec(t: Long) = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(t))

/**
 * Sue's board 9: small floor plan, then one row per room. Read only. Until the server answers, the
 * company's own [plan] shows which rooms there are.
 */
@Composable
fun RoomsScreen(state: RoomsState?, plan: RoomsState?, problem: String?, now: Long, onRoom: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("SIREN", color = Red, fontSize = 13.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
            LiveLine(state, problem, now)
        }
        Text(state?.title ?: plan?.title ?: "Rooms", color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
        // No early return out of the Column: with this Compose version that crashes the screen.
        if (state != null) {
            LiveRooms(state, now, onRoom)
        } else {
            // The line at the top already says what is wrong.
            val text = if (problem != null && plan != null) "Showing the plan saved in this app. It may be out of date." else problem ?: "Loading rooms…"
            Text(text, color = Muted, fontSize = 15.sp)
            if (plan != null) {
                FloorPlan(plan)
                RoomList(plan, onRoom = null)
            }
        }
    }
}

@Composable
private fun LiveRooms(state: RoomsState, now: Long, onRoom: (String) -> Unit) {
    val stale = now - state.fetchedAt > 60_000
    if (stale) {
        Notice("Not live: no fresh data since ${clockSec(state.fetchedAt)}. Alarms still ring on this phone.")
    }
    Column(Modifier.alpha(if (stale) 0.5f else 1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        state.rooms.filter { it.button?.state == "alarm" || it.button?.state == "acked" }.forEach { r ->
            AlarmBanner(r, now)
        }
        if (state.cells.isEmpty()) {
            Text("No rooms are set up yet.", color = Muted, fontSize = 15.sp)
        } else {
            FloorPlan(state)
            RoomList(state, onRoom)
        }
    }
    Text("Tap a room for details. Respond to alarms from the alarm screen.", color = Muted, fontSize = 13.sp)
}

/** One row per room. [onRoom] null: nothing to open yet. */
@Composable
private fun RoomList(state: RoomsState, onRoom: ((String) -> Unit)?) {
    Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(16.dp)).border(1.dp, Border, RoundedCornerShape(16.dp))) {
        state.rooms.forEachIndexed { i, r ->
            if (i > 0) Divider(color = Line)
            RoomRow(r, onRoom?.let { open -> { open(r.id) } })
        }
    }
}

@Composable
private fun BackArrow(onBack: () -> Unit) {
    androidx.compose.material3.IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
        Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = "Back to Cold rooms", tint = Ink, modifier = Modifier.size(28.dp))
    }
}

@Composable
private fun Notice(text: String) {
    Text(text, color = Color.White, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().background(Color(0xFF44403C), RoundedCornerShape(12.dp)).padding(12.dp))
}

@Composable
private fun AlarmBadge(pulse: Boolean) {
    val a = if (pulse) {
        val t = rememberInfiniteTransition(label = "pulse")
        val v by t.animateFloat(1f, 0.45f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "alpha")
        v
    } else 1f
    Row(
        Modifier.alpha(a).background(Color.White, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(androidx.compose.ui.res.painterResource(com.vertex.siren.R.drawable.ic_octagon), contentDescription = null, tint = RedDark, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(6.dp))
        Text("ALARM", color = RedDark, fontSize = 12.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun AlarmBanner(r: Room, now: Long) {
    val b = r.button!!
    val acked = b.state == "acked"
    Row(
        Modifier.fillMaxWidth().background(if (acked) RedDark else Red, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlarmBadge(pulse = !acked)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (acked) "${r.id} · ${b.ackedBy ?: "Someone"} is going" else "${r.id} · Emergency button pressed", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                if (acked) "Reset the button once everyone is safe"
                else "Someone may be trapped" + (b.pressedAt?.let { " · ${Format.minutesSince(it, now)} min" } ?: ""),
                color = RedSub, fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun FloorPlan(state: RoomsState) {
    val names = state.cells.joinToString(", ") {
        if (it is Room) listOf(it.id, RoomText.short(it).lowercase(java.util.Locale.ROOT)).filter(String::isNotBlank).joinToString(" ") else "hallway"
    }
    Box(Modifier.fillMaxWidth().height(150.dp).semantics { contentDescription = "Floor plan: $names" }) {
        Row(Modifier.fillMaxSize()) {
            state.cells.forEach { c ->
                if (c is Room) PlanRoom(c, Modifier.weight(1f).fillMaxHeight())
                else Canvas(Modifier.width(HALL_WIDTH).fillMaxHeight()) { drawStripes() }
            }
        }
        // Walls, outlines and doors go over every cell, so no room covers its neighbour's door.
        Canvas(Modifier.fillMaxSize()) { drawPlanLines(state.cells) }
    }
}

private val HALL_WIDTH = 34.dp
private val WALL = 2.dp

@Composable
private fun PlanRoom(room: Room, modifier: Modifier) {
    val b = room.button
    val tone = RoomText.tone(room)
    val red = b?.state == "alarm" || b?.state == "acked"
    val bg = when { b?.state == "alarm" -> Red; red -> RedDark; tone == Tone.AMBER -> AmberBg; else -> Color.Transparent }
    val fg = if (red) Color.White else Ink
    Column(modifier.background(bg).padding(horizontal = 8.dp, vertical = 10.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text(room.id, color = fg, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (room.temp != null) Text(RoomText.temperature(room.temp).replace(" °C", "°"), color = fg, fontSize = 22.sp, fontWeight = FontWeight.Light)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tone == Tone.AMBER && !RoomText.notSetUp(room)) {
                Icon(androidx.compose.ui.res.painterResource(com.vertex.siren.R.drawable.ic_triangle), contentDescription = null, tint = AmberInk, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(3.dp))
            }
            Text(
                RoomText.short(room), color = when { red -> Color.White; tone == Tone.AMBER -> AmberInk; else -> toneColor(tone) },
                fontSize = 11.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
            )
        }
    }
}

/** Dashes for "not set up": the same yellow as a warning, but never the same outline (Sue). */
private fun DrawScope.dashes() = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))

private fun DrawScope.drawStripes() = clipRect {
    drawRect(Border)
    val step = 12.dp.toPx()
    var x = -size.height
    while (x < size.width) {
        drawLine(Color(0xFFFAFAF9), Offset(x, size.height), Offset(x + size.height, 0f), strokeWidth = step / 2 * 0.7071f)
        x += step
    }
}

private fun DrawScope.drawPlanLines(cells: List<Cell>) {
    val wall = WALL.toPx()
    val hall = HALL_WIDTH.toPx()
    val roomWidth = (size.width - hall * cells.count { it is Hall }) / cells.count { it is Room }.coerceAtLeast(1)
    val widths = cells.map { if (it is Hall) hall else roomWidth }
    val lefts = widths.runningFold(0f) { x, w -> x + w }

    for (i in 1 until cells.size) drawRect(Wall, Offset(lefts[i], 0f), Size(wall, size.height))
    drawRect(Wall, Offset(wall / 2, wall / 2), Size(size.width - wall, size.height - wall), style = Stroke(wall))

    cells.forEachIndexed { i, c ->
        if (c !is Room || RoomText.tone(c) != Tone.AMBER) return@forEachIndexed
        val line = 2.dp.toPx()
        val right = lefts[i + 1] - if (i == cells.lastIndex) wall else 0f
        val topLeft = Offset(lefts[i] + wall + line / 2, wall + line / 2)
        drawRect(
            Amber, topLeft, Size(right - line / 2 - topLeft.x, size.height - wall - line / 2 - topLeft.y),
            style = Stroke(line, pathEffect = if (RoomText.notSetUp(c)) dashes() else null),
        )
    }

    fun door(center: Offset, w: Float, h: Float) {
        val tl = Offset(center.x - w / 2, center.y - h / 2)
        drawRoundRect(Color(0xFFFAFAF9), tl, Size(w, h), CornerRadius(2f))
        drawRoundRect(Faint, tl, Size(w, h), CornerRadius(2f), style = Stroke(2.dp.toPx()))
    }
    cells.forEachIndexed { i, c ->
        // On the middle of the wall: inner walls are drawn at the start of the next cell.
        if ("right" in c.doors) door(Offset(if (i == cells.lastIndex) size.width - wall / 2 else lefts[i + 1] + wall / 2, size.height * 0.5f), 10.dp.toPx(), 32.dp.toPx())
        if ("bottom" in c.doors) door(Offset((lefts[i] + lefts[i + 1]) / 2, size.height - wall / 2), minOf(36.dp.toPx(), widths[i] - 8.dp.toPx()), 10.dp.toPx())
    }
}

@Composable
private fun RoomRow(r: Room, onClick: (() -> Unit)?) {
    val b = r.button
    val tone = RoomText.tone(r)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val dot = Modifier.size(10.dp)
        Box(if (RoomText.notSetUp(r)) dot.border(2.dp, Amber, CircleShape) else dot.background(toneColor(tone), CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(if (b != null) "${r.id} · Freezer button" else r.id, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(RoomText.note(r), color = if (tone == Tone.GREEN || tone == Tone.MUTED) Muted else toneColor(tone), fontSize = 13.sp)
        }
        if (r.temp != null) Text(RoomText.temperature(r.temp), color = if (r.temp.state == "ok") Ink else Faint, fontSize = 17.sp)
        if (onClick != null) Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, tint = Wall)
    }
}

/** Sue's boards 10 and 11: one room's freezer button, from its check-ins. Read only. */
@Composable
fun ButtonCardScreen(room: Room, state: RoomsState, problem: String?, now: Long, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val b = room.button
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BackArrow(onBack)
            Spacer(Modifier.width(4.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (b != null) "${room.id} · Freezer button" else room.id, color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
                Text(listOfNotNull(b?.key?.takeIf { it.isNotBlank() }, b?.place).joinToString(" · ").ifBlank { room.kind }, color = Muted, fontSize = 13.sp)
            }
        }
        LiveLine(state, problem, now)
        if (b == null) {
            if (RoomText.notSetUp(room)) AmberBlock(
                "NOT SET UP", "No emergency button is linked to this room in Siren, and there is no temperature data. Siren can't show problems in this room yet.",
                "Until it's set up, check this room in person.", warning = false,
            ) else Text("No emergency button is linked to this room in Siren.", color = Muted, fontSize = 15.sp)
        } else {
            ButtonDetails(room, b, now)
        }
    }
}

@Composable
private fun ButtonDetails(room: Room, b: ButtonInfo, now: Long) {
    when (b.state) {
        "alarm", "acked" -> RedBlock(b, now)
        "battery" -> AmberBlock(
            "ON BATTERY",
            "Mains power lost" + (b.batterySince?.let { " at ${Format.clock(it)} · ${Format.ago(it, now)}" } ?: "") + ". The button still works, but it stops when the battery runs out.",
            "Check the button's plug and power supply.", battery = true,
        )
        "offline" -> AmberBlock("OFFLINE", "A press here may not get through" + (b.lastSeen?.let { ". Last heard ${Format.clock(it)}" } ?: "") + ".", "Check its power and Wi-Fi.")
        "fault" -> AmberBlock("NEEDS CHECKING", "The button reports a broken or shorted wire, so a press may not get through.", "Check on the person first, then the button and its wire.")
        "unknown" -> AmberBlock("NOT FOUND", "Siren has no button called ${b.key}.", "Check the room settings.")
    }
    Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(16.dp)).border(1.dp, Border, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp)) {
        RoomText.rows(room, now).forEachIndexed { i, r ->
            if (i > 0) Divider(color = Line)
            CardRowView(r)
        }
    }
    Text(
        (if (b.state == "battery") "Clears by itself when mains power comes back. " else "Read from the button's check-ins. ") +
            "To change its Wi-Fi or server, go to the button and hold BOOT for 5 seconds.",
        color = Muted, fontSize = 13.sp, lineHeight = 19.sp,
    )
}

@Composable
private fun RedBlock(b: ButtonInfo, now: Long) {
    val acked = b.state == "acked"
    Column(
        Modifier.fillMaxWidth().background(if (acked) RedDark else Red, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AlarmBadge(pulse = !acked)
        Text(b.pressedAt?.let { "Pressed ${Format.clock(it)} · ${Format.ago(it, now)}" } ?: "Pressed", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(
            if (acked) "${b.ackedBy ?: "Someone"} is going" + (b.ackedAt?.let { " · acknowledged ${Format.clock(it)}" } ?: "")
            else "No one is going yet",
            color = RedSub, fontSize = 13.sp,
        )
    }
}

@Composable
private fun AmberBlock(tag: String, body: String, action: String, battery: Boolean = false, warning: Boolean = true) {
    Column(
        Modifier.fillMaxWidth().background(AmberBg, RoundedCornerShape(16.dp)).drawBehind {
            val w = 1.5.dp.toPx()
            drawRoundRect(Amber, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(16.dp.toPx() - w / 2), style = Stroke(w, pathEffect = if (warning) null else dashes()))
        }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (battery) { BatteryIcon(0.45f, Amber, Modifier.size(width = 28.dp, height = 16.dp)); Spacer(Modifier.width(10.dp)) }
            Text(tag, color = AmberInk, fontSize = 17.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            if (warning) Text("AMBER", color = AmberInk, fontSize = 12.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
        }
        Text(body, color = AmberInk, fontSize = 15.sp, lineHeight = 21.sp)
        Text(action, color = AmberInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun CardRowView(r: CardRow) {
    val color = toneColor(r.tone)
    val iconColor = if (r.tone == Tone.AMBER || r.tone == Tone.MUTED) color else Ink
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(r.label, color = Muted, fontSize = 14.sp, modifier = Modifier.width(108.dp))
        when (r.icon) {
            RowIcon.DOT -> Box(Modifier.size(9.dp).background(color, CircleShape))
            RowIcon.BARS -> SignalBars(r.level, iconColor)
            RowIcon.BATTERY -> BatteryIcon(r.level / 100f, iconColor, Modifier.size(width = 20.dp, height = 12.dp))
            RowIcon.PLUG -> PowerIcon(iconColor)
            RowIcon.NONE -> Unit
        }
        if (r.icon != RowIcon.NONE) Spacer(Modifier.width(8.dp))
        Text(r.value, color = color, fontSize = 15.sp, fontWeight = if (r.bold) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.weight(1f))
    }
}

/** Drawn, not the "⏻" character: fonts without it show an empty box. */
@Composable
private fun PowerIcon(color: Color) {
    Canvas(Modifier.size(14.dp)) {
        val w = 1.8.dp.toPx()
        drawArc(color, startAngle = -50f, sweepAngle = 280f, useCenter = false, topLeft = Offset(w / 2, w), size = Size(size.width - w, size.height - 1.5f * w), style = Stroke(w, cap = StrokeCap.Round))
        drawLine(color, Offset(size.width / 2, w / 2), Offset(size.width / 2, size.height * 0.5f), w, StrokeCap.Round)
    }
}

@Composable
private fun SignalBars(level: Int, color: Color) {
    Canvas(Modifier.size(width = 18.dp, height = 14.dp)) {
        val w = 3.dp.toPx(); val gap = 2.dp.toPx()
        for (i in 0 until 4) {
            val h = size.height * (i + 1) / 4f
            drawRoundRect(if (i < level) color else Color(0xFFD6D3D1), Offset(i * (w + gap), size.height - h), Size(w, h), CornerRadius(1.dp.toPx()))
        }
    }
}

@Composable
private fun BatteryIcon(fill: Float, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        val s = 1.5.dp.toPx()
        val nub = size.width * 0.1f
        drawRoundRect(color, Offset(s / 2, s / 2), Size(size.width - nub - s, size.height - s), CornerRadius(2.dp.toPx()), style = Stroke(s))
        drawRoundRect(color, Offset(size.width - nub, size.height * 0.3f), Size(nub, size.height * 0.4f), CornerRadius(1f))
        val inner = (size.width - nub - 4 * s) * fill.coerceIn(0f, 1f)
        if (inner > 0) drawRoundRect(color, Offset(2 * s, 2 * s), Size(inner, size.height - 4 * s), CornerRadius(1f))
    }
}

/** Sue's Wi-Fi tab: each button's connection and signal. Changing Wi-Fi from Siren waits for the user's OK on how the password is kept. */
@Composable
fun ButtonWifiScreen(state: RoomsState?, problem: String?, now: Long, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("SIREN", color = Red, fontSize = 13.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold)
            LiveLine(state, problem, now)
        }
        Text("Button Wi-Fi", color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
        Text("Your phone stays on its Wi-Fi. This shows how each freezer button is connected.", color = Muted, fontSize = 14.sp)
        val rooms = state?.rooms?.filter { it.button != null }.orEmpty()
        if (rooms.isEmpty()) {
            Text(if (state == null) problem ?: "Loading…" else "No freezer buttons are set up yet.", color = Muted, fontSize = 15.sp)
        } else {
            Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(16.dp)).border(1.dp, Border, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp)) {
                rooms.forEachIndexed { i, r ->
                    if (i > 0) Divider(color = Line)
                    val b = r.button!!
                    val (text, tone) = RoomText.wifiLine(b)
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(toneColor(if (tone == Tone.NORMAL) Tone.GREEN else tone), CircleShape))
                        Spacer(Modifier.width(12.dp))
                        Text(r.id, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(48.dp))
                        Text(text, color = if (tone == Tone.NORMAL) Ink else toneColor(tone), fontSize = 14.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        Text("To change a button's Wi-Fi today, go to the button and hold BOOT for 5 seconds. Changing it for all buttons from here is planned.", color = Muted, fontSize = 13.sp, lineHeight = 19.sp)
    }
}
