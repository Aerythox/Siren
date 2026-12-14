package com.vertex.siren.live

import com.vertex.siren.model.Level
import com.vertex.siren.model.Status

/** Pure decisions for incoming rows, so they can be unit-tested without a phone. */
object Decisions {
    sealed class Action {
        data class Ring(val delivery: LiveProtocol.Delivery) : Action()
        data class Notify(val delivery: LiveProtocol.Delivery) : Action()
        data class Stop(val alertId: String, val status: Status) : Action()
    }

    /**
     * Incoming deliveries (live or a reconnect's catch-up) -> actions.
     * - CRITICAL/ALARM rings while the alert is OPEN, unless it's already ringing here or this phone
     *   already acknowledged it. Deliberately NOT "once per delivery": if Android killed Siren mid-alarm,
     *   the catch-up after reconnect must ring again, since nobody has acknowledged.
     * - AMBER/PUSH notifies once per delivery id.
     * - At most one action per alert per batch.
     */
    fun forDeliveries(
        rows: List<LiveProtocol.Delivery>,
        handled: Set<String>,
        ringingAlertId: String?,
        ackedHere: Set<String>,
    ): List<Action> {
        val out = mutableListOf<Action>()
        val alertsSeen = mutableSetOf<String>()
        for (d in rows) {
            val a = d.alert ?: continue
            if (a.status != Status.OPEN || a.id in alertsSeen) continue
            val critical = a.level == Level.CRITICAL && d.channel == "ALARM"
            if (critical) {
                if (a.id == ringingAlertId || a.id in ackedHere) continue
                alertsSeen += a.id
                out += Action.Ring(d)
            } else {
                if (d.id in handled) continue
                alertsSeen += a.id
                out += Action.Notify(d)
            }
        }
        return out
    }

    /** Alert status updates -> stop the alarm here when the ringing alert is acknowledged or cleared. */
    fun forAlerts(rows: List<LiveProtocol.AlertStatus>, ringingAlertId: String?): List<Action> =
        rows.filter { it.id == ringingAlertId && it.status != Status.OPEN }.map { Action.Stop(it.id, it.status) }
}
