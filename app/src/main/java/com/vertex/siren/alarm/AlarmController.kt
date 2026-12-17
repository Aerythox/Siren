package com.vertex.siren.alarm

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.vertex.siren.R
import com.vertex.siren.model.Alert
import com.vertex.siren.model.Format
import com.vertex.siren.model.TestAlerts
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The ringing CRITICAL alarm, shared by the service, the alarm screen and the notification actions.
 * One is shown at a time. Another that arrives meanwhile waits in line and rings as soon as this one is
 * acknowledged or ended, so no room's alarm ever disappears. Main thread only.
 */
object AlarmController {
    /** Why the alarm stopped: acknowledged on this phone, on someone else's, or the reading recovered. */
    enum class End { ACK_HERE, ACK_ELSEWHERE, CLEARED }

    data class Ringing(
        val alert: Alert,
        val acknowledgedAt: Long? = null,
        val silencedUntil: Long? = null,
        val end: End? = null,
        /** The alarm that was on screen just before this one, when this one was waiting in line. */
        val previous: Ringing? = null,
    ) {
        val isAcknowledged get() = acknowledgedAt != null
        fun isSilenced(now: Long) = silencedUntil != null && now < silencedUntil
    }

    const val SILENCE_MS = 2 * 60_000L
    private const val TAG = "SirenAlarm"
    const val FALLBACK_NOTIFICATION_ID = 2

    private val _state = MutableStateFlow<Ringing?>(null)
    val state: StateFlow<Ringing?> = _state

    private val _waiting = MutableStateFlow<List<Alert>>(emptyList())
    /** Alarms behind the one on screen, oldest first. */
    val waiting: StateFlow<List<Alert>> = _waiting

    /** Alert ids acknowledged on this phone, in order. Read by the connection service; none is ever skipped. */
    val acks = Channel<String>(Channel.UNLIMITED)
    private val ackedIds = mutableSetOf<String>()

    /** Everything that still needs an answer on this phone. */
    fun openIds(): Set<String> =
        (listOfNotNull(_state.value?.takeIf { !it.isAcknowledged }?.alert) + _waiting.value).map { it.id }.toSet()

    /** Acknowledged here since the app started (AckQueue keeps the saved list). */
    fun ackedNow(): Set<String> = ackedIds.toSet()

    private fun isTest(a: Alert) = TestAlerts.isTest(a.id)

    /** Puts an alarm on screen or in line. False: nothing to ring (already ringing, or a test during a real alarm). Pure. */
    fun offer(alert: Alert): Boolean {
        val cur = _state.value
        when {
            cur == null || cur.isAcknowledged -> _state.value = Ringing(alert)
            alert.id in openIds() -> return false
            isTest(cur.alert) -> _state.value = Ringing(alert)      // a real alarm replaces a test
            isTest(alert) -> return false                           // a test never gets in a real one's way
            else -> {
                _waiting.value = _waiting.value + alert
                _state.value = cur.copy(silencedUntil = null)       // a new emergency is never silent
            }
        }
        return true
    }

    /** Start ringing. Falls back to a one-shot alarm notification if the service can't start. */
    fun start(ctx: Context, alert: Alert) {
        if (!offer(alert)) return
        try {
            ContextCompat.startForegroundService(ctx, AlarmService.startIntent(ctx, alert.id))
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (API 31+) extends IllegalStateException.
            Log.w(TAG, "Alarm service could not start; posting fallback notification", e)
            postFallback(ctx, alert)
        }
    }

    /** Called by the service if it was restarted with no state in memory. */
    fun restore(alert: Alert): Ringing = Ringing(alert).also { _state.value = it }

    /** [alertId]: the alarm the person saw when they acknowledged; an old screen or notification can't answer a newer one. */
    fun acknowledge(now: Long = System.currentTimeMillis(), alertId: String? = null) {
        val cur = _state.value ?: return
        if (cur.isAcknowledged || (alertId != null && alertId != cur.alert.id)) return
        if (!isTest(cur.alert)) { ackedIds += cur.alert.id; acks.trySend(cur.alert.id) }
        finish(cur.copy(acknowledgedAt = now, silencedUntil = null, end = End.ACK_HERE))
    }

    /** Ends the current alarm: the next in line rings at once, otherwise the screen shows how it ended. */
    private fun finish(ended: Ringing) {
        val next = _waiting.value.firstOrNull()
        _waiting.value = _waiting.value.drop(1)
        _state.value = if (next != null) Ringing(next, previous = ended.copy(previous = null)) else ended
    }

    /** The server says this alert was acknowledged elsewhere or cleared: stop ringing here too. */
    fun stopRemote(alertId: String, cleared: Boolean, now: Long = System.currentTimeMillis()) {
        _waiting.value = _waiting.value.filter { it.id != alertId }
        val cur = _state.value ?: return
        if (cur.alert.id != alertId || cur.isAcknowledged) return
        finish(cur.copy(acknowledgedAt = now, silencedUntil = null, end = if (cleared) End.CLEARED else End.ACK_ELSEWHERE))
    }

    fun silence(now: Long = System.currentTimeMillis()) {
        val cur = _state.value ?: return
        if (cur.isAcknowledged) return
        _state.value = cur.copy(silencedUntil = now + SILENCE_MS)
    }

    /** The alarm screen was closed after acknowledging. */
    fun dismiss() {
        if (_state.value?.isAcknowledged == true) _state.value = null
    }

    private fun postFallback(ctx: Context, alert: Alert) {
        val now = System.currentTimeMillis()
        val pi = AlarmService.alarmScreenIntent(ctx)
        val n = NotificationCompat.Builder(ctx, Channels.criticalFallback(ctx))
            .setSmallIcon(R.drawable.ic_octagon)
            .setContentTitle("CRITICAL · ${alert.title}")
            .setContentText(Format.summary(alert, now))
            .setStyle(NotificationCompat.BigTextStyle().bigText(Format.alarmDetails(alert, emptyList(), now)))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(0xFFB91C1C.toInt())
            .setFullScreenIntent(pi, true)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT < 33 || NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            try {
                NotificationManagerCompat.from(ctx).notify(alert.id, FALLBACK_NOTIFICATION_ID, n)
            } catch (e: SecurityException) {
                Log.w(TAG, "Notifications not allowed", e)
            }
        }
    }

    fun openAlarmScreen(ctx: Context) {
        ctx.startActivity(Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
