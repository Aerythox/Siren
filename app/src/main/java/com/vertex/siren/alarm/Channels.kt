package com.vertex.siren.alarm

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import com.vertex.siren.R

/**
 * Notification channels. A channel's sound and DND bypass are fixed once it exists, so the
 * critical channels come in two variants (with and without Do Not Disturb access) and we switch
 * ids when the user grants access, instead of trying to update a channel.
 *
 * - critical ring: silent channel for the foreground service's notification; the service owns
 *   the looping alarm sound, so the channel must not add a second sound.
 * - critical fallback: alarm-stream sound, used only if the foreground service can't start.
 * - amber: soft tone, normal notification sound, respects Do Not Disturb, no full screen.
 */
object Channels {
    const val AMBER = "amber_v1"
    private const val RING_DND = "critical_ring_dnd_v1"
    private const val RING_PLAIN = "critical_ring_v1"
    private const val FALLBACK_DND = "critical_fallback_dnd_v1"
    private const val FALLBACK_PLAIN = "critical_fallback_v1"

    val CRITICAL_VIBRATION = longArrayOf(0, 800, 400, 800, 400, 800, 1200)
    val AMBER_VIBRATION = longArrayOf(0, 150, 120, 150)

    /** Which ids to use for a given DND access state. Pure, so it's unit-tested. */
    fun ids(hasDndAccess: Boolean): Pair<String, String> =
        if (hasDndAccess) RING_DND to FALLBACK_DND else RING_PLAIN to FALLBACK_PLAIN

    fun criticalRing(ctx: Context): String = ids(hasDnd(ctx)).first
    fun criticalFallback(ctx: Context): String = ids(hasDnd(ctx)).second

    private fun hasDnd(ctx: Context) = nm(ctx).isNotificationPolicyAccessGranted
    private fun nm(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)

    fun rawUri(ctx: Context, res: Int): Uri =
        Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${ctx.packageName}/$res")

    /** Create the channels for the current DND state and delete the other variant. Safe to call often. */
    fun ensure(ctx: Context) {
        val nm = nm(ctx)
        val dnd = nm.isNotificationPolicyAccessGranted
        val (ring, fallback) = ids(dnd)
        val (oldRing, oldFallback) = ids(!dnd)
        nm.deleteNotificationChannel(oldRing)
        nm.deleteNotificationChannel(oldFallback)

        val alarmAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        nm.createNotificationChannel(
            NotificationChannel(ring, "Critical alarms", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Rings through silent mode and Do Not Disturb until you acknowledge."
                setSound(null, null)          // the alarm service plays the looping sound
                enableVibration(false)        // ...and the repeating vibration
                setBypassDnd(dnd)             // only sticks when created with DND access
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(fallback, "Critical alarms (backup)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Used if the alarm can't start. Plays the alarm sound once."
                setSound(rawUri(ctx, R.raw.siren_critical), alarmAttrs)
                enableVibration(true)
                vibrationPattern = CRITICAL_VIBRATION
                setBypassDnd(dnd)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(AMBER, "Warnings (amber)", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Soft tone. Respects Do Not Disturb. Never rings like an alarm."
                setSound(
                    rawUri(ctx, R.raw.siren_amber),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                enableVibration(true)
                vibrationPattern = AMBER_VIBRATION
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
        )
    }
}
