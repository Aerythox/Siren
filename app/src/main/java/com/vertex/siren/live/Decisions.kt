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
     * - CRITICAL/ALARM rings while the alert is OPEN, unless it's already ringing or waiting here or this phone
     *   already acknowledged it. Deliberately NOT "once per delivery": if Android killed Siren mid-alarm,
     *   the catch-up after reconnect must ring again, since nobody has acknowledged.
     * - AMBER/PUSH notifies once per delivery id.
     * - At most one action per alert per batch.
     */
    fun forDeliveries(
        rows: List<LiveProtocol.Delivery>,
        handled: Set<String>,
        ringing: Set<String>,
        ackedHere: Set<String>,
    ): List<Action> {
        val out = mutableListOf<Action>()
        val alertsSeen = mutableSetOf<String>()
        for (d in rows) {
            val a = d.alert ?: continue
            if (a.status != Status.OPEN || a.id in alertsSeen) continue
            val critical = a.level == Level.CRITICAL && d.channel == "ALARM"
            if (critical) {
                if (a.id in ringing || a.id in ackedHere) continue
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

    /** Alert status updates -> stop the alarm here when a ringing or waiting alert is acknowledged or cleared. */
    fun forAlerts(rows: List<LiveProtocol.AlertStatus>, ringing: Set<String>): List<Action> =
        rows.filter { it.id in ringing && it.status != Status.OPEN }.map { Action.Stop(it.id, it.status) }
}
