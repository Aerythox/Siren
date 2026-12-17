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

    /** A pressed emergency button: CRITICAL with no reading and no limit. Temperature alarms always have them. */
    fun isButtonAlarm(alert: Alert): Boolean = alert.level == Level.CRITICAL && alert.value.isNaN() && alert.limit.isNaN()

    /** What ends the alarm after an acknowledge. */
    fun staysOpen(alert: Alert): String =
        if (isButtonAlarm(alert)) "The alarm stays open until the button is reset."
        else "The alert stays open until the reading is back in range."

    /** Heading and text once the alarm has ended. */
    fun ended(alert: Alert, at: String): Pair<String, String> =
        if (isButtonAlarm(alert)) "Button reset · $at" to "Alarm ended for everyone."
        else "Back in range · $at" to "The reading recovered. Alarm stopped for everyone."

    /** One-line summary for notifications: "-3.8 °C, limit -5 °C · rising · 6 min". */
    fun summary(alert: Alert, now: Long): String {
        val trend = when (alert.trend) { Trend.RISING -> "rising · "; Trend.FALLING -> "falling · "; Trend.STEADY -> "steady · "; Trend.UNKNOWN -> "" }
        return "${reading(alert.value, alert.unit)}, limit ${reading(alert.limit, alert.unit)} · $trend${minutesSince(alert.startedAt, now)} min"
    }
}
