package com.vertex.siren.model

/**
 * One alert as the phone sees it. Field names and enum values follow Moe's step-2 schema
 * (Siren/Docs/database/SCHEMA.md) so the server can drop in later. The phone never holds
 * contact addresses: only display names.
 */
enum class Level { AMBER, CRITICAL }

enum class Status { OPEN, ACKNOWLEDGED, CLEARED }

enum class Trend { RISING, FALLING, STEADY, UNKNOWN }

data class Alert(
    val id: String,
    val level: Level,
    val status: Status,
    val source: String,          // shown as "from <source>": the company's source label
    val sourceRef: String,       // the source's own id for the reading/incident
    val dedupeKey: String,
    val title: String,           // plain words: "Freezer 2 is too warm"
    val place: String,           // "Cold room B · probe 2"
    val value: Double,
    val limit: Double,
    val criticalAbove: Double?,  // AMBER only: when it becomes CRITICAL
    val unit: String,            // "°C"
    val trend: Trend,
    val startedAt: Long,         // epoch ms
    val alsoAlerted: List<String>,
    val escalateTo: String?,     // who gets alerted next if nobody acknowledges
    val escalateAt: Long?,       // epoch ms
    val message: String = "",    // the server's instructions: "Check on the person first…"
)

/** Made-up alerts for step 1 (no server yet). Demo limits follow Moe's freezer rules. */
object TestAlerts {
    const val CRITICAL_ID = "test-critical"
    const val AMBER_ID = "test-amber"

    fun critical(now: Long = System.currentTimeMillis()) = Alert(
        id = CRITICAL_ID,
        level = Level.CRITICAL,
        status = Status.OPEN,
        source = "test alert",
        sourceRef = "test-freezer-2/probe2",
        dedupeKey = "test:test-freezer-2:probe2:CRITICAL",
        title = "Freezer 2 is too warm",
        place = "Cold room B · probe 2",
        value = -3.8,
        limit = -5.0,
        criticalAbove = null,
        unit = "°C",
        trend = Trend.RISING,
        startedAt = now - 6 * 60_000L,
        alsoAlerted = listOf("Ana", "Ben"),
        escalateTo = "Ana",
        escalateAt = now + (4 * 60 + 32) * 1_000L,
    )

    fun amber(now: Long = System.currentTimeMillis()) = Alert(
        id = AMBER_ID,
        level = Level.AMBER,
        status = Status.OPEN,
        source = "test alert",
        sourceRef = "test-freezer-2/probe2",
        dedupeKey = "test:test-freezer-2:probe2:AMBER",
        title = "Freezer 2 is getting warm",
        place = "Cold room B · probe 2",
        value = -8.6,
        limit = -10.0,
        criticalAbove = -5.0,
        unit = "°C",
        trend = Trend.RISING,
        startedAt = now - 2 * 60_000L,
        alsoAlerted = emptyList(),
        escalateTo = null,
        escalateAt = null,
    )

    fun isTest(id: String) = id == CRITICAL_ID || id == AMBER_ID

    fun byId(id: String?, now: Long = System.currentTimeMillis()): Alert? = when (id) {
        CRITICAL_ID -> critical(now)
        AMBER_ID -> amber(now)
        else -> null
    }
}
