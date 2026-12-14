package com.vertex.siren.signin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vertex.siren.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Card sign-in against the Siren server (POST /auth/card, /auth/signout). The phone proves which
 * phone it is with its own token; the server checks the card against the access system.
 */
object SignInApi {
    sealed class Result {
        data class Ok(val name: String) : Result()
        object NotAllowed : Result()
        data class Locked(val retryAfterSec: Int) : Result()
        object BadCard : Result()
        object Unreachable : Result()
        object NotSetUp : Result()
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()

    fun configured() = BuildConfig.SIREN_SERVER_URL.isNotBlank() && BuildConfig.DIRECTUS_TOKEN.isNotBlank()

    /** A tap sends the card's chip id; typing sends the number. */
    suspend fun signIn(uidHex: String? = null, number: String? = null): Result {
        if (!configured()) return Result.NotSetUp
        val body = JsonObject().apply {
            if (uidHex != null) addProperty("uid", uidHex) else addProperty("number", number?.trim().orEmpty())
        }
        val (code, text) = post("/auth/card", body.toString()) ?: return Result.Unreachable
        return parse(code, text)
    }

    /** True when the server unlinked this phone. */
    suspend fun signOut(): Boolean {
        if (!configured()) return false
        val r = post("/auth/signout", "{}") ?: return false
        return r.first == 200
    }

    /** Pure; unit-tested. */
    fun parse(code: Int, text: String?): Result {
        val o = runCatching { JsonParser.parseString(text ?: "").asJsonObject }.getOrNull()
        return when (code) {
            200 -> o?.getAsJsonObject("person")?.get("name")?.takeIf { it.isJsonPrimitive }?.asString
                ?.let { Result.Ok(it) } ?: Result.Unreachable
            403 -> Result.NotAllowed
            429 -> Result.Locked(o?.get("retryAfterSec")?.takeIf { it.isJsonPrimitive }?.asInt ?: 900)
            400 -> Result.BadCard
            401, 503 -> Result.NotSetUp
            else -> Result.Unreachable
        }
    }

    private suspend fun post(path: String, json: String): Pair<Int, String?>? = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(BuildConfig.SIREN_SERVER_URL.trimEnd('/') + path)
                .header("Authorization", "Bearer " + BuildConfig.DIRECTUS_TOKEN)
                .post(json.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { it.code to it.body?.string() }
        } catch (e: Exception) {
            null
        }
    }
}
