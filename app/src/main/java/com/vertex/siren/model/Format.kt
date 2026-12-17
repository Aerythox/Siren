package com.vertex.siren.model

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Plain-words formatting shared by the alarm screen and notifications. Pure, so it's unit-tested. */
object Format {
    /** -3.8 -> "-3.8 °C"; -5.0 -> "-5 °C". */
    fun reading(value: Double, unit: String): String {
        if (value.isNaN()) return "-- $unit"
        val rounded = Math.round(value * 10) / 10.0
        val text = if (rounded == Math.floor(rounded)) rounded.toLong().toString() else rounded.toString()
        return "$text $unit"
    }

    /** 272_000 ms -> "4:32". Never negative. */
    fun countdown(ms: Long): String {
        val total = (ms.coerceAtLeast(0) + 999) / 1000
        return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }

    /** Elapsed minutes, at least 0. */
    fun minutesSince(startedAt: Long, now: Long): Long = ((now - startedAt).coerceAtLeast(0)) / 60_000

    fun ago(startedAt: Long, now: Long): String {
        val m = minutesSince(startedAt, now)
        return if (m < 1) "just now" else "$m min ago"
    }

    fun clock(epochMs: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))

    fun trendWords(trend: Trend): String = when (trend) {
        Trend.RISING -> "rising ↑"
        Trend.FALLING -> "falling ↓"
        Trend.STEADY -> "steady"
        Trend.UNKNOWN -> ""
    }

    /** "Alerting Ana in 4:32 if nobody acknowledges" (no phone calls: no paid services). */
    fun escalation(alert: Alert, now: Long): String? {
        val who = alert.escalateTo ?: return null
        val at = alert.escalateAt ?: return null
        return if (at > now) "Alerting $who in ${countdown(at - now)} if nobody acknowledges"
        else "$who has been alerted too"
    }

    fun alsoAlerted(alert: Alert): String? =
        if (alert.alsoAlerted.isEmpty()) null
        else "Also alerted: ${alert.alsoAlerted.joinToString(", ")} · nobody has acknowledged yet"

    /** Other alarms waiting behind [shown]: "Also ringing: R2 freezer, R3 freezer". The title instead when the place is the same. */
    fun alsoRinging(waiting: List<Alert>, shown: Alert? = null): String? =
        if (waiting.isEmpty()) null
        else "Also ringing: " + waiting.joinToString(", ") { if (it.place.isBlank() || it.place == shown?.place) it.title else it.place }

    /** Big line and the line under it. Button alarms all have the same title, so there the place leads. */
    fun headline(alert: Alert): Pair<String, String> =
        if (isButtonAlarm(alert) && alert.place.isNotBlank()) alert.place to alert.title else alert.title to alert.place

    /** While the next alarm in line shows: what happened to the one before it, so the hold doesn't seem to have failed. */
    fun previousEnded(previous: Alert, at: String, elsewhere: Boolean, cleared: Boolean): String {
        val how = when {
            cleared && isButtonAlarm(previous) -> "button reset"
            cleared -> "back in range"
            elsewhere -> "acknowledged by someone else"
            else -> "acknowledged"
        }
        return "${previous.place.ifBlank { previous.title }} $how · $at. This is the next alarm."
    }

    /** A pressed emergency button: CRITICAL with no reading and no limit. Temperature alarms always have them. */
    fun isButtonAlarm(alert: Alert): Boolean = alert.level == Level.CRITICAL && alert.value.isNaN() && alert.limit.isNaN()

    /** What an acknowledge did, and what ends the alarm. The button's own buzzer isn't silenced by a phone. */
    fun afterAck(alert: Alert): String =
        if (isButtonAlarm(alert)) "Phones are silent for everyone. Escalation stopped. The alarm and the button's buzzer stay on until the button is reset."
        else "Sound off for everyone. Escalation stopped. The alert stays open until the reading is back in range."

    /** Expanded text of the alarm notification. */
    fun alarmDetails(alert: Alert, waiting: List<Alert>, now: Long): String = listOfNotNull(
        summary(alert, now),
        alert.message.takeIf { isButtonAlarm(alert) && it.isNotBlank() },
        alsoRinging(waiting, alert),
        escalation(alert, now),
    ).joinToString("\n")

    /** Lines of an AMBER notification; the first shows while it's collapsed. */
    fun amberLines(alert: Alert): List<String> {
        val numbers = readingAndLimit(alert)
            ?: return listOf(alert.place, alert.message).filter { it.isNotBlank() }.ifEmpty { listOf("Check soon") }
        return listOfNotNull("$numbers · check soon", alert.criticalAbove?.let { "Becomes CRITICAL above ${reading(it, alert.unit)}" })
    }

    /** Heading and text once the alarm has ended. */
    fun ended(alert: Alert, at: String): Pair<String, String> =
        if (isButtonAlarm(alert)) "Button reset · $at" to "Alarm ended for everyone."
        else "Back in range · $at" to "The reading recovered. Alarm stopped for everyone."

    /** "-3.8 °C, limit -5 °C", or null for an alert without a reading (the emergency buttons). */
    fun readingAndLimit(alert: Alert): String? = when {
        alert.value.isNaN() -> null
        alert.limit.isNaN() -> reading(alert.value, alert.unit)
        else -> "${reading(alert.value, alert.unit)}, limit ${reading(alert.limit, alert.unit)}"
    }

    /** One-line summary for notifications: "-3.8 °C, limit -5 °C · rising · 6 min", or "R1 freezer · 2 min ago". */
    fun summary(alert: Alert, now: Long): String {
        val trend = when (alert.trend) { Trend.RISING -> "rising · "; Trend.FALLING -> "falling · "; Trend.STEADY -> "steady · "; Trend.UNKNOWN -> "" }
        val numbers = readingAndLimit(alert)
            ?: return listOf(alert.place, ago(alert.startedAt, now)).filter { it.isNotBlank() }.joinToString(" · ")
        return "$numbers · $trend${minutesSince(alert.startedAt, now)} min"
    }
}
