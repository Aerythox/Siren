package com.vertex.siren.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import com.vertex.siren.amber.AmberNotifier
import com.vertex.siren.model.TestAlerts
import com.vertex.siren.ui.MainActivity

/**
 * Fires a test alert after a short delay, so the tester can lock the phone and turn on
 * Do Not Disturb first. Uses setAlarmClock: exact in Doze, and it allows starting the
 * foreground service from the background.
 */
class TestAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getStringExtra(EXTRA_LEVEL)) {
            LEVEL_AMBER -> AmberNotifier.post(ctx, TestAlerts.amber())
            else -> AlarmController.start(ctx, TestAlerts.critical())
        }
    }

    companion object {
        const val EXTRA_LEVEL = "level"
        const val LEVEL_CRITICAL = "CRITICAL"
        const val LEVEL_AMBER = "AMBER"
        const val DELAY_MS = 15_000L

        private fun pending(ctx: Context, level: String) = PendingIntent.getBroadcast(
            ctx, if (level == LEVEL_AMBER) 21 else 20,
            Intent(ctx, TestAlarmReceiver::class.java).putExtra(EXTRA_LEVEL, level),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        /** Schedules a test alert [DELAY_MS] from now. Returns the time it will fire. */
        fun schedule(ctx: Context, level: String): Long {
            val at = System.currentTimeMillis() + DELAY_MS
            val am = ctx.getSystemService(AlarmManager::class.java)
            val op = pending(ctx, level)
            if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, op) // inexact fallback
            } else {
                val show = PendingIntent.getActivity(
                    ctx, 22, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), op)
            }
            return at
        }

        fun cancel(ctx: Context, level: String) {
            ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx, level))
        }
    }
}

/** Notification buttons: Acknowledge (CRITICAL heads-up) and "I'll check" (AMBER). */
class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_ACK -> AlarmController.acknowledge(alertId = intent.data?.schemeSpecificPart)
            ACTION_AMBER_CHECK -> NotificationManagerCompat.from(ctx).cancel(intent.data?.schemeSpecificPart, AmberNotifier.NOTIFICATION_ID)
        }
    }

    companion object {
        const val ACTION_ACK = "com.vertex.siren.ACK"
        const val ACTION_AMBER_CHECK = "com.vertex.siren.AMBER_CHECK"

        /** The alert id is in the data, so each alert's button is its own and can't act on another alert. */
        fun pending(ctx: Context, action: String, alertId: String): PendingIntent = PendingIntent.getBroadcast(
            ctx, action.hashCode(),
            Intent(ctx, ActionReceiver::class.java).setAction(action).setData(Uri.fromParts("siren", alertId, null)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
