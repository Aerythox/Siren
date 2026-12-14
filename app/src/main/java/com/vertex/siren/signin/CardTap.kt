package com.vertex.siren.signin

import android.app.Activity
import android.content.Context
import android.nfc.NfcAdapter

/** Reads a tapped ID card's chip id (same reader flags as Harbour). */
object CardTap {
    enum class State { READY, OFF, NONE }

    fun state(ctx: Context): State {
        val a = NfcAdapter.getDefaultAdapter(ctx) ?: return State.NONE
        return if (a.isEnabled) State.READY else State.OFF
    }

    /** Call from onResume while the sign-in screen shows. [onTap] runs on a binder thread. */
    fun start(activity: Activity, onTap: (String) -> Unit) {
        val a = NfcAdapter.getDefaultAdapter(activity)?.takeIf { it.isEnabled } ?: return
        a.enableReaderMode(
            activity,
            { tag -> onTap(tag.id.joinToString("") { "%02X".format(it) }) },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_NFC_F or
                NfcAdapter.FLAG_READER_NFC_V or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,
            null,
        )
    }

    fun stop(activity: Activity) {
        runCatching { NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity) }
    }
}
