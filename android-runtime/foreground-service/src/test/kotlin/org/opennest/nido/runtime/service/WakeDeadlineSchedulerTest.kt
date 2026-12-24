package org.opennest.nido.runtime.service

import android.app.AlarmManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeadlineUrgency
import org.opennest.core.api.DeadlineUrgency.CRITICAL_WINDOW
import org.opennest.core.api.DeadlineUrgency.NORMAL
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.engine.MonotonicClock
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic.DeadlineFired
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowPowerManager
import java.time.Duration

private const val MARGIN = 500L
private const val PROCESSING = 2_000L
private const val FALLBACK = 120_000L

/**
 * Due orologi separati, come sul telefono: quello del sistema avanza sempre, quello dei timer ([timers]) si ferma quando
 * la CPU è sospesa. Robolectric non sospende nulla: si prova la logica, non la puntualità di Android (AND-T25).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36], application = HostApplication::class)
class WakeDeadlineSchedulerTest {
    private val app: HostApplication = ApplicationProvider.getApplicationContext()
    private val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val boot = BootSessionId("boot")
    private val timers = TestCoroutineScheduler()
    private val scope = TestScope(StandardTestDispatcher(timers))
    private val diagnostics = mutableListOf<RuntimeDiagnostic>()
    private val processing = TimedWakeLock(app, "test:processing", diagnostics::add)
    private val window = TimedWakeLock(app, "test:window", diagnostics::add)
    private val scheduler = newScheduler()
    private var fired = 0

    private fun newScheduler(context: Context = app, clock: MonotonicClock = AndroidMonotonicClock(boot)) = WakeDeadlineScheduler(
        scope, clock, DeadlineAlarm(context, diagnostics::add), window, processing, MARGIN, PROCESSING, FALLBACK,
        diagnostics::add,
    )

    @Before
    fun permission() = ShadowAlarmManager.setCanScheduleExactAlarms(true)

    @After
    fun reset() {
        ShadowAlarmManager.reset()
        ShadowPowerManager.reset()
    }

    private fun after(ms: Long) = MonotonicInstant(boot, SystemClock.elapsedRealtime() + ms)

    private fun schedule(at: MonotonicInstant, urgency: DeadlineUrgency, on: WakeDeadlineScheduler = scheduler) {
        on.scheduleAt(at, urgency) { fired++ }
        assertEquals("mai dentro la chiamata", 0, fired)
        timers.runCurrent() // il timer parte subito, prima di un'eventuale sospensione
    }

    /** Il tempo passa con la CPU sospesa: i timer del processo non se ne accorgono. */
    private fun asleep(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun awake(ms: Long) {
        asleep(ms)
        timers.advanceTimeBy(ms)
        timers.runCurrent()
    }

    private fun alarm() = alarms.scheduledAlarms.single()

    private fun lateness() = diagnostics.filterIsInstance<DeadlineFired>()

    @Test
    fun `a critical window holds the cpu until the deadline and is released`() {
        schedule(after(3_000), CRITICAL_WINDOW)
        assertTrue(window.isHeld)
        awake(2_999)
        assertEquals(0, fired)
        assertTrue(window.isHeld)
        awake(1)
        assertEquals(1, fired)
        assertFalse(window.isHeld)
        assertTrue("l'engine deve ancora elaborare il Tick", processing.isHeld)
        assertEquals("riserva finché l'engine non ripianifica", after(FALLBACK).elapsedMs, alarm().triggerAtMs)
        scheduler.cancel()
        assertTrue(alarms.scheduledAlarms.isEmpty())
        assertTrue("l'engine deve ancora eseguire gli effetti", processing.isHeld)
        asleep(PROCESSING + 1)
        assertFalse(processing.isHeld)
        assertEquals(listOf(DeadlineFired(CRITICAL_WINDOW, 0, byAlarm = false)), lateness())
    }

    @Test
    fun `the wake lock ends by itself after the margin`() {
        schedule(after(3_000), CRITICAL_WINDOW)
        asleep(3_000 + MARGIN)
        assertTrue(window.isHeld)
        asleep(1)
        assertFalse(window.isHeld)
    }

    @Test
    fun `a normal deadline holds no wake lock and wakes the phone with an exact alarm`() {
        val at = after(60_000)
        schedule(at, NORMAL)
        assertFalse(window.isHeld)
        assertEquals(AlarmManager.ELAPSED_REALTIME_WAKEUP, alarm().getType())
        assertEquals(at.elapsedMs, alarm().triggerAtMs)
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, alarm().windowLengthMs)
        assertTrue(alarm().isAllowWhileIdle)

        asleep(61_500) // sospeso: il timer è fermo
        assertEquals(0, fired)
        scheduler.onAlarm()
        assertEquals(1, fired)
        assertTrue(processing.isHeld)
        assertEquals(listOf(DeadlineFired(NORMAL, 1_500, byAlarm = true)), lateness())
        awake(60_000)
        assertEquals("il timer non la ripete", 1, fired)
    }

    @Test
    fun `timer and alarm together deliver once`() {
        var onRead: (() -> Unit)? = null
        val clock = object : MonotonicClock {
            override fun now(): MonotonicInstant {
                onRead?.also { onRead = null }?.invoke()
                return after(0)
            }
        }
        val scheduler = newScheduler(clock = clock)
        schedule(after(1_000), NORMAL, on = scheduler)
        awake(999)
        asleep(1)
        onRead = scheduler::onAlarm // l'allarme arriva mentre il timer ha già visto la scadenza
        timers.advanceTimeBy(1)
        timers.runCurrent()
        assertEquals(1, fired)
        assertEquals(1, lateness().size)
    }

    @Test
    fun `without the permission the alarm is inexact`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val at = after(60_000)
        schedule(at, NORMAL)
        assertTrue(alarm().windowLengthMs != ShadowAlarmManager.WINDOW_EXACT)
        assertTrue(alarm().isAllowWhileIdle)

        ShadowAlarmManager.setCanScheduleExactAlarms(true) // concesso: non si aspetta la ripianificazione dell'engine
        scheduler.rearm()
        assertEquals(ShadowAlarmManager.WINDOW_EXACT, alarm().windowLengthMs)
    }

    @Test
    fun `a new deadline replaces the previous one`() {
        schedule(after(1_000), CRITICAL_WINDOW)
        val later = after(5_000)
        schedule(later, NORMAL)
        assertFalse("finestra chiusa", window.isHeld)
        assertEquals(later.elapsedMs, alarm().triggerAtMs)
        awake(1_000)
        scheduler.onAlarm() // allarme già in volo della scadenza sostituita
        assertEquals(0, fired)
        awake(4_000)
        assertEquals(1, fired)
    }

    @Test
    fun `the same deadline takes the last callback`() {
        val at = after(1_000)
        schedule(at, CRITICAL_WINDOW)
        var last = 0
        scheduler.scheduleAt(at, CRITICAL_WINDOW) { last++ }
        awake(1_000)
        assertEquals(0, fired)
        assertEquals(1, last)
        schedule(at, CRITICAL_WINDOW) // già scaduta e già consegnata: è una richiesta nuova
        assertEquals(1, fired)
    }

    @Test
    fun `planning the same deadline again recovers the time slept`() {
        val at = after(60_000)
        schedule(at, NORMAL)
        asleep(50_000)
        schedule(at, NORMAL)
        awake(10_000)
        assertEquals(1, fired)
        assertEquals(listOf(DeadlineFired(NORMAL, 0, byAlarm = false)), lateness())
    }

    @Test
    fun `planning the same deadline again retries what the system refused`() {
        var refuse = true
        val flaky = object : ContextWrapper(app) {
            override fun getPackageName(): String = if (refuse) throw SecurityException("system") else super.getPackageName()
        }
        val scheduler = newScheduler(flaky)
        val at = after(60_000)
        schedule(at, CRITICAL_WINDOW, on = scheduler)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        window.release() // come se il lock non fosse mai riuscito
        refuse = false
        schedule(at, CRITICAL_WINDOW, on = scheduler)
        assertEquals(at.elapsedMs, alarm().triggerAtMs)
        assertTrue(window.isHeld)
    }

    @Test
    fun `a process started by the liveness alarm keeps the deadline of the previous one`() {
        DeadlineAlarm(app, diagnostics::add).set(10_000, exact = true) // processo precedente
        DeadlineAlarm(app, diagnostics::add).armFallback(deadline = false, FALLBACK)
        assertEquals(after(10_000).elapsedMs, alarm().triggerAtMs)
    }

    @Test
    fun `the fallback alarm never replaces a decision of the scheduler`() {
        val alarm = DeadlineAlarm(app, diagnostics::add)
        alarm.armFallback(deadline = true, 5_000)
        assertEquals(after(5_000).elapsedMs, alarm().triggerAtMs)
        alarms.fireAlarm(alarm()) // consumato senza che l'avvio sia finito: se ne imposta un altro
        alarm.armFallback(deadline = true, 5_000)
        assertEquals(after(5_000).elapsedMs, alarm().triggerAtMs)
        alarm.set(60_000, exact = true)
        alarm.armFallback(deadline = true, 5_000)
        assertEquals(after(60_000).elapsedMs, alarm().triggerAtMs)
        alarm.cancel()
        alarm.armFallback(deadline = true, 5_000)
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun `cancel stops everything`() {
        schedule(after(1_000), CRITICAL_WINDOW)
        scheduler.cancel()
        assertFalse(window.isHeld)
        assertTrue(alarms.scheduledAlarms.isEmpty())
        awake(2_000)
        scheduler.onAlarm()
        assertEquals(0, fired)
    }

    @Test
    fun `a past deadline or one of another boot fires at once and outside the caller`() {
        for (at in listOf(after(0), MonotonicInstant(BootSessionId("old"), Long.MAX_VALUE))) {
            fired = 0
            processing.release()
            scheduler.scheduleAt(at, NORMAL) { fired++ }
            assertEquals("mai dentro la chiamata", 0, fired)
            assertTrue("la CPU non si ferma prima della consegna", processing.isHeld)
            assertTrue(alarms.scheduledAlarms.isEmpty())
            timers.runCurrent()
            assertEquals(1, fired)
            scheduler.cancel()
        }
    }

    @Test
    fun `a new process replaces or cancels the alarm of the previous one`() {
        schedule(after(60_000), NORMAL)
        val sooner = after(30_000)
        schedule(sooner, NORMAL, on = newScheduler())
        assertEquals(sooner.elapsedMs, alarm().triggerAtMs)
        newScheduler().cancel()
        assertTrue(alarms.scheduledAlarms.isEmpty())
    }

    @Test
    fun `a failing system leaves the timer and is reported`() {
        val broken = object : ContextWrapper(app) {
            override fun getPackageName(): String = throw SecurityException("system")
        }
        val scheduler = newScheduler(broken)
        schedule(after(1_000), CRITICAL_WINDOW, on = scheduler)
        assertTrue(diagnostics.any { it is RuntimeDiagnostic.DeadlineAlarmFailed })
        awake(1_000)
        assertEquals(1, fired)
    }

    @Test
    fun `the alarm reaches the host`() {
        schedule(after(1_000), NORMAL)
        alarms.fireAlarm(alarm())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(WakeAlarm.DEADLINE), app.wakeAlarms)
    }
}
