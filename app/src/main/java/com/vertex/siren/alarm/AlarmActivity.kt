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
import android.content.Intent
import com.vertex.siren.rooms.RoomsApi
import com.vertex.siren.ui.AlarmScreen
import com.vertex.siren.ui.EXTRA_BUTTON
import com.vertex.siren.ui.MainActivity

/** Full-screen CRITICAL alarm. Shows over the lock screen; Acknowledge works without unlocking. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        setContent {
            val ringing by AlarmController.state.collectAsState()
            val waiting by AlarmController.waiting.collectAsState()
            LaunchedEffect(ringing == null) { if (ringing == null) finish() }
            val rooms by RoomsApi.state.collectAsState()
            LaunchedEffect(Unit) { RoomsApi.refresh() } // so a button alarm can link to its card
            ringing?.let { r ->
                val buttonKey = r.alert.sourceRef.takeIf { rooms?.roomForButton(it) != null }
                AlarmScreen(
                    ringing = r,
                    waiting = waiting,
                    onAcknowledge = { AlarmController.acknowledge(alertId = r.alert.id) },
                    onSilence = { AlarmController.silence() },
                    onUnlock = { requestUnlock() },
                    onClose = { AlarmController.dismiss(); finish() },
                    onButtonDetails = buttonKey?.let { k -> { openButton(k) } },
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

    /** View only: the phone still responds here, on the alarm screen. */
    private fun openButton(key: String) {
        requestUnlock()
        startActivity(Intent(this, MainActivity::class.java).putExtra(EXTRA_BUTTON, key).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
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
