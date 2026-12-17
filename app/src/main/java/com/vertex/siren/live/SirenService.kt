package com.vertex.siren.live

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.gson.JsonObject
import com.vertex.siren.BuildConfig
import com.vertex.siren.R
import com.vertex.siren.alarm.AlarmController
import com.vertex.siren.amber.AmberNotifier
import com.vertex.siren.model.Company
import com.vertex.siren.model.Format
import com.vertex.siren.model.Status
import com.vertex.siren.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Always-on connection to the alert server (Directus real-time). No Firebase (user decision):
 * Siren rings only while this connection is up, so it reconnects with backoff, catches up on
 * every reconnect (the subscription's init rows), checks in every 5 min and tells the user when
 * it's offline. Foreground service type systemExempted (alarm app holding USE_EXACT_ALARM).
 */
class SirenService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val company = Company.current
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)   // WebSocket: Directus pings every 30 s
        .build()
    /** REST calls need an end: with the socket's client one hung reply would hold back every later acknowledgement. */
    private val restHttp = http.newBuilder()
        .readTimeout(15, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
    private val sendingAcks = Mutex()
    private var socket: WebSocket? = null
    private var connectJob: Job? = null
    private var attempt = 0
    @Volatile private var lastMessageAt = 0L
    private var network: Network? = null
    private var deviceId: String? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        com.vertex.siren.signin.Session.load(this)
        ensureChannel(this)
        goForeground()
        scope.launch { LiveStatus.state.collectLatest { goForeground() } }
        scope.launch { watchAcks() }
        scope.launch { checkInLoop() }
        scope.launch { watchdog() }
        registerNetwork()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        if (!LiveStatus.configured()) {
            LiveStatus.set(LiveStatus.State.NotSetUp)
        } else if (intent?.action == ACTION_RECONNECT || socket == null) {
            reconnectNow()
        }
        return START_STICKY
    }

    // ---- connection ---------------------------------------------------------------------

    private fun reconnectNow() {
        attempt = 0
        connectJob?.cancel()
        connectJob = scope.launch { connect() }
    }

    private fun scheduleReconnect(reason: String) {
        socket = null
        LiveStatus.set(LiveStatus.State.Offline(System.currentTimeMillis(), reason))
        if (connectJob?.isActive == true) return
        connectJob = scope.launch {
            delay(backoffMs(attempt++))
            connect()
        }
    }

    private fun connect() {
        socket?.cancel()
        lastMessageAt = System.currentTimeMillis()
        LiveStatus.set(
            (LiveStatus.state.value as? LiveStatus.State.Offline) ?: LiveStatus.State.Connecting
        )
        val wsUrl = BuildConfig.DIRECTUS_URL.trimEnd('/').replaceFirst(Regex("^http"), "ws") + "/websocket"
        socket = http.newWebSocket(Request.Builder().url(wsUrl).build(), Listener())
    }

    /** Callbacks arrive on OkHttp's threads. Whether the socket is still ours is checked on the main thread, where it changes. */
    private inner class Listener : WebSocketListener() {
        private fun ifCurrent(ws: WebSocket, f: () -> Unit) { scope.launch { if (ws === socket) f() } }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(LiveProtocol.auth(BuildConfig.DIRECTUS_TOKEN))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val e = LiveProtocol.parse(text, company.sourceLabel)
            ifCurrent(webSocket) { lastMessageAt = System.currentTimeMillis(); handle(webSocket, e) }
        }

        /** The server is closing: answer, so onClosed comes now and not after the 90 s watchdog. */
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            ifCurrent(webSocket) { scheduleReconnect("closed") }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w(TAG, "connection failed: ${t.javaClass.simpleName}")
            ifCurrent(webSocket) { scheduleReconnect("unreachable") }
        }
    }

    private fun handle(ws: WebSocket, e: LiveProtocol.Event) {
        when (e) {
            LiveProtocol.Event.AuthOk -> {
                // "Connected" (and the backoff reset) waits for the deliveries catch-up below,
                // so a refused subscription never shows as "Siren is on".
                ws.send(LiveProtocol.subscribeDeliveries(company.tablePrefix))
                ws.send(LiveProtocol.subscribeAlerts(company.tablePrefix))
                scope.launch { checkIn() }
            }
            is LiveProtocol.Event.AuthFailed -> {
                Log.w(TAG, "auth failed: ${e.reason}")
                ws.close(1000, null)
                scheduleReconnect("sign-in refused")
            }
            LiveProtocol.Event.Ping -> ws.send(LiveProtocol.pong())
            is LiveProtocol.Event.Deliveries -> {
                if (LiveStatus.state.value !is LiveStatus.State.Connected) {
                    attempt = 0
                    LiveStatus.set(LiveStatus.State.Connected(System.currentTimeMillis()))
                    scope.launch { flushAcks() }
                }
                onDeliveries(e.rows)
            }
            is LiveProtocol.Event.Alerts -> onAlerts(e.rows)
            // Never show "on" while alerts can't arrive: drop the link and retry with backoff.
            is LiveProtocol.Event.Error -> {
                Log.w(TAG, "subscription error: ${e.reason}")
                ws.close(1000, null)
                scheduleReconnect("alerts refused")
            }
            LiveProtocol.Event.Other -> Unit
        }
    }

    private fun onDeliveries(rows: List<LiveProtocol.Delivery>) {
        val actions = Decisions.forDeliveries(rows, Handled.all(this), AlarmController.openIds(), AckQueue.ackedHere(this) + AlarmController.ackedNow())
        Handled.add(this, rows.map { it.id })
        for (a in actions) when (a) {
            is Decisions.Action.Ring -> AlarmController.start(this, a.delivery.alert!!)
            is Decisions.Action.Notify -> AmberNotifier.post(this, a.delivery.alert!!)
            is Decisions.Action.Stop -> Unit
        }
    }

    private fun onAlerts(rows: List<LiveProtocol.AlertStatus>) {
        for (a in Decisions.forAlerts(rows, AlarmController.openIds())) if (a is Decisions.Action.Stop) {
            AlarmController.stopRemote(a.alertId, cleared = a.status == Status.CLEARED)
        }
        removeNotifications(rows.filter { it.status != Status.OPEN }.map { it.id }.toSet())
    }

    /** An alert that is over takes its AMBER (or fallback alarm) notification with it. */
    private fun removeNotifications(alertIds: Set<String>) {
        val nm = getSystemService(NotificationManager::class.java)
        for (n in nm.activeNotifications) if (n.tag != null && n.tag in alertIds) nm.cancel(n.tag, n.id)
    }

    // ---- acknowledgements, check-ins, watchdog -------------------------------------------

    /** When this phone acknowledges a server alert, queue it and send it (retried until it lands). */
    private suspend fun watchAcks() {
        for (id in AlarmController.acks) {
            AckQueue.add(this, id)
            removeNotifications(setOf(id))
            scope.launch { flushAcks() } // not waited for: the next acknowledgement must be saved at once too
        }
    }

    private suspend fun flushAcks() {
        if (!LiveStatus.configured()) return
        sendingAcks.withLock {
            for (id in AckQueue.all(this)) {
                val body = JsonObject().apply { addProperty("alert_id", id); addProperty("via", "APP"); add("note", null) }
                val r = send("POST", "/items/" + company.table("acknowledgements"), body.toString())
                // 400: the alert no longer exists, so trying again can't help. Anything else is retried.
                if (r.ok || r.code == 400) AckQueue.remove(this, id)
            }
        }
    }

    private suspend fun checkInLoop() {
        while (scope.isActive) {
            delay(CHECK_IN_MS)
            if (LiveStatus.state.value is LiveStatus.State.Connected) checkIn()
        }
    }

    private suspend fun checkIn() {
        // The phone's role only sees its own device row (and can't filter on directus_user: 403).
        val row = rest("GET", "/items/" + company.table("devices") + "?fields=id,person_id&limit=1", null)
            ?.let { com.google.gson.JsonParser.parseString(it).asJsonObject.getAsJsonArray("data") }
            ?.firstOrNull()?.asJsonObject ?: return
        val id = row.get("id")?.asString?.also { deviceId = it } ?: return
        // An admin unlinked this phone (or someone signed out elsewhere): show sign-in again.
        val linked = row.get("person_id")?.let { !it.isJsonNull } ?: false
        if (!linked && com.vertex.siren.signin.Session.name.value != null) {
            com.vertex.siren.signin.Session.clear(this)
        }
        val nm = getSystemService(NotificationManager::class.java)
        val body = JsonObject().apply {
            addProperty("last_seen_at", Instant.now().toString())
            addProperty("app_version", BuildConfig.VERSION_NAME)
            addProperty("platform", "android ${Build.VERSION.RELEASE}")
            addProperty("dnd_override_granted", nm.isNotificationPolicyAccessGranted)
        }
        rest("PATCH", "/items/" + company.table("devices") + "/$id", body.toString())
    }

    /** No message (not even Directus's 30 s ping) for 90 s means the link is dead: reconnect. */
    private suspend fun watchdog() {
        while (scope.isActive) {
            delay(15_000)
            if (AckQueue.all(this).isNotEmpty() && !sendingAcks.isLocked) scope.launch { flushAcks() }
            // Also while connecting: a server that accepts but never answers must not hold us forever.
            if (socket != null && System.currentTimeMillis() - lastMessageAt > 90_000) {
                socket?.cancel()
                scheduleReconnect("no answer")
            }
        }
    }

    private class Reply(val code: Int, val body: String) { val ok get() = code in 200..299 }

    /** The reply's text, or null if it didn't work. */
    private suspend fun rest(method: String, path: String, json: String?): String? = send(method, path, json).takeIf { it.ok }?.body

    /** code 0 = no answer. */
    private suspend fun send(method: String, path: String, json: String?): Reply = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(BuildConfig.DIRECTUS_URL.trimEnd('/') + path)
                .header("Authorization", "Bearer " + BuildConfig.DIRECTUS_TOKEN)
                .method(method, json?.toRequestBody("application/json".toMediaType()))
                .build()
            restHttp.newCall(req).execute().use { r -> Reply(r.code, r.body?.string() ?: "") }
        } catch (e: Exception) {
            Log.w(TAG, "$method ${path.substringBefore('?')} failed: ${e.javaClass.simpleName}")
            Reply(0, "")
        }
    }

    private fun registerNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    // Moved to another network: the old connection is dead even if it doesn't know yet.
                    val moved = this@SirenService.network.let { it != null && it != network }
                    this@SirenService.network = network
                    if (LiveStatus.configured() && (moved || LiveStatus.state.value !is LiveStatus.State.Connected)) reconnectNow()
                }
            }
        }
        cm.registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    // ---- the always-on notification ------------------------------------------------------

    private fun goForeground() {
        val n = statusNotification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        else startForeground(NOTIFICATION_ID, n)
    }

    private fun statusNotification(): Notification {
        val (title, text) = when (val s = LiveStatus.state.value) {
            is LiveStatus.State.Connected -> "Siren is on" to "Listening for alerts"
            is LiveStatus.State.Offline -> "Siren is offline" to "Can't reach the alert server since ${Format.clock(s.since)}. Alerts may be missed."
            LiveStatus.State.Connecting -> "Siren is connecting" to "Reaching the alert server…"
            LiveStatus.State.NotSetUp -> "Siren is not set up" to "This build has no alert server."
        }
        val open = PendingIntent.getActivity(this, 40, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, STATUS_CHANNEL)
            .setSmallIcon(R.drawable.ic_octagon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    override fun onDestroy() {
        netCallback?.let { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it) }
        socket?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SirenLive"
        const val NOTIFICATION_ID = 5
        const val STATUS_CHANNEL = "status_v1"
        const val ACTION_RECONNECT = "com.vertex.siren.RECONNECT"
        private const val CHECK_IN_MS = 5 * 60_000L

        /** 2 s, 4 s, 8 s … capped at 60 s. Pure; unit-tested. */
        fun backoffMs(attempt: Int): Long = (2_000L shl attempt.coerceIn(0, 5)).coerceAtMost(60_000L)

        fun ensureChannel(ctx: Context) {
            ctx.getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(STATUS_CHANNEL, "Connection status", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Shows whether Siren is connected to the alert server. Silent."
                    setSound(null, null)
                    setShowBadge(false)
                }
            )
        }

        fun start(ctx: Context, reconnect: Boolean = false) {
            val i = Intent(ctx, SirenService::class.java)
            if (reconnect) i.action = ACTION_RECONNECT
            try { ContextCompat.startForegroundService(ctx, i) } catch (e: IllegalStateException) {
                Log.w(TAG, "could not start the connection service", e)
            }
        }
    }
}

/** Start the connection after a restart, without opening the app (systemExempted is allowed at boot). */
class BootReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            SirenService.start(ctx)
        }
    }
}
