package com.vertex.siren.live

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vertex.siren.model.Alert
import com.vertex.siren.model.Level
import com.vertex.siren.model.Status
import com.vertex.siren.model.Trend
import java.time.Instant

/**
 * Directus real-time (WebSocket at /websocket) messages Siren sends and reads. Pure, so it's
 * unit-tested. Collection names come from the company's table prefix. Rows the phone sees are limited by its Directus role (Moe's phone policy).
 */
object LiveProtocol {
    const val UID_DELIVERIES = "deliveries"
    const val UID_ALERTS = "alerts"

    fun auth(token: String): String = JsonObject().apply {
        addProperty("type", "auth"); addProperty("access_token", token)
    }.toString()

    fun pong(): String = JsonObject().apply { addProperty("type", "pong") }.toString()

    /**
     * This phone's deliveries for alerts still open; init event = the catch-up after every reconnect.
     * No device filter here: the phone's Directus role already limits deliveries to its own device,
     * and it can't read devices.directus_user (filtering on it gets a 403).
     */
    fun subscribeDeliveries(tablePrefix: String): String = subscribe(
        UID_DELIVERIES, tablePrefix + "deliveries",
        fields = listOf("id", "channel", "step", "alert_id.*"),
        filter = """{"alert_id":{"status":{"_eq":"OPEN"}}}""",
    )

    /** Status changes of the alerts this phone can see: ACKNOWLEDGED/CLEARED stop ringing everywhere. */
    fun subscribeAlerts(tablePrefix: String): String = subscribe(
        UID_ALERTS, tablePrefix + "alerts",
        fields = listOf("id", "status", "acknowledged_at", "cleared_at"),
        filter = null,
    )

    private fun subscribe(uid: String, collection: String, fields: List<String>, filter: String?): String {
        val query = JsonObject().apply {
            add("fields", JsonArray().also { a -> fields.forEach { a.add(it) } })
            // Newest first: Directus sends at most 100 rows, and by default those are the OLDEST.
            add("sort", JsonArray().also { it.add("-id") })
            if (filter != null) add("filter", JsonParser.parseString(filter))
        }
        return JsonObject().apply {
            addProperty("type", "subscribe"); addProperty("uid", uid)
            addProperty("collection", collection); add("query", query)
        }.toString()
    }

    data class Delivery(val id: String, val channel: String, val step: Int, val alert: Alert?)
    data class AlertStatus(val id: String, val status: Status)

    sealed class Event {
        object AuthOk : Event()
        data class AuthFailed(val reason: String) : Event()
        object Ping : Event()
        data class Deliveries(val event: String, val rows: List<Delivery>) : Event()
        data class Alerts(val event: String, val rows: List<AlertStatus>) : Event()
        data class Error(val reason: String) : Event()
        object Other : Event()
    }

    fun parse(text: String, sourceLabel: String = "alert server"): Event {
        val o = try { JsonParser.parseString(text).asJsonObject } catch (e: Exception) { return Event.Other }
        return when (o.str("type")) {
            "auth" -> if (o.str("status") == "ok") Event.AuthOk
                else Event.AuthFailed(o.getAsJsonObject("error")?.str("code") ?: "auth error")
            "ping" -> Event.Ping
            // A refused subscribe (e.g. FORBIDDEN) comes back as type "subscribe" with status "error".
            "subscribe" -> if (o.str("status") == "error")
                Event.Error(o.getAsJsonObject("error")?.str("code") ?: "subscription error") else Event.Other
            "subscription" -> {
                val ev = o.str("event") ?: "init"
                if (ev == "error" || o.str("status") == "error") {
                    return Event.Error(o.getAsJsonObject("error")?.str("code") ?: "subscription error")
                }
                val data = o.get("data")
                val rows = when {
                    data == null || data.isJsonNull -> emptyList()
                    data.isJsonArray -> data.asJsonArray.toList()
                    else -> listOf(data)
                }
                when (o.str("uid")) {
                    UID_DELIVERIES -> Event.Deliveries(ev, rows.mapNotNull { delivery(it, sourceLabel) })
                    UID_ALERTS -> Event.Alerts(ev, rows.mapNotNull { alertStatus(it) })
                    else -> Event.Other
                }
            }
            else -> Event.Other
        }
    }

    private fun delivery(e: JsonElement, sourceLabel: String): Delivery? {
        if (!e.isJsonObject) return null
        val o = e.asJsonObject
        val id = o.str("id") ?: return null
        val a = o.get("alert_id")
        return Delivery(id, o.str("channel") ?: "PUSH", o.get("step")?.takeIf { !it.isJsonNull }?.asInt ?: 1,
            if (a != null && a.isJsonObject) alert(a.asJsonObject, sourceLabel) else null)
    }

    private fun alertStatus(e: JsonElement): AlertStatus? {
        if (!e.isJsonObject) return null
        val o = e.asJsonObject
        val id = o.str("id") ?: return null
        val st = runCatching { Status.valueOf(o.str("status") ?: "") }.getOrNull() ?: return null
        return AlertStatus(id, st)
    }

    /** <tablePrefix>alerts row -> the screen's Alert. Fields the phone can't read stay empty. */
    fun alert(o: JsonObject, sourceLabel: String = "alert server"): Alert? {
        val id = o.str("id") ?: return null
        val level = runCatching { Level.valueOf(o.str("level") ?: "") }.getOrNull() ?: return null
        val started = o.str("started_at")?.let { runCatching { Instant.parse(normalizeIso(it)).toEpochMilli() }.getOrNull() }
        return Alert(
            id = id,
            level = level,
            status = runCatching { Status.valueOf(o.str("status") ?: "") }.getOrDefault(Status.OPEN),
            source = sourceLabel,
            sourceRef = o.str("source_ref") ?: "",
            dedupeKey = o.str("dedupe_key") ?: "",
            title = o.str("title") ?: "Alert",
            place = o.str("place") ?: "",
            value = o.num("value") ?: Double.NaN,
            limit = o.num("limit_value") ?: Double.NaN,
            criticalAbove = null,
            unit = o.str("unit") ?: "°C",
            trend = Trend.UNKNOWN,
            startedAt = started ?: System.currentTimeMillis(),
            alsoAlerted = emptyList(),
            escalateTo = null,
            escalateAt = null,
            message = o.str("message")?.trim() ?: "",
        )
    }

    /** Directus may send "2026-12-14T08:41:00" (no zone) or with Z/offset; treat no zone as UTC. */
    fun normalizeIso(s: String): String =
        if (Regex("""(Z|[+-]\d{2}:?\d{2})$""").containsMatchIn(s)) s else s + "Z"

    private fun JsonObject.str(k: String): String? = get(k)?.takeIf { !it.isJsonNull }?.let {
        if (it.isJsonPrimitive) it.asString else null
    }

    private fun JsonObject.num(k: String): Double? = get(k)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.let {
        runCatching { it.asDouble }.getOrNull()
    }
}
