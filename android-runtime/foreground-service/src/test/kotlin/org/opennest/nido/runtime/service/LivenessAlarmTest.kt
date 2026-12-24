package org.opennest.nido.runtime.service

import android.app.AlarmManager
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36], application = HostApplication::class)
class LivenessAlarmTest {
    private val app: HostApplication = ApplicationProvider.getApplicationContext()
    private val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val diagnostics = mutableListOf<RuntimeDiagnostic>()
    private val deadlines = DeadlineAlarm(app, diagnostics::add)
    private val liveness = LivenessAlarm(app, deadlines, joinMs = 1_000, minSharedQuotaMs = 30_000, diagnostics::add)

    @Before
    fun permission() = ShadowAlarmManager.setCanScheduleExactAlarms(true)

    @After
    fun reset() = ShadowAlarmManager.reset()

    /** Quanto manca agli allarmi non esatti: le scadenze qui sono esatte. */
    private fun probes() = alarms.scheduledAlarms.filter { it.windowLengthMs != ShadowAlarmManager.WINDOW_EXACT }
        .map { it.triggerAtMs - SystemClock.elapsedRealtime() }

    @Test
    fun `the probe wakes the phone without an exact alarm and without touching the deadline`() {
        deadlines.set(60_000, exact = true)
        liveness.set(10_000)
        liveness.set(20_000)
        assertEquals(listOf(20_000L), probes())
        assertEquals(2, alarms.scheduledAlarms.size)
        val probe = alarms.scheduledAlarms.single { it.windowLengthMs != ShadowAlarmManager.WINDOW_EXACT }
        assertNotEquals(0L, probe.windowLengthMs)
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, probe.getType())
        assertTrue(probe.isAllowWhileIdle)

        liveness.set(null)
        assertEquals("resta la scadenza", 1, alarms.scheduledAlarms.size)
        assertTrue(probes().isEmpty())
        assertTrue(diagnostics.isEmpty())
    }

    @Test
    fun `without the exact alarm permission the probe leaves the shared quota to the deadlines`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        liveness.set(10_000)
        assertEquals(listOf(30_000L), probes())
        liveness.set(40_000)
        assertEquals(listOf(40_000L), probes())
    }

    @Test
    fun `the host knows which alarm has fired`() {
        deadlines.set(5_000, exact = true)
        liveness.set(10_000)
        assertTrue(AlertTestAlarm(app).set(15_000))
        alarms.scheduledAlarms.sortedBy { it.triggerAtMs }.forEach(alarms::fireAlarm)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(WakeAlarm.DEADLINE, WakeAlarm.LIVENESS, WakeAlarm.ALERT_TEST), app.wakeAlarms)
    }

    @Test
    fun `the alert test needs an exact alarm and can be cancelled`() {
        val test = AlertTestAlarm(app)
        assertTrue(test.set(15_000))
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, alarms.scheduledAlarms.single().windowLengthMs)
        test.cancel()
        assertTrue(alarms.scheduledAlarms.isEmpty())
        val refusing = object : ContextWrapper(app) {
            override fun getPackageName(): String = throw SecurityException("system")
        }
        assertFalse(AlertTestAlarm(refusing).set(15_000))
    }

    @Test
    fun `the probe waits only for a deadline just after it`() {
        for ((deadline, expected) in listOf(9_999L to 10_000L, 10_000L to 11_000L, 11_000L to 11_000L, 11_001L to 10_000L)) {
            deadlines.set(deadline, exact = true)
            liveness.set(10_000)
            assertEquals("scadenza a $deadline", listOf(expected), probes())
        }
        deadlines.set(10_500, exact = true)
        deadlines.cancel()
        liveness.set(10_000)
        assertEquals("scadenza annullata", listOf(10_000L), probes())
    }
}
