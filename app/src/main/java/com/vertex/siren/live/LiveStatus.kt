package com.vertex.siren.live

import android.content.Context
import com.vertex.siren.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Connection state shared by the service, Home and Setup. */
object LiveStatus {
    sealed class State {
        object NotSetUp : State()                       // this build has no alert-server file
        object Connecting : State()
        data class Connected(val since: Long) : State()
        data class Offline(val since: Long, val reason: String) : State()
    }

    private val _state = MutableStateFlow<State>(if (configured()) State.Connecting else State.NotSetUp)
    val state: StateFlow<State> = _state

    fun configured() = BuildConfig.DIRECTUS_URL.isNotBlank() && BuildConfig.DIRECTUS_TOKEN.isNotBlank()

    fun set(s: State) {
        // Keep the first "offline since" time across retries.
        val cur = _state.value
        _state.value = if (s is State.Offline && cur is State.Offline) cur.copy(reason = s.reason) else s
    }
}

/**
 * Acknowledgements made on this phone. `pending` = not yet accepted by the server (retried on every
 * connect); `done` = every alert acknowledged here (last 200), so a catch-up never re-rings it.
 */
object AckQueue {
    private const val PREFS = "siren_acks"
    private const val PENDING = "pending"
    private const val DONE = "done"           // up to 0.3: a set without order, read once
    private const val DONE_LIST = "done_list" // in order, so only the oldest are dropped

    fun add(ctx: Context, alertId: String) {
        edit(ctx, PENDING) { it + alertId }
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString(DONE_LIST, ((ackedHere(ctx) - alertId) + alertId).toList().takeLast(200).joinToString(",")).apply()
    }
    fun remove(ctx: Context, alertId: String) = edit(ctx, PENDING) { it - alertId }
    fun all(ctx: Context): Set<String> = read(ctx, PENDING)
    fun ackedHere(ctx: Context): Set<String> {
        val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(DONE_LIST, null)
        return saved?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: read(ctx, DONE)
    }

    private fun read(ctx: Context, key: String): Set<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(key, emptySet())!!.toSet()

    private fun edit(ctx: Context, key: String, f: (Set<String>) -> Set<String>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putStringSet(key, f(read(ctx, key))).apply()
    }
}

/** Delivery ids already acted on, so a reconnect's catch-up never rings twice. Keeps the last 200. */
object Handled {
    private const val PREFS = "siren_handled"
    private const val KEY = "ids"

    fun all(ctx: Context): Set<String> =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "")!!.split(',').filter { it.isNotEmpty() }.toSet()

    fun add(ctx: Context, ids: Collection<String>) {
        val list = (ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "")!!.split(',').filter { it.isNotEmpty() } + ids)
            .asReversed().distinct().take(200).asReversed() // newest last
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, list.joinToString(",")).apply()
    }
}
