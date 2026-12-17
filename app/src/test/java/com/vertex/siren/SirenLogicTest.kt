package com.vertex.siren

import com.vertex.siren.alarm.AlarmController
import com.vertex.siren.alarm.Channels
import com.vertex.siren.model.Format
import com.vertex.siren.model.Level
import com.vertex.siren.model.Status
import com.vertex.siren.model.TestAlerts
import com.vertex.siren.setup.SetupChecks
import com.vertex.siren.setup.SetupStep
import com.vertex.siren.setup.StepId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SirenLogicTest {
    private val now = 1_800_000_000_000L

    @After fun reset() {
        while (AlarmController.openIds().isNotEmpty()) AlarmController.acknowledge()
        AlarmController.dismiss()
        while (AlarmController.acks.tryReceive().isSuccess) Unit
    }

    private fun press(id: String, place: String) = TestAlerts.critical(now).copy(
        id = id, title = "Someone may be trapped", place = place, value = Double.NaN, limit = Double.NaN,
        trend = com.vertex.siren.model.Trend.UNKNOWN, escalateTo = null, escalateAt = null)

    @Test fun readingDropsTrailingZero() {
        assertEquals("-3.8 °C", Format.reading(-3.8, "°C"))
        assertEquals("-5 °C", Format.reading(-5.0, "°C"))
        assertEquals("12.4 °C", Format.reading(12.44, "°C"))
    }

    @Test fun countdownIsMinutesAndSeconds() {
        assertEquals("4:32", Format.countdown(272_000))
        assertEquals("0:01", Format.countdown(1))
        assertEquals("0:00", Format.countdown(-5_000))
    }

    @Test fun criticalTestAlertMatchesSueSpec() {
        val a = TestAlerts.critical(now)
        assertEquals(Level.CRITICAL, a.level)
        assertEquals(Status.OPEN, a.status)
        assertEquals("-3.8 °C, limit -5 °C · rising · 6 min", Format.summary(a, now))
        assertEquals("Alerting Ana in 4:32 if nobody acknowledges", Format.escalation(a, now))
        assertEquals("Also alerted: Ana, Ben · nobody has acknowledged yet", Format.alsoAlerted(a))
        assertEquals("Ana has been alerted too", Format.escalation(a, a.escalateAt!! + 1))
    }

    @Test fun amberNeverEscalates() {
        val a = TestAlerts.amber(now)
        assertEquals(Level.AMBER, a.level)
        assertNull(Format.escalation(a, now))
        assertEquals(-5.0, a.criticalAbove!!, 0.0)
    }

    @Test fun channelIdsChangeWithDndAccess() {
        val (ringDnd, fbDnd) = Channels.ids(true)
        val (ring, fb) = Channels.ids(false)
        assertNotEquals(ringDnd, ring)
        assertNotEquals(fbDnd, fb)
        assertNotEquals(ring, fb)
        assertFalse(Channels.CRITICAL_VIBRATION.contentEquals(Channels.AMBER_VIBRATION))
    }

    @Test fun acknowledgeStopsSilenceAndIsFinal() {
        AlarmController.restore(TestAlerts.critical(now))
        AlarmController.silence(now)
        assertTrue(AlarmController.state.value!!.isSilenced(now + 1_000))
        assertFalse(AlarmController.state.value!!.isSilenced(now + AlarmController.SILENCE_MS))
        AlarmController.acknowledge(now + 5_000)
        val st = AlarmController.state.value!!
        assertEquals(now + 5_000, st.acknowledgedAt)
        assertNull(st.silencedUntil)
        AlarmController.silence(now + 6_000)          // no effect after acknowledge
        assertNull(AlarmController.state.value!!.silencedUntil)
        AlarmController.dismiss()
        assertNull(AlarmController.state.value)
    }

    @Test fun dismissDoesNothingWhileRinging() {
        AlarmController.restore(TestAlerts.critical(now))
        AlarmController.dismiss()
        assertNotNull(AlarmController.state.value)
    }

    @Test fun setupCountsAndBrands() {
        val steps = listOf(
            SetupStep(StepId.SERVER, "a", "", true),
            SetupStep(StepId.DND, "b", "", false),
            SetupStep(StepId.BATTERY, "c", "", false),
        )
        assertEquals(2, SetupChecks.stepsLeft(steps))
        assertEquals("Xiaomi", SetupChecks.brandHelp("POCO")!!.name)
        assertEquals("Infinix", SetupChecks.brandHelp("INFINIX")!!.name)
        assertNull(SetupChecks.brandHelp("Google"))
    }

    @Test fun homeCauseNamesTheProblem() {
        assertTrue(SetupChecks.causeText(StepId.DND).contains("Do Not Disturb"))
        StepId.values().forEach { assertTrue(SetupChecks.causeText(it).isNotBlank()) }
        assertEquals(false, com.vertex.siren.model.TestPeople.people(false).first { it.isMe }.ready)
    }

    @Test fun buttonAlarmsEndWhenTheButtonIsReset() {
        val temp = com.vertex.siren.model.TestAlerts.critical(0)
        val button = temp.copy(value = Double.NaN, limit = Double.NaN)
        assertEquals("Back in range · 09:20", com.vertex.siren.model.Format.ended(temp, "09:20").first)
        assertEquals("Button reset · 09:20", com.vertex.siren.model.Format.ended(button, "09:20").first)
        assertEquals("Phones are silent for everyone. Escalation stopped. The alarm and the button's buzzer stay on until the button is reset.", Format.afterAck(button))
        assertEquals("Sound off for everyone. Escalation stopped. The alert stays open until the reading is back in range.", Format.afterAck(temp))
    }

    @Test fun instructionsReachTheNotifications() {
        val r1 = press("m1", "R1 freezer").copy(message = "Check on the person first.")
        val details = Format.alarmDetails(r1, listOf(press("m2", "R2 freezer")), r1.startedAt)
        assertEquals("R1 freezer · just now\nCheck on the person first.\nAlso ringing: R2 freezer", details)
        val warning = r1.copy(level = Level.AMBER, message = "A press may not get through. Check it now.")
        assertEquals(listOf("R1 freezer", "A press may not get through. Check it now."), Format.amberLines(warning))
        assertEquals(listOf("Check soon"), Format.amberLines(warning.copy(place = "", message = "")))
        assertEquals("-8.6 °C, limit -10 °C · check soon", Format.amberLines(TestAlerts.amber(now)).first())
    }

    @Test fun theNextAlarmSaysWhatHappenedToTheLastOne() {
        val r1 = press("n1", "R1 freezer")
        assertEquals("R1 freezer" to r1.title, Format.headline(r1))
        assertEquals("Freezer 2 is too warm" to "Cold room B · probe 2", Format.headline(TestAlerts.critical(now)))
        assertEquals("Also ringing: ${r1.title}", Format.alsoRinging(listOf(press("n3", "R1 freezer")), r1)) // same place twice

        AlarmController.offer(r1)
        AlarmController.offer(press("n2", "R2 freezer"))
        AlarmController.acknowledge(now, "n1")
        val previous = AlarmController.state.value!!.previous!!
        assertEquals("n1", previous.alert.id)
        assertEquals(AlarmController.End.ACK_HERE, previous.end)
        assertEquals("R1 freezer acknowledged · 14:02. This is the next alarm.", Format.previousEnded(r1, "14:02", elsewhere = false, cleared = false))
        assertEquals("R1 freezer acknowledged by someone else · 14:02. This is the next alarm.", Format.previousEnded(r1, "14:02", elsewhere = true, cleared = false))
        assertEquals("R1 freezer button reset · 14:02. This is the next alarm.", Format.previousEnded(r1, "14:02", elsewhere = false, cleared = true))
        AlarmController.acknowledge(now, "n2")
        AlarmController.dismiss()
    }

    @Test fun aSecondAlarmWaitsAndRingsNext() {
        AlarmController.offer(press("a1", "R1 freezer"))
        AlarmController.silence(now)
        assertTrue(AlarmController.offer(press("a2", "R2 freezer")))
        assertTrue(AlarmController.offer(press("a3", "R3 freezer")))
        assertFalse(AlarmController.offer(press("a2", "R2 freezer")))        // already in line
        assertEquals("a1", AlarmController.state.value!!.alert.id)
        assertFalse(AlarmController.state.value!!.isSilenced(now + 1))        // a new emergency makes sound again
        assertEquals("Also ringing: R2 freezer, R3 freezer", Format.alsoRinging(AlarmController.waiting.value))
        AlarmController.stopRemote("a2", cleared = false)                     // someone else took R2
        assertEquals(setOf("a1", "a3"), AlarmController.openIds())
        AlarmController.acknowledge(now, "a1")
        assertEquals("a3", AlarmController.state.value!!.alert.id)
        AlarmController.acknowledge(now, "a1")                                // an old notification's button
        assertFalse(AlarmController.state.value!!.isAcknowledged)
        AlarmController.acknowledge(now, "a3")
        assertTrue(AlarmController.state.value!!.isAcknowledged)
        // Both acknowledgements go to the server, in order.
        assertEquals(listOf("a1", "a3"), generateSequence { AlarmController.acks.tryReceive().getOrNull() }.toList())
    }

    @Test fun aTestNeverHidesARealAlarm() {
        AlarmController.offer(TestAlerts.critical(now))
        AlarmController.offer(press("a1", "R1 freezer"))
        assertEquals("a1", AlarmController.state.value!!.alert.id)
        assertFalse(AlarmController.offer(TestAlerts.critical(now)))
        assertEquals(setOf("a1"), AlarmController.openIds())
    }

    @Test fun alertsWithoutAReadingShowPlaceAndTime() {
        val a = press("a1", "R1 freezer")
        assertEquals("R1 freezer · 2 min ago", Format.summary(a, a.startedAt + 2 * 60_000L))
        assertNull(Format.readingAndLimit(a))
        assertEquals("-3.8 °C", Format.readingAndLimit(TestAlerts.critical(now).copy(limit = Double.NaN)))
    }
}
