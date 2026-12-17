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

    @After fun reset() { AlarmController.acknowledge(); AlarmController.dismiss() }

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
        assertEquals("The alarm stays open until the button is reset.", com.vertex.siren.model.Format.staysOpen(button))
        assertEquals("The alert stays open until the reading is back in range.", com.vertex.siren.model.Format.staysOpen(temp))
    }
}
