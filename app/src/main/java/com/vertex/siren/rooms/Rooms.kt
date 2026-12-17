package com.vertex.siren.rooms

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vertex.siren.BuildConfig
import com.vertex.siren.live.LiveProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Rooms and their freezer buttons, from the Siren server's GET /app/rooms (the same data as the
 * wall room map). The phone proves who it is with its own token; it never joins a button's Wi-Fi.
 */
data class RoomsState(val title: String, val fetchedAt: Long, val tempsLive: Boolean, val cells: List<Cell>) {
    val rooms: List<Room> get() = cells.filterIsInstance<Room>()
    fun roomForButton(key: String?): Room? = key?.let { k -> rooms.firstOrNull { it.button?.key == k } }
}

sealed class Cell { abstract val doors: Set<String> }

data class Hall(val label: String, override val doors: Set<String>) : Cell()

data class Room(
    val id: String,
    val kind: String,
    val keeps: String,
    override val doors: Set<String>,
    val temp: Temp?,
    val button: ButtonInfo?,
) : Cell()

/** state: ok | stale | missing | unknown. value only when ok. */
data class Temp(val state: String, val value: Double?, val at: Long?)

/** state: ok | alarm | acked | fault | offline | battery | unknown | disabled. */
data class ButtonInfo(
    val state: String,
    val key: String,
    val place: String?,
    val lastSeen: Long?,
    val pressedAt: Long?,
    val ackedAt: Long?,
    val ackedBy: String?,
    val faultSince: Long?,
    val batterySince: Long?,
    val rssi: Int?,
    val batteryMv: Int?,
    val batteryPct: Int?,
    val onBattery: Boolean?,
    val firmware: String?,
    val ssid: String?,
    val lastPressAt: Long?,
    val lastTestAt: Long?,
)

object RoomsApi {
    sealed class Result {
        data class Ok(val state: RoomsState) : Result()
        object NotAllowed : Result()
        object Unreachable : Result()
        object NotSetUp : Result()
    }

    private val _state = MutableStateFlow<RoomsState?>(null)
    /** Last good snapshot (the alarm screen uses it to link a button alarm to its room). */
    val state: StateFlow<RoomsState?> = _state

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    suspend fun refresh(now: Long = System.currentTimeMillis()): Result {
        if (BuildConfig.SIREN_SERVER_URL.isBlank() || BuildConfig.DIRECTUS_TOKEN.isBlank()) return Result.NotSetUp
        val r = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url(BuildConfig.SIREN_SERVER_URL.trimEnd('/') + "/app/rooms")
                    .header("Authorization", "Bearer " + BuildConfig.DIRECTUS_TOKEN)
                    .get().build()
                http.newCall(req).execute().use { parse(it.code, it.body?.string(), now) }
            } catch (e: Exception) {
                Result.Unreachable
            }
        }
        if (r is Result.Ok) _state.value = r.state
        return r
    }

    /** Pure; unit-tested. */
    fun parse(code: Int, text: String?, now: Long): Result {
        if (code == 401 || code == 403) return Result.NotAllowed
        if (code != 200) return Result.Unreachable
        val o = runCatching { JsonParser.parseString(text ?: "").asJsonObject }.getOrNull() ?: return Result.Unreachable
        if (o.bool("ok") != true) return Result.Unreachable
        val cells = o.getAsJsonArray("cells")?.mapNotNull { e -> e.takeIf { it.isJsonObject }?.asJsonObject?.let(::cell) } ?: emptyList()
        return Result.Ok(RoomsState(o.str("title") ?: "Rooms", now, o.str("temps") == "ok", cells))
    }

    private fun cell(o: JsonObject): Cell? {
        val doors = o.getAsJsonArray("doors")?.mapNotNull { it.takeIf { e -> e.isJsonPrimitive }?.asString }?.toSet() ?: emptySet()
        if (o.bool("hall") == true) return Hall(o.str("label") ?: "Hallway", doors)
        val id = o.str("id") ?: return null
        return Room(id, o.str("kind") ?: "", o.str("keeps") ?: "", doors, o.obj("temp")?.let(::temp), o.obj("button")?.let(::button))
    }

    private fun temp(o: JsonObject) = Temp(o.str("state") ?: "unknown", o.num("value"), time(o.str("at")))

    private fun button(o: JsonObject) = ButtonInfo(
        state = o.str("state") ?: "unknown",
        key = o.str("key") ?: "",
        place = o.str("place"),
        lastSeen = time(o.str("lastSeen")),
        pressedAt = time(o.str("pressedAt")),
        ackedAt = time(o.str("ackedAt")),
        ackedBy = o.str("ackedBy"),
        faultSince = time(o.str("since")),
        batterySince = time(o.str("batterySince")),
        rssi = o.num("rssi")?.toInt(),
        batteryMv = o.num("batteryMv")?.toInt(),
        batteryPct = o.num("batteryPct")?.toInt(),
        onBattery = o.bool("onBattery"),
        firmware = o.str("firmware"),
        ssid = o.str("ssid"),
        lastPressAt = time(o.str("lastPressAt")),
        lastTestAt = time(o.str("lastTestAt")),
    )

    /** Directus dateTime has no zone and is UTC. */
    fun time(s: String?): Long? = s?.let { runCatching { Instant.parse(LiveProtocol.normalizeIso(it.trim().replace(' ', 'T'))).toEpochMilli() }.getOrNull() }

    private fun JsonObject.el(k: String): JsonElement? = get(k)?.takeIf { !it.isJsonNull }
    private fun JsonObject.str(k: String): String? = el(k)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.num(k: String): Double? = el(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
    private fun JsonObject.bool(k: String): Boolean? = el(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
    private fun JsonObject.obj(k: String): JsonObject? = el(k)?.takeIf { it.isJsonObject }?.asJsonObject
}
