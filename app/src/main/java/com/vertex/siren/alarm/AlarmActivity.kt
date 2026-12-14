package com.vertex.siren.alarm

import android.app.KeyguardManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.vertex.siren.ui.AlarmScreen

/** Full-screen CRITICAL alarm. Shows over the lock screen; Acknowledge works without unlocking. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        setContent {
            val ringing by AlarmController.state.collectAsState()
            LaunchedEffect(ringing == null) { if (ringing == null) finish() }
            ringing?.let { r ->
                AlarmScreen(
                    ringing = r,
                    onAcknowledge = { AlarmController.acknowledge() },
                    onSilence = { AlarmController.silence() },
                    onUnlock = { requestUnlock() },
                    onClose = { AlarmController.dismiss(); finish() },
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun requestUnlock() {
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
    }

    /** Volume keys silence for 2 min (never acknowledge). */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val r = AlarmController.state.value
            if (r != null && !r.isAcknowledged) {
                AlarmController.silence()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
