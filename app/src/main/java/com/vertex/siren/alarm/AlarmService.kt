package com.vertex.siren.alarm

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.vertex.siren.R
import com.vertex.siren.model.Format
import com.vertex.siren.model.TestAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Rings a CRITICAL alarm: foreground service (type systemExempted on Android 14+), looping sound
 * on the alarm stream, repeating vibration, partial wake lock, and an ongoing CATEGORY_ALARM
 * notification with a full-screen intent. Stops on Acknowledge; pauses for "Silence 2 min".
 */
class AlarmService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ringing = AlarmController.state.value
            ?: TestAlerts.byId(intent?.getStringExtra(EXTRA_ALERT_ID))?.let { AlarmController.restore(it) }

        // Always go foreground first: a service started with startForegroundService must do so.
        goForeground(buildNotification())
        if (ringing == null || ringing.isAcknowledged) {
            stopAll()
            return START_NOT_STICKY
        }
        if (watching == null) {
            acquireWakeLock()
            startSound()
            watching = scope.launch { watchState() }
        }
        return START_REDELIVER_INTENT
    }

    private suspend fun watchState() {
        var wasSilenced = false
        var lastNotified = 0L
        var shown: List<String>? = null
        while (scope.isActive) {
            val now = System.currentTimeMillis()
            val st = AlarmController.state.value
            if (st == null || st.isAcknowledged) {
                stopAll()
                return
            }
            val silenced = st.isSilenced(now)
            if (silenced && !wasSilenced) stopSound()
            if (!silenced && wasSilenced) startSound()
            wasSilenced = silenced
            // Refresh the notification now and then (countdown), and at once when the alarm or the line behind it changes.
            val inLine = listOf(st.alert.id) + AlarmController.waiting.value.map { it.id }
            if (now - lastNotified > 15_000 || shown != inLine) {
                shown = inLine
                wakeLock?.acquire(WAKE_MS) // renewed, so a long alarm never goes quiet
                goForeground(buildNotification())
                lastNotified = now
            }
            delay(500)
        }
    }

    private fun goForeground(n: Notification) {
        // Android 14+ needs the type; older versions take it from the manifest.
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun buildNotification(): Notification {
        val now = System.currentTimeMillis()
        val st = AlarmController.state.value
        val b = NotificationCompat.Builder(this, Channels.criticalRing(this))
            .setSmallIcon(R.drawable.ic_octagon)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setColor(0xFFB91C1C.toInt())
            .setColorized(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (st == null) return b.setContentTitle("Siren").setContentText("Stopping…").build()

        val a = st.alert
        val screen = alarmScreenIntent(this)
        val details = Format.alarmDetails(a, AlarmController.waiting.value, now)
        return b
            .setSubText("CRITICAL")
            .setContentTitle(a.title)
            .setContentText(Format.summary(a, now))
            .setStyle(NotificationCompat.BigTextStyle().bigText(details))
            .setWhen(a.startedAt)
            .setShowWhen(true)
            .setFullScreenIntent(screen, true)
            .setContentIntent(screen)
            .addAction(0, "Acknowledge", ActionReceiver.pending(this, ActionReceiver.ACTION_ACK, a.id))
            .addAction(0, "Open", screen)
            .build()
    }

    private fun startSound() {
        stopSound()
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        player = try {
            MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(this@AlarmService, Channels.rawUri(this@AlarmService, R.raw.siren_critical))
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Siren tone failed; using the phone's alarm sound", e)
            try {
                MediaPlayer().apply {
                    setAudioAttributes(attrs)
                    setDataSource(this@AlarmService, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))
                    isLooping = true
                    prepare()
                    start()
                }
            } catch (e2: Exception) {
                Log.e(TAG, "No alarm sound available", e2)
                null
            }
        }
        startVibration(attrs)
    }

    @Suppress("DEPRECATION")
    private fun startVibration(attrs: AudioAttributes) {
        val v = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        vibrator = v
        v?.vibrate(VibrationEffect.createWaveform(Channels.CRITICAL_VIBRATION, 0), attrs)
    }

    private fun stopSound() {
        player?.run { try { stop() } catch (_: IllegalStateException) {}; release() }
        player = null
        vibrator?.cancel()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Siren:alarm").apply {
            setReferenceCounted(false)
            acquire(WAKE_MS)
        }
    }

    private fun stopAll() {
        stopSound()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        watching = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopSound()
        wakeLock?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SirenAlarm"
        const val NOTIFICATION_ID = 1
        private const val WAKE_MS = 30 * 60_000L
        const val EXTRA_ALERT_ID = "alert_id"

        fun startIntent(ctx: Context, alertId: String) =
            Intent(ctx, AlarmService::class.java).putExtra(EXTRA_ALERT_ID, alertId)

        fun alarmScreenIntent(ctx: Context): PendingIntent = PendingIntent.getActivity(
            ctx, 10,
            Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
