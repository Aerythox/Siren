package com.vertex.siren.setup

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import com.vertex.siren.live.LiveStatus
import com.vertex.siren.model.Company
import com.vertex.siren.model.Format
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** The setup checklist: what Siren needs to ring through silent mode and Do Not Disturb. */
enum class StepId { SERVER, NOTIFICATIONS, FULL_SCREEN, DND, BATTERY, BRAND }

data class SetupStep(
    val id: StepId,
    val title: String,
    val detail: String,
    val done: Boolean,
    val actionLabel: String = "Allow",
)

/** Phone brands known to stop idle apps, with the steps to show (from dontkillmyapp.com). */
data class BrandHelp(val name: String, val steps: String)

object SetupChecks {
    private const val PREFS = "siren_setup"
    private const val KEY_BRAND_DONE = "brand_done"

    /** Pure: steps still to do. Unit-tested. */
    fun stepsLeft(steps: List<SetupStep>): Int = steps.count { !it.done }

    /** Pure: brand help for a manufacturer string, or null if the brand isn't known to kill apps. */
    private fun pretty(m: String) = m.trim().lowercase().replaceFirstChar { it.uppercase() }

    fun brandHelp(manufacturer: String): BrandHelp? = when (manufacturer.lowercase().trim()) {
        "xiaomi", "redmi", "poco" -> BrandHelp("Xiaomi", "Settings › Apps › Siren: turn on Autostart, and set Battery saver to \"No restrictions\". Also lock Siren in Recents (long-press its card).")
        "oppo", "realme", "oneplus" -> BrandHelp(pretty(manufacturer), "Settings › Apps › Siren › Battery: allow background activity and auto launch.")
        "vivo", "iqoo" -> BrandHelp("Vivo", "Settings › Battery › Background power: allow Siren. i Manager › App manager › Autostart: turn on Siren.")
        "samsung" -> BrandHelp("Samsung", "Settings › Battery › Background usage limits › Never sleeping apps: add Siren.")
        "huawei", "honor" -> BrandHelp(pretty(manufacturer), "Settings › Battery › App launch › Siren: Manage manually, turn on all three switches.")
        "infinix", "tecno", "itel" -> BrandHelp(pretty(manufacturer), "Phone Master › App management › Autostart: turn on Siren. Settings › Battery: no restrictions for Siren. Then send a test alert to confirm.")
        else -> null
    }

    /** Pure: the "Alert server" row for a connection state. */
    fun serverStep(s: LiveStatus.State): SetupStep = when (s) {
        is LiveStatus.State.Connected -> SetupStep(StepId.SERVER, "Alert server", "Connected. Siren rings only while connected", true)
        is LiveStatus.State.Offline -> SetupStep(StepId.SERVER, "Alert server", "Not connected since ${Format.clock(s.since)}. Join ${Company.current.networkHint}", false, "Try again")
        LiveStatus.State.Connecting -> SetupStep(StepId.SERVER, "Alert server", "Connecting…", false, "")
        LiveStatus.State.NotSetUp -> SetupStep(StepId.SERVER, "Alert server", "This build has no alert server (test alerts only)", false, "")
    }

    fun read(ctx: Context): List<SetupStep> {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val pm = ctx.getSystemService(PowerManager::class.java)
        val notifications = NotificationManagerCompat.from(ctx).areNotificationsEnabled()
        val fullScreen = if (Build.VERSION.SDK_INT >= 34) nm.canUseFullScreenIntent() else true
        val dnd = nm.isNotificationPolicyAccessGranted
        val battery = pm.isIgnoringBatteryOptimizations(ctx.packageName)
        val steps = mutableListOf(
            serverStep(LiveStatus.state.value),
            SetupStep(StepId.NOTIFICATIONS, "Notifications", if (notifications) "Allowed" else "Needed for every alert", notifications),
            SetupStep(StepId.FULL_SCREEN, "Full-screen alarms", if (fullScreen) "Shows over the lock screen" else "Needed to show over the lock screen", fullScreen),
            SetupStep(StepId.DND, "Ring through Do Not Disturb", if (dnd) "Allowed" else "Needed for critical alerts", dnd),
            SetupStep(StepId.BATTERY, "Keep Siren awake", if (battery) "Keeps the alert connection open" else "Turn off battery saving for Siren. Keeps the alert connection open", battery),
        )
        brandHelp(Build.MANUFACTURER)?.let { help ->
            val done = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BRAND_DONE, false)
            steps += SetupStep(StepId.BRAND, "${help.name}: Autostart", if (done) "Marked as done" else "Your phone stops apps it thinks are idle", done, "Show me")
        }
        return steps
    }

    /** Home's "This phone may miss alerts" card: the cause of the first unfinished step, in plain words. Pure. */
    fun causeText(id: StepId): String = when (id) {
        StepId.SERVER -> "Not connected to the alert server. Siren only rings while connected. Join ${Company.current.networkHint}."
        StepId.NOTIFICATIONS -> "Notifications for Siren are off, so no alert can reach you."
        StepId.FULL_SCREEN -> "Siren can no longer show alarms over the lock screen. A phone update may have turned it off."
        StepId.DND -> "Siren can no longer ring through Do Not Disturb. A phone update may have turned it off."
        StepId.BATTERY -> "Battery saving is on for Siren, so the phone may stop it. A phone update may have turned it on."
        StepId.BRAND -> "Your phone may stop Siren when it thinks it's idle."
    }

    fun markBrandDone(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BRAND_DONE, true).apply()
    }

    fun alarmVolumeIsZero(ctx: Context): Boolean =
        ctx.getSystemService(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) == 0

    /** The settings screen for a step (notifications on 33+ are asked for in MainActivity instead). */
    fun settingsIntent(ctx: Context, id: StepId): Intent? {
        val pkg = Uri.parse("package:${ctx.packageName}")
        return when (id) {
            StepId.SERVER -> null
            StepId.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            StepId.FULL_SCREEN -> if (Build.VERSION.SDK_INT >= 34)
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, pkg) else null
            StepId.DND -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            StepId.BATTERY -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)
            StepId.BRAND -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        }
    }
}
