package com.vertex.siren.signin

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Who is signed in on this phone (card sign-in). The server keeps the real link
 * (devices.person_id); this is the phone's copy, for the screen. Never stores the card number.
 */
object Session {
    private const val PREFS = "siren_session"
    private val _name = MutableStateFlow<String?>(null)
    /** The signed-in person's name, or null when signed out. */
    val name: StateFlow<String?> = _name

    fun load(ctx: Context) {
        _name.value = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("name", null)
    }

    fun set(ctx: Context, name: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("name", name).apply()
        _name.value = name
    }

    fun clear(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("name").apply()
        _name.value = null
    }
}
