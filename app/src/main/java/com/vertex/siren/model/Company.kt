package com.vertex.siren.model

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.vertex.siren.BuildConfig

/**
 * This company's settings (siren-company.json, baked in at build; see app/build.gradle.kts).
 * Everything company-specific lives here, never in code: name, table prefix, source label,
 * network hint. No keys or addresses (those are in the per-phone connection file).
 */
data class Company(
    val name: String,
    val placeLabel: String,
    val tablePrefix: String,
    val sourceName: String,
    val sourceLabel: String,
    val networkHint: String,
) {
    fun table(name: String) = tablePrefix + name

    companion object {
        /** Pure; unit-tested. */
        fun parse(json: String): Company {
            val o = JsonParser.parseString(json).asJsonObject
            fun JsonObject.s(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString
            val company = o.getAsJsonObject("company") ?: JsonObject()
            val source = o.getAsJsonObject("source") ?: JsonObject()
            return Company(
                name = company.s("name") ?: "Siren",
                placeLabel = company.s("placeLabel") ?: "",
                tablePrefix = o.s("tablePrefix") ?: error("tablePrefix missing"),
                sourceName = source.s("name") ?: "iot-temp",
                sourceLabel = source.s("label") ?: source.s("name") ?: "monitor",
                networkHint = o.s("networkHint") ?: "the office Wi-Fi",
            )
        }

        val current: Company by lazy { parse(BuildConfig.COMPANY_JSON) }
    }
}
