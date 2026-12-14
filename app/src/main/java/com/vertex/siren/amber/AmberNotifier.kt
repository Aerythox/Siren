package com.vertex.siren.amber

import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.vertex.siren.R
import com.vertex.siren.alarm.ActionReceiver
import com.vertex.siren.alarm.Channels
import com.vertex.siren.model.Alert
import com.vertex.siren.model.Format
import com.vertex.siren.ui.MainActivity

/** AMBER: a normal high-priority notification. No full screen, no alarm stream, no DND bypass, never a call. */
object AmberNotifier {
    const val NOTIFICATION_ID = 3

    fun post(ctx: Context, alert: Alert) {
        val lines = listOfNotNull(
            "${Format.reading(alert.value, alert.unit)}, limit ${Format.reading(alert.limit, alert.unit)} · check soon",
            alert.criticalAbove?.let { "Becomes CRITICAL above ${Format.reading(it, alert.unit)}" },
        )
        val open = PendingIntent.getActivity(
            ctx, 30, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, Channels.AMBER)
            .setSmallIcon(R.drawable.ic_triangle)
            .setSubText("AMBER")
            .setContentTitle(alert.title)
            .setContentText(lines.first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setColor(0xFFF59E0B.toInt())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(0, "I'll check", ActionReceiver.pending(ctx, ActionReceiver.ACTION_AMBER_CHECK))
            .addAction(0, "Open", open)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(NOTIFICATION_ID, n)
        } catch (e: SecurityException) {
            Log.w("SirenAmber", "Notifications not allowed", e)
        }
    }
}
