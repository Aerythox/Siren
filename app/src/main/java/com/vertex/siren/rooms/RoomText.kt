package com.vertex.siren.rooms

import com.vertex.siren.model.Format
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class Tone { NORMAL, GREEN, RED, AMBER, MUTED }

enum class RowIcon { NONE, DOT, BARS, BATTERY, PLUG }

/** One row of the Freezer button card (Sue's boards 10 and 11). */
data class CardRow(val label: String, val value: String, val tone: Tone, val icon: RowIcon = RowIcon.NONE, val bold: Boolean = false, val level: Int = 0)

/** Plain words for rooms and buttons. Pure, so it's unit-tested. */
object RoomText {
    /** Sue: Good ≥ -67, Fair -68 to -75, Weak < -75 dBm. */
    fun signalWord(rssi: Int): String = when {
        rssi >= -67 -> "Good"
        rssi >= -75 -> "Fair"
        else -> "Weak"
    }

    fun signalBars(rssi: Int): Int = when {
        rssi >= -60 -> 4
        rssi >= -67 -> 3
        rssi >= -75 -> 2
        else -> 1
    }

    /** No button and no temperature reading (user, 17 Dec): yellow, so nobody takes it for a watched room. */
    fun notSetUp(r: Room): Boolean = r.button == null && r.temp?.state != "ok"

    fun tone(r: Room): Tone = if (notSetUp(r)) Tone.AMBER else tone(r.button)

    fun short(r: Room): String = if (notSetUp(r)) "NOT SET UP" else short(r.button)

    fun note(r: Room): String = if (notSetUp(r)) "No button linked · no temperature data" else note(r.button)

    fun tone(b: ButtonInfo?): Tone = when (b?.state) {
        null, "nodata" -> Tone.MUTED
        "alarm", "acked" -> Tone.RED
        "fault", "offline", "battery", "unknown" -> Tone.AMBER
        "disabled" -> Tone.MUTED
        else -> Tone.GREEN
    }

    /** The word inside the small floor plan. */
    fun short(b: ButtonInfo?): String = when (b?.state) {
        null -> ""
        "alarm" -> "ALARM"
        "acked" -> "GOING"
        "fault" -> "CHECK"
        "offline" -> "OFFLINE"
        "battery" -> "BATTERY"
        "unknown" -> "NOT FOUND"
        "nodata" -> "NO DATA"
        "disabled" -> "OFF"
        else -> "OK"
    }

    /** The second line of a room row. */
    fun note(b: ButtonInfo?): String = when (b?.state) {
        null -> "No button linked"
        "alarm" -> listOfNotNull(b.pressedAt?.let { "Pressed ${Format.clock(it)}" }, "no one going yet").joinToString(" · ")
        "acked" -> "${b.ackedBy ?: "Someone"} is going"
        "fault" -> "Needs checking"
        "offline" -> "Offline" + (b.lastSeen?.let { " · last heard ${Format.clock(it)}" } ?: "")
        "battery" -> "On battery" + (b.batterySince?.let { " since ${Format.clock(it)}" } ?: "")
        "unknown" -> "Button not found in Siren"
        "nodata" -> "No live data"
        "disabled" -> "Button turned off"
        else -> "Ready" + (b.lastSeen?.let { " · checked in ${Format.clock(it)}" } ?: "")
    }

    fun temperature(t: Temp?): String = when {
        t == null -> ""
        t.state == "ok" && t.value != null -> Format.reading(t.value, "°C")
        else -> "— °C"
    }

    /** "09:00 · 12 min ago" today, "Mon 09:00 · 6 days ago" before. */
    fun whenText(at: Long?, now: Long): String {
        if (at == null) return "Never"
        val sameDay = Calendar.getInstance().run {
            timeInMillis = at; val d = get(Calendar.DAY_OF_YEAR) to get(Calendar.YEAR)
            timeInMillis = now; d == (get(Calendar.DAY_OF_YEAR) to get(Calendar.YEAR))
        }
        if (sameDay) return "${Format.clock(at)} · ${Format.ago(at, now)}"
        val days = ((now - at).coerceAtLeast(0) / 86_400_000L).coerceAtLeast(1)
        val day = SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(at))
        return "$day · $days day${if (days == 1L) "" else "s"} ago"
    }

    /** An offline button's old values never look current: grey, and marked as the last known (Sue). */
    private const val LAST = "Last known: "

    fun battery(b: ButtonInfo): CardRow {
        val mv = b.batteryMv
        if (mv == null) return CardRow("Battery", "Not measured on this button", Tone.MUTED)
        val charge = listOfNotNull(b.batteryPct?.let { "$it%" }, String.format(Locale.US, "%.2f V", mv / 1000.0))
        if (b.offline) return CardRow("Battery", LAST + charge.joinToString(" · "), Tone.MUTED, RowIcon.BATTERY, level = b.batteryPct ?: 0)
        val parts = charge + listOfNotNull(if (b.onBattery == true) "falling" else null)
        return CardRow("Battery", parts.joinToString(" · "), if (b.onBattery == true) Tone.AMBER else Tone.NORMAL, RowIcon.BATTERY, level = b.batteryPct ?: 0)
    }

    /** Wi-Fi tab line: "office-net · signal good" (network name once buttons report it). */
    fun wifiLine(b: ButtonInfo): Pair<String, Tone> = when {
        b.offline -> ("Offline" + (b.lastSeen?.let { " since ${Format.clock(it)}" } ?: "")) to Tone.AMBER
        b.state == "unknown" -> "Not found in Siren" to Tone.AMBER
        else -> listOfNotNull(b.ssid, b.rssi?.let { "signal ${signalWord(it).lowercase(Locale.ROOT)} ($it dBm)" } ?: "no signal reading yet")
            .joinToString(" · ") to Tone.NORMAL
    }

    fun rows(room: Room, now: Long): List<CardRow> {
        val b = room.button ?: return emptyList()
        val out = mutableListOf<CardRow>()
        out += when {
            b.onBattery == null -> CardRow("Power", "Not measured on this button", Tone.MUTED)
            b.offline -> if (b.onBattery) CardRow("Power", LAST + "on battery", Tone.MUTED, RowIcon.DOT) else CardRow("Power", LAST + "Mains", Tone.MUTED, RowIcon.PLUG)
            b.onBattery -> CardRow("Power", "ON BATTERY" + (b.batterySince?.let { " since ${Format.clock(it)}" } ?: ""), Tone.AMBER, RowIcon.DOT, bold = true)
            else -> CardRow("Power", "Mains", Tone.NORMAL, RowIcon.PLUG)
        }
        out += battery(b)
        out += when {
            b.offline -> CardRow("Connection", "Offline" + (b.lastSeen?.let { " · last heard ${Format.clock(it)}" } ?: ""), Tone.AMBER, RowIcon.DOT, bold = true)
            b.state == "unknown" -> CardRow("Connection", "Not found in Siren", Tone.AMBER, RowIcon.DOT, bold = true)
            else -> if (b.lastSeen == null) CardRow("Connection", "Not heard from yet", Tone.MUTED, RowIcon.DOT)
            else CardRow("Connection", "Online · checked in ${Format.clock(b.lastSeen)}", Tone.GREEN, RowIcon.DOT)
        }
        out += when (b.state) {
            "alarm", "acked" -> CardRow("Button", "Pressed", Tone.RED, bold = true)
            "fault" -> CardRow("Button", "Needs checking", Tone.AMBER, RowIcon.DOT, bold = true)
            "disabled" -> CardRow("Button", "Turned off", Tone.MUTED)
            "nodata" -> CardRow("Button", "No live data", Tone.MUTED)
            "offline" -> CardRow("Button", "Not known while offline", Tone.MUTED)
            "unknown" -> CardRow("Button", "Not known", Tone.MUTED)
            else -> CardRow("Button", "Normal", Tone.NORMAL)
        }
        out += b.rssi?.let {
            val signal = "${signalWord(it)} · $it dBm"
            CardRow("Wi-Fi signal", if (b.offline) LAST + signal else signal, if (b.offline) Tone.MUTED else Tone.NORMAL, RowIcon.BARS, level = signalBars(it))
        }
            ?: CardRow("Wi-Fi signal", "No reading yet", Tone.MUTED)
        room.temp?.let { t ->
            out += if (t.state == "ok" && t.value != null) CardRow("Temperature", Format.reading(t.value, "°C"), Tone.NORMAL)
            else CardRow("Temperature", t.at?.let { "No reading since ${Format.clock(it)}" } ?: "No reading", Tone.MUTED)
        }
        out += CardRow("Last press", whenText(b.lastPressAt, now), Tone.NORMAL)
        out += CardRow("Last TEST", whenText(b.lastTestAt, now), Tone.NORMAL)
        out += CardRow("Firmware", b.firmware ?: "Unknown", if (b.firmware == null) Tone.MUTED else Tone.NORMAL)
        return out
    }
}
