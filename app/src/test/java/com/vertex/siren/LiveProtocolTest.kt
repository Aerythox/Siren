package com.vertex.siren

import com.google.gson.JsonParser
import com.vertex.siren.live.Decisions
import com.vertex.siren.live.LiveProtocol
import com.vertex.siren.live.LiveStatus
import com.vertex.siren.live.SirenService
import com.vertex.siren.model.Level
import com.vertex.siren.model.Status
import com.vertex.siren.setup.SetupChecks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProtocolTest {
    private fun alertJson(id: String, level: String = "CRITICAL", status: String = "OPEN") =
        """{"id":"$id","level":"$level","status":"$status","title":"Freezer 2 is too warm","place":"Cold room B · probe 2",
           "value":-3.8,"limit_value":-5,"unit":"°C","started_at":"2026-12-14T08:41:00"}"""

    private fun deliveries(event: String, vararg rows: String) =
        """{"type":"subscription","event":"$event","uid":"deliveries","data":[${rows.joinToString(",")}]}"""

    private fun row(id: String, channel: String, alert: String) = """{"id":"$id","channel":"$channel","step":1,"alert_id":$alert}"""

    @Test fun outgoingMessagesMatchDirectus() {
        val auth = JsonParser.parseString(LiveProtocol.auth("t0k")).asJsonObject
        assertEquals("auth", auth["type"].asString)
        assertEquals("t0k", auth["access_token"].asString)
        val sub = JsonParser.parseString(LiveProtocol.subscribeDeliveries("acme_siren_")).asJsonObject
        assertEquals("subscribe", sub["type"].asString)
        assertEquals("acme_siren_deliveries", sub["collection"].asString)
        // Never filter on directus_user: the phone role can't read it (Directus answers 403).
        assertTrue(!sub.toString().contains("directus_user"))
        assertTrue(sub.toString().contains("OPEN"))
        assertEquals("""{"type":"pong"}""", LiveProtocol.pong())
    }

    @Test fun parsesAuthPingAndRows() {
        assertEquals(LiveProtocol.Event.AuthOk, LiveProtocol.parse("""{"type":"auth","status":"ok"}"""))
        assertTrue(LiveProtocol.parse("""{"type":"auth","status":"error","error":{"code":"AUTH_FAILED"}}""") is LiveProtocol.Event.AuthFailed)
        assertEquals(LiveProtocol.Event.Ping, LiveProtocol.parse("""{"type":"ping"}"""))
        assertTrue(LiveProtocol.parse("""{"type":"subscribe","status":"error","error":{"code":"FORBIDDEN"},"uid":"x"}""") is LiveProtocol.Event.Error)
        assertTrue(LiveProtocol.parse("""{"type":"subscription","event":"error","error":{"code":"FORBIDDEN"}}""") is LiveProtocol.Event.Error)
        assertEquals(LiveProtocol.Event.Other, LiveProtocol.parse("not json"))
        val e = LiveProtocol.parse(deliveries("init", row("d1", "ALARM", alertJson("a1")))) as LiveProtocol.Event.Deliveries
        val a = e.rows.single().alert!!
        assertEquals(Level.CRITICAL, a.level)
        assertEquals(-3.8, a.value, 0.0)
        assertEquals(-5.0, a.limit, 0.0)
        assertEquals(java.time.Instant.parse("2026-12-14T08:41:00Z").toEpochMilli(), a.startedAt)
        val s = LiveProtocol.parse("""{"type":"subscription","event":"update","uid":"alerts","data":[{"id":"a1","status":"ACKNOWLEDGED"}]}""")
            as LiveProtocol.Event.Alerts
        assertEquals(Status.ACKNOWLEDGED, s.rows.single().status)
    }

    @Test fun ringsCriticalNotifiesAmberOnce() {
        val rows = (LiveProtocol.parse(deliveries("init",
            row("d1", "ALARM", alertJson("a1")),
            row("d2", "ALARM", alertJson("a1")),          // step 2 for the same alert
            row("d3", "PUSH", alertJson("a2", "AMBER")),
            row("d4", "ALARM", alertJson("a3", status = "ACKNOWLEDGED")),
        )) as LiveProtocol.Event.Deliveries).rows
        val acts = Decisions.forDeliveries(rows, handled = emptySet(), ringing = emptySet(), ackedHere = emptySet())
        assertEquals(2, acts.size)
        assertTrue(acts[0] is Decisions.Action.Ring)
        assertTrue(acts[1] is Decisions.Action.Notify)
        // Amber already handled: no second notification on reconnect.
        val again = Decisions.forDeliveries(rows, setOf("d3"), ringing = setOf("a1"), ackedHere = emptySet())
        assertTrue(again.isEmpty())
    }

    @Test fun catchUpReRingsUnlessAcknowledgedHere() {
        val rows = (LiveProtocol.parse(deliveries("init", row("d1", "ALARM", alertJson("a1")))) as LiveProtocol.Event.Deliveries).rows
        // Siren was killed mid-alarm: same delivery, nothing ringing now -> ring again.
        assertEquals(1, Decisions.forDeliveries(rows, setOf("d1"), emptySet(), emptySet()).size)
        // Acknowledged on this phone (server not caught up yet) -> never re-ring.
        assertTrue(Decisions.forDeliveries(rows, setOf("d1"), emptySet(), setOf("a1")).isEmpty())
    }

    @Test fun ackOrClearElsewhereStopsOnlyTheRingingAlert() {
        val rows = listOf(LiveProtocol.AlertStatus("a1", Status.ACKNOWLEDGED), LiveProtocol.AlertStatus("a9", Status.CLEARED))
        val acts = Decisions.forAlerts(rows, ringing = setOf("a1"))
        assertEquals(listOf(Decisions.Action.Stop("a1", Status.ACKNOWLEDGED)), acts)
        assertTrue(Decisions.forAlerts(listOf(LiveProtocol.AlertStatus("a1", Status.OPEN)), setOf("a1")).isEmpty())
    }

    @Test fun backoffAndServerRow() {
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L), (0..6).map { SirenService.backoffMs(it) })
        assertTrue(SetupChecks.serverStep(LiveStatus.State.Connected(0)).done)
        val off = SetupChecks.serverStep(LiveStatus.State.Offline(0, "x"))
        assertFalse(off.done)
        assertEquals("Try again", off.actionLabel)
        assertEquals("2026-12-14T08:41:00Z", LiveProtocol.normalizeIso("2026-12-14T08:41:00"))
        assertEquals("2026-12-14T08:41:00+08:00", LiveProtocol.normalizeIso("2026-12-14T08:41:00+08:00"))
    }

    @Test fun companySettingsParseAndExampleIsNeutral() {
        val c = com.vertex.siren.model.Company.parse(
            """{"schemaVersion":1,"company":{"name":"Acme Foods","placeLabel":"Acme"},"tablePrefix":"acme_siren_",
               "source":{"name":"iot-temp","label":"cold storage monitor"},"networkHint":"the office Wi-Fi"}""")
        assertEquals("acme_siren_alerts", c.table("alerts"))
        assertEquals("cold storage monitor", c.sourceLabel)
        assertTrue(com.vertex.siren.model.Company.current.tablePrefix.endsWith("_"))
    }

    @Test fun signInRepliesMapToScreenStates() {
        val R = com.vertex.siren.signin.SignInApi
        assertEquals(com.vertex.siren.signin.SignInApi.Result.Ok("Ana T."), R.parse(200, """{"ok":true,"person":{"name":"Ana T."}}"""))
        assertEquals(com.vertex.siren.signin.SignInApi.Result.NotAllowed, R.parse(403, """{"ok":false,"reason":"not_allowed"}"""))
        assertEquals(com.vertex.siren.signin.SignInApi.Result.Locked(120), R.parse(429, """{"ok":false,"reason":"locked","retryAfterSec":120}"""))
        assertEquals(com.vertex.siren.signin.SignInApi.Result.BadCard, R.parse(400, "{}"))
        assertEquals(com.vertex.siren.signin.SignInApi.Result.NotSetUp, R.parse(401, "{}"))
        assertEquals(com.vertex.siren.signin.SignInApi.Result.Unreachable, R.parse(502, "{}"))
        assertEquals(com.vertex.siren.signin.SignInApi.Result.Unreachable, R.parse(200, "not json"))
    }
}
