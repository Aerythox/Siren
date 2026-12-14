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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The one ringing CRITICAL alarm, shared by the service, the alarm screen and the notification
 * actions. Step 1 keeps it in memory; step 2 sends Acknowledge to the server (queued if offline).
 */
object AlarmController {
    /** Why the alarm stopped: acknowledged on this phone, on someone else's, or the reading recovered. */
    enum class End { ACK_HERE, ACK_ELSEWHERE, CLEARED }

    data class Ringing(
        val alert: Alert,
        val acknowledgedAt: Long? = null,
        val silencedUntil: Long? = null,
        val end: End? = null,
    ) {
        val isAcknowledged get() = acknowledgedAt != null
        fun isSilenced(now: Long) = silencedUntil != null && now < silencedUntil
    }

    const val SILENCE_MS = 2 * 60_000L
    private const val TAG = "SirenAlarm"
    private const val FALLBACK_NOTIFICATION_ID = 2

    private val _state = MutableStateFlow<Ringing?>(null)
    val state: StateFlow<Ringing?> = _state

    /** Start ringing. Falls back to a one-shot alarm notification if the service can't start. */
    fun start(ctx: Context, alert: Alert) {
        _state.value = Ringing(alert)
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

    fun acknowledge(now: Long = System.currentTimeMillis()) {
        val cur = _state.value ?: return
        if (cur.isAcknowledged) return
        _state.value = cur.copy(acknowledgedAt = now, silencedUntil = null, end = End.ACK_HERE)
    }

    /** The server says this alert was acknowledged elsewhere or cleared: stop ringing here too. */
    fun stopRemote(alertId: String, cleared: Boolean, now: Long = System.currentTimeMillis()) {
        val cur = _state.value ?: return
        if (cur.alert.id != alertId || cur.isAcknowledged) return
        _state.value = cur.copy(acknowledgedAt = now, silencedUntil = null, end = if (cleared) End.CLEARED else End.ACK_ELSEWHERE)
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
                NotificationManagerCompat.from(ctx).notify(FALLBACK_NOTIFICATION_ID, n)
            } catch (e: SecurityException) {
                Log.w(TAG, "Notifications not allowed", e)
            }
        }
    }

    fun openAlarmScreen(ctx: Context) {
        ctx.startActivity(Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
