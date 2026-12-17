package com.vertex.siren

import com.vertex.siren.rooms.Hall
import com.vertex.siren.rooms.Room
import com.vertex.siren.rooms.RoomText
import com.vertex.siren.rooms.RoomsApi
import com.vertex.siren.rooms.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomsTest {
    private val now = 1_800_000_000_000L

    private val sample = """
        {"ok":true,"title":"TEST rooms","temps":"ok","cells":[
          {"id":"R1","kind":"Chiller","keeps":"0 to 5 °C","doors":["right"],"buttonWall":"right",
           "temp":{"state":"ok","value":3.2,"at":"2026-12-15T07:58:00.000Z"},
           "button":{"state":"battery","key":"test-btn-1","place":"TEST room","lastSeen":"2026-12-15T07:59:00",
                     "rssi":-71,"batteryMv":3820,"batteryPct":62,"onBattery":true,"batterySince":"2026-12-15T07:55:00",
                     "firmware":"0.2.2","lastPressAt":null,"lastTestAt":"2026-12-15T07:00:00"}},
          {"hall":true,"label":"Hallway","doors":["right","bottom"]},
          {"id":"R2","kind":"Freezer","keeps":"","doors":[],"temp":{"state":"stale","at":"2026-12-15T07:30:00Z"},
           "button":{"state":"acked","key":"test-btn-2","pressedAt":"2026-12-15T08:00:00","ackedBy":"TEST Ana","rssi":null,"batteryMv":null}}
        ]}
    """.trimIndent()

    @Test fun parsesRoomsHallsAndButtons() {
        val r = RoomsApi.parse(200, sample, now) as RoomsApi.Result.Ok
        val s = r.state
        assertEquals("TEST rooms", s.title)
        assertEquals(3, s.cells.size)
        assertTrue(s.cells[1] is Hall)
        val r1 = s.cells[0] as Room
        assertEquals(setOf("right"), r1.doors)
        assertEquals(3.2, r1.temp!!.value!!, 0.001)
        assertEquals(-71, r1.button!!.rssi)
        assertEquals(true, r1.button!!.onBattery)
        assertEquals(RoomsApi.time("2026-12-15T07:55:00Z"), r1.button!!.batterySince)
        assertEquals("R2", s.roomForButton("test-btn-2")!!.id)
        assertNull(s.roomForButton("nope"))
    }

    @Test fun errorsMapToPlainResults() {
        assertEquals(RoomsApi.Result.NotAllowed, RoomsApi.parse(401, null, now))
        assertEquals(RoomsApi.Result.Unreachable, RoomsApi.parse(502, "{}", now))
        assertEquals(RoomsApi.Result.Unreachable, RoomsApi.parse(200, "not json", now))
    }

    @Test fun cardRowsFollowSuesBoards() {
        val s = (RoomsApi.parse(200, sample, now) as RoomsApi.Result.Ok).state
        val r1 = RoomText.rows(s.rooms[0], now).associateBy { it.label }
        assertTrue(r1.getValue("Power").value.startsWith("ON BATTERY since"))
        assertEquals(Tone.AMBER, r1.getValue("Power").tone)
        assertEquals("62% · 3.82 V · falling", r1.getValue("Battery").value)
        assertEquals("Fair · -71 dBm", r1.getValue("Wi-Fi signal").value)
        assertEquals("3.2 °C", r1.getValue("Temperature").value)
        assertEquals("Never", r1.getValue("Last press").value)
        assertEquals("0.2.2", r1.getValue("Firmware").value)

        val r2 = RoomText.rows(s.rooms[1], now).associateBy { it.label }
        assertEquals("Not measured on this button", r2.getValue("Battery").value)
        assertEquals(Tone.MUTED, r2.getValue("Battery").tone)
        assertEquals("Pressed", r2.getValue("Button").value)
        assertTrue(r2.getValue("Temperature").value.startsWith("No reading since"))
        assertEquals("TEST Ana is going", RoomText.note(s.rooms[1].button))
        assertEquals("— °C", RoomText.temperature(s.rooms[1].temp))
    }

    private fun rowsOf(button: String) = RoomText.rows(
        (RoomsApi.parse(200, """{"ok":true,"cells":[{"id":"R1","doors":[],"temp":{"state":"ok","value":-18.4},"button":$button}]}""", now) as RoomsApi.Result.Ok).state.rooms[0], now,
    ).associateBy { it.label }

    @Test fun offlineButtonNeverShowsOldValuesAsCurrent() {
        val values = """"key":"test-btn-1","lastSeen":"2026-12-15T07:59:00","rssi":-60,"batteryMv":3820,"batteryPct":62"""
        val r = rowsOf("""{"state":"offline",$values,"onBattery":true}""")
        assertEquals("Not known while offline", r.getValue("Button").value)
        assertEquals("Last known: on battery", r.getValue("Power").value)
        assertEquals("Last known: 62% · 3.82 V", r.getValue("Battery").value)
        assertEquals("Last known: Good · -60 dBm", r.getValue("Wi-Fi signal").value)
        for (label in listOf("Button", "Power", "Battery", "Wi-Fi signal")) assertEquals(label, Tone.MUTED, r.getValue(label).tone)
        assertTrue(r.getValue("Connection").value.startsWith("Offline"))
        assertEquals("-18.4 °C", r.getValue("Temperature").value) // another device
        assertEquals("Last known: Mains", rowsOf("""{"state":"offline",$values,"onBattery":false}""").getValue("Power").value)

        val never = rowsOf("""{"state":"offline","key":"test-btn-1"}""")
        assertEquals("Not measured on this button", never.getValue("Power").value)
        assertEquals("Not measured on this button", never.getValue("Battery").value)
        assertEquals("No reading yet", never.getValue("Wi-Fi signal").value)
    }

    @Test fun pressedButtonThatWentOfflineIsNotOnline() {
        val r = rowsOf("""{"state":"alarm","status":"OFFLINE","key":"test-btn-1","lastSeen":"2026-12-15T07:59:00","rssi":-60,"onBattery":false}""")
        assertEquals("Pressed", r.getValue("Button").value)
        assertTrue(r.getValue("Connection").value.startsWith("Offline"))
        assertEquals("Last known: Mains", r.getValue("Power").value)
        val online = rowsOf("""{"state":"alarm","status":"ONLINE","key":"test-btn-1","lastSeen":"2026-12-15T07:59:00","onBattery":false}""")
        assertTrue(online.getValue("Connection").value.startsWith("Online"))
        assertEquals("Mains", online.getValue("Power").value)
    }

    @Test fun buttonNotFoundIsNotNormal() =
        assertEquals("Not known", rowsOf("""{"state":"unknown","key":"test-btn-9"}""").getValue("Button").value)

    private val company = """
        {"mapTitle":"TEST rooms","layout":[
          {"id":"R1","kind":"Freezer","keeps":"below -10 °C","doors":["right"]},
          {"hall":true,"doors":["right","bottom"]},
          {"id":"R2","button":"test-btn-2","probe":"test-probe","doors":[]}
        ]}
    """.trimIndent()

    @Test fun companyPlanShowsRoomsWithoutTheServer() {
        val plan = RoomsApi.planFrom(company)!!
        assertEquals("TEST rooms", plan.title)
        assertEquals(listOf("R1", "R2"), plan.rooms.map { it.id })
        assertTrue(plan.cells[1] is Hall)
        assertNull(RoomsApi.planFrom("{}"))
        assertNull(RoomsApi.planFrom("{\"layout\":[]}"))
        assertNull(RoomsApi.planFrom("not json"))
    }

    @Test fun roomWithoutButtonOrTemperatureIsYellow() {
        val (r1, r2) = RoomsApi.planFrom(company)!!.rooms
        assertEquals(Tone.AMBER, RoomText.tone(r1))
        assertEquals("NOT SET UP", RoomText.short(r1))
        assertEquals("No button linked · no temperature data", RoomText.note(r1))
        // It has a button, but nothing was heard from the server: never "OK" or "Normal".
        assertEquals(Tone.MUTED, RoomText.tone(r2))
        assertEquals("NO DATA", RoomText.short(r2))
        assertEquals("No live data", RoomText.rows(r2, now).first { it.label == "Button" }.value)
        // A live reading or a button means it's in use.
        val live = (RoomsApi.parse(200, sample, now) as RoomsApi.Result.Ok).state.rooms[0]
        assertEquals(Tone.MUTED, RoomText.tone(live.copy(button = null)))
        assertEquals(Tone.AMBER, RoomText.tone(live.copy(button = null, temp = live.temp!!.copy(state = "stale"))))
        assertEquals("BATTERY", RoomText.short(live))
    }

    @Test fun serverRoomsWinOverThePlan() {
        val plan = RoomsApi.planFrom(company)
        val empty = (RoomsApi.parse(200, "{\"ok\":true,\"title\":\"Rooms\",\"cells\":[]}", now) as RoomsApi.Result.Ok).state
        val filled = RoomsApi.withPlan(empty, plan)
        assertEquals(2, filled.rooms.size)
        assertEquals(now, filled.fetchedAt)
        val live = (RoomsApi.parse(200, sample, now) as RoomsApi.Result.Ok).state
        assertEquals(live, RoomsApi.withPlan(live, plan))
        assertEquals(empty, RoomsApi.withPlan(empty, null))
    }

    @Test fun signalWordsAndBars() {
        assertEquals("Good", RoomText.signalWord(-67))
        assertEquals("Fair", RoomText.signalWord(-68))
        assertEquals("Fair", RoomText.signalWord(-75))
        assertEquals("Weak", RoomText.signalWord(-76))
        assertEquals(4, RoomText.signalBars(-55))
        assertEquals(1, RoomText.signalBars(-90))
    }
}
