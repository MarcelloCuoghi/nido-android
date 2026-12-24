package org.opennest.nido

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.AlarmLevel
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeliveryChannel.LOCAL_AUDIO
import org.opennest.core.api.DeliveryChannel.SYSTEM_NOTIFICATION
import org.opennest.core.api.DeliveryChannel.VIBRATION
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IntentKind
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.engine.AlertDelivery
import org.opennest.core.engine.DeliveryUpdate
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.opennest.nido.runtime.delivery.ALERT_TEST_INCIDENT

private val ALL = setOf(LOCAL_AUDIO, VIBRATION, SYSTEM_NOTIFICATION)
private val ACCEPTED = DeliveryOutcome(DeliveryStatus.ACCEPTED_BY_PLATFORM, null)
private val BLOCKED = DeliveryOutcome(DeliveryStatus.BLOCKED, null)

@OptIn(ExperimentalCoroutinesApi::class)
class AlertTestTest {
    private inner class Phone : AlertTestPhone {
        override var dueAt: Long? = null
        override val appVisible = MutableStateFlow(true)
        var obstacle: TestObstacle? = null
        override var screenOn = false
        override var serviceRunning = false
        var alarm: Long? = null
        var alarmAllowed = true
        var serviceAllowed = true
        var service: CompletableDeferred<Unit>? = null
        var awakeMs = 0L

        override suspend fun obstacle() = obstacle

        override fun arm(delayMs: Long): Boolean {
            if (alarmAllowed) {
                alarm = delayMs
                dueAt = clock() + delayMs
            }
            return alarmAllowed
        }

        override fun disarm() {
            alarm = null
            dueAt = null
        }

        override fun keepAwake(ms: Long) {
            awakeMs = ms
        }

        override suspend fun startService(): Boolean {
            service?.await()
            return serviceAllowed
        }
    }

    private class Delivery : AlertDelivery {
        val sent = mutableListOf<AlarmIntent>()
        val done = mutableListOf<AlarmIntent>()
        val outcomes = mutableMapOf<DeliveryChannel, DeliveryOutcome>()
        var stuck: DeliveryChannel? = null

        /** Come una chiamata di sistema: l'annullamento non interrompe l'avvio. Lo stop aspetta il suo turno. */
        var slow: CompletableDeferred<Unit>? = null
        override val updates = MutableSharedFlow<DeliveryUpdate>()

        override suspend fun execute(intent: AlarmIntent): DeliveryOutcome {
            sent += intent
            if (intent.channel == stuck) awaitCancellation()
            if (intent.channel == LOCAL_AUDIO) slow?.let { if (intent.kind == IntentKind.ALERT) withContext(NonCancellable) { it.await() } else it.await() }
            done += intent
            return outcomes[intent.channel] ?: ACCEPTED
        }

        fun of(kind: IntentKind) = sent.filter { it.kind == kind }
    }

    private var clock: () -> Long = { 0 }
    private val phone = Phone()
    private val delivery = Delivery()
    private val saved = mutableListOf<Boolean>()

    private fun TestScope.newTest(): AlertTest {
        clock = { currentTime }
        return AlertTest(backgroundScope, phone, delivery, AlertTestTiming(30_000, 30_000, 5_000, 45_000), clock) { saved += it }
    }

    /** Fino all'allarme, a schermo spento. */
    private suspend fun TestScope.ringing(): AlertTest = newTest().also {
        it.start()
        runCurrent()
        phone.appVisible.value = false
        advanceTimeBy(30_000)
        runCurrent()
        it.onAlarm()
        runCurrent()
    }

    private fun TestScope.openApp() {
        advanceTimeBy(6_000)
        phone.appVisible.value = true
        runCurrent()
    }

    @Test
    fun `AND-T21 the notice runs from the service until the app is opened`() = runTest {
        val test = ringing()
        assertEquals(AlertTestState.Running, test.state.value)
        assertTrue(test.running.value)
        assertEquals("l'esito vecchio non vale più", listOf(false), saved)
        assertTrue(phone.awakeMs >= 45_000)
        val alerts = delivery.of(IntentKind.ALERT)
        assertEquals(ALL, alerts.map { it.channel }.toSet())
        assertTrue(alerts.all { it.incidentId == ALERT_TEST_INCIDENT && it.level == AlarmLevel.CRITICAL && it.deviceId == null })
        assertEquals(setOf(LOCAL_AUDIO, VIBRATION), alerts.filter { it.continuous }.map { it.channel }.toSet())

        advanceTimeBy(5_100)
        assertTrue(delivery.of(IntentKind.ALERT_STOP).isEmpty())
        phone.appVisible.value = true
        runCurrent()
        val stops = delivery.of(IntentKind.ALERT_STOP)
        assertEquals(ALL, stops.map { it.channel }.toSet())
        assertTrue(stops.all { stop -> stop.intentSeq > alerts.maxOf { it.intentSeq } })
        assertEquals(AlertTestState.Asking(emptySet()), test.state.value)
        assertFalse(test.running.value)

        test.answer(ALL)
        assertTrue((test.state.value as AlertTestState.Done).report.passed)
        assertEquals(listOf(false, true), saved)
        test.answer(emptySet()) // a risposte già date non cambia nulla
        assertEquals(listOf(false, true), saved)
    }

    @Test
    fun `it stops by itself`() = runTest {
        val test = ringing()
        advanceTimeBy(44_900)
        assertTrue(test.running.value)
        advanceTimeBy(200)
        assertEquals(3, delivery.of(IntentKind.ALERT_STOP).size)
        assertEquals(AlertTestState.Asking(emptySet()), test.state.value)
    }

    @Test
    fun `every channel must be accepted and perceived`() = runTest {
        for (missing in ALL) {
            val test = ringing()
            openApp()
            test.answer(ALL - missing)
            assertEquals(AlertTestReport(notPerceived = setOf(missing)), (test.state.value as AlertTestState.Done).report)
        }
        for (blocked in ALL) {
            delivery.outcomes.clear()
            delivery.outcomes[blocked] = BLOCKED
            val test = ringing()
            openApp()
            test.answer(ALL)
            assertEquals(AlertTestReport(refused = setOf(blocked)), (test.state.value as AlertTestState.Done).report)
        }
        assertFalse(true in saved)
    }

    @Test
    fun `a later failure or a stuck channel is a refusal`() = runTest {
        val late = ringing()
        val sound = delivery.of(IntentKind.ALERT).single { it.channel == LOCAL_AUDIO }
        delivery.updates.emit(DeliveryUpdate(sound.idempotencyKey, DeliveryOutcome(DeliveryStatus.FAILED, null)))
        delivery.updates.emit(DeliveryUpdate("altro", DeliveryOutcome(DeliveryStatus.FAILED, null)))
        openApp()
        assertEquals(AlertTestState.Asking(setOf(LOCAL_AUDIO)), late.state.value)

        delivery.stuck = VIBRATION
        val stuck = ringing()
        openApp()
        assertEquals("lo stop degli altri canali parte comunque", ALL, delivery.of(IntentKind.ALERT_STOP).takeLast(3).map { it.channel }.toSet())
        advanceTimeBy(5_100)
        assertEquals(AlertTestState.Asking(setOf(VIBRATION)), stuck.state.value)
        assertFalse(stuck.running.value)
    }

    @Test
    fun `AND-T21 a different path is not a test`() = runTest {
        suspend fun invalid(reason: InvalidTest, change: () -> Unit) {
            val test = newTest()
            test.start()
            phone.appVisible.value = false
            runCurrent()
            change()
            test.onAlarm()
            assertEquals(AlertTestState.Invalid(reason), test.state.value)
            assertFalse(test.running.value)
            phone.screenOn = false
            phone.serviceRunning = false
            phone.obstacle = null
        }
        invalid(InvalidTest.SCREEN_ON) { phone.screenOn = true }
        invalid(InvalidTest.APP_VISIBLE) { phone.appVisible.value = true }
        invalid(InvalidTest.SERVICE_RUNNING) { phone.serviceRunning = true }
        invalid(InvalidTest.NOT_ALLOWED) { phone.obstacle = TestObstacle.MONITORING }
        phone.obstacle = TestObstacle.MONITORING
        val refused = newTest()
        refused.start()
        assertEquals(AlertTestState.Invalid(InvalidTest.NOT_ALLOWED), refused.state.value)
        assertTrue(delivery.sent.isEmpty())
        assertEquals("non avviabile: l'esito vecchio resta", List(4) { false }, saved)
    }

    @Test
    fun `the alarm is set only while the app is hidden`() = runTest {
        val test = newTest()
        test.start()
        runCurrent()
        assertNull(phone.alarm)
        phone.appVisible.value = false
        runCurrent()
        assertEquals(30_000L, phone.alarm)
        advanceTimeBy(20_000)
        phone.appVisible.value = true
        runCurrent()
        assertNull(phone.alarm)
        assertEquals(AlertTestState.Armed, test.state.value)
        advanceTimeBy(100_000)
        phone.appVisible.value = false
        runCurrent()
        assertEquals(30_000L, phone.alarm)
        phone.appVisible.value = true
        runCurrent()
        assertEquals("il tempo riparte ogni volta", AlertTestState.Armed, test.state.value)
        test.cancel()
        phone.appVisible.value = false
        runCurrent()
        assertNull(phone.alarm)
        assertEquals(AlertTestState.Idle, test.state.value)
        assertEquals(listOf(false), saved)
    }

    @Test
    fun `an alarm refused, missed or without service`() = runTest {
        phone.alarmAllowed = false
        val refused = newTest()
        refused.start()
        phone.appVisible.value = false
        runCurrent()
        assertEquals(AlertTestState.Invalid(InvalidTest.ALARM_REFUSED), refused.state.value)

        phone.alarmAllowed = true
        val missed = newTest()
        missed.start()
        runCurrent()
        advanceTimeBy(60_002)
        phone.appVisible.value = true
        runCurrent()
        assertEquals(AlertTestState.Done(AlertTestReport(alarmMissed = true)), missed.state.value)
        assertNull(phone.alarm)

        phone.serviceAllowed = false
        val denied = ringing()
        assertEquals(AlertTestState.Done(AlertTestReport(serviceRefused = true)), denied.state.value)
        assertFalse(denied.running.value)
        assertTrue(delivery.sent.isEmpty())
        assertFalse(true in saved)
    }

    @Test
    fun `cancelling silences it before returning`() = runTest {
        val test = ringing()
        test.cancel()
        assertEquals(3, delivery.of(IntentKind.ALERT_STOP).size)
        assertFalse(test.running.value)
        assertEquals(AlertTestState.Idle, test.state.value)
        assertEquals(listOf(false), saved)
    }

    @Test
    fun `AND-T21 a late alarm fails, also in a new process`() = runTest {
        val test = newTest()
        test.start()
        phone.appVisible.value = false
        runCurrent()
        advanceTimeBy(60_002)
        val restarted = newTest()
        restarted.resume()
        for (late in listOf(test, restarted)) {
            phone.dueAt = 30_000
            late.onAlarm()
            assertEquals(AlertTestState.Done(AlertTestReport(alarmMissed = true)), late.state.value)
        }
        assertTrue(delivery.of(IntentKind.ALERT).isEmpty())
        assertFalse(true in saved)
    }

    @Test
    fun `AND-T21 opening the app too soon fails`() = runTest {
        val test = ringing()
        advanceTimeBy(4_900)
        phone.appVisible.value = true
        runCurrent()
        assertEquals(3, delivery.of(IntentKind.ALERT_STOP).size)
        assertEquals(AlertTestState.Done(AlertTestReport(openedTooSoon = true)), test.state.value)
        assertFalse(test.running.value)
        assertFalse(true in saved)
    }

    /** Con un dispositivo abilitato un allarme vero può confondere le risposte (AND-T21 f). */
    @Test
    fun `AND-T21 enabling a device while the questions are open voids the test`() = runTest {
        val test = ringing()
        openApp()
        test.cancel()
        assertEquals(AlertTestState.Idle, test.state.value)
        test.answer(ALL)
        assertFalse(true in saved)
    }

    /** Il processo è terminato durante l'attesa. */
    @Test
    fun `a new process never leaves the alarm behind`() = runTest {
        phone.appVisible.value = false
        newTest().resume() // nessuna prova in attesa
        runCurrent()
        assertEquals("notifica rimasta", listOf(SYSTEM_NOTIFICATION), delivery.of(IntentKind.ALERT_STOP).map { it.channel })
        phone.arm(30_000)
        val early = newTest()
        early.resume()
        runCurrent()
        assertEquals("app nascosta: l'allarme resta", 30_000L, phone.alarm)
        phone.appVisible.value = true
        runCurrent()
        assertNull(phone.alarm)
        assertEquals(AlertTestState.Idle, early.state.value)

        phone.appVisible.value = false
        phone.arm(30_000)
        val missed = newTest()
        missed.resume()
        advanceTimeBy(60_002)
        phone.appVisible.value = true
        runCurrent()
        assertNull(phone.alarm)
        assertEquals(AlertTestState.Done(AlertTestReport(alarmMissed = true)), missed.state.value)
    }

    @Test
    fun `an alarm cancelled while it was on its way does nothing`() = runTest {
        val test = newTest()
        test.start()
        phone.appVisible.value = false
        runCurrent()
        test.cancel()
        test.onAlarm()
        assertEquals(AlertTestState.Idle, test.state.value)
        assertTrue(delivery.sent.isEmpty())
    }

    /** Chi annulla non aspetta una chiamata bloccata; lo stop resta in coda e spegne il suono quando finisce. */
    @Test
    fun `a stuck system call never blocks who cancels`() = runTest {
        val slow = CompletableDeferred<Unit>().also { delivery.slow = it }
        val test = ringing()
        val cancelling = launch { test.cancel() }
        advanceTimeBy(5_100)
        assertTrue(cancelling.isCompleted)
        assertFalse(test.running.value)
        delivery.done.clear()
        slow.complete(Unit)
        runCurrent()
        assertTrue(delivery.done.any { it.kind == IntentKind.ALERT_STOP && it.channel == LOCAL_AUDIO })
    }

    /** Il broadcast ha un limite di tempo: chi attende può rinunciare mentre il servizio parte. */
    @Test
    fun `giving up the wait does not break the test`() = runTest {
        phone.appVisible.value = false
        phone.arm(30_000)
        val service = CompletableDeferred<Unit>().also { phone.service = it }
        val test = newTest()
        val waiting = launch { test.onAlarm() }
        runCurrent()
        assertTrue(waiting.isActive)
        waiting.cancel()
        runCurrent()
        assertTrue(test.running.value)
        service.complete(Unit)
        runCurrent()
        assertEquals(3, delivery.of(IntentKind.ALERT).size)
        openApp()
        assertEquals(AlertTestState.Asking(emptySet()), test.state.value)
    }

    @Test
    fun `AND-T21 obstacles`() {
        val device = DeviceId("dev1")
        val running = EngineSnapshot.STARTING.copy(phase = EnginePhase.RUNNING)
        fun health(vararg blockers: RuntimeBlocker, monitored: Set<DeviceId> = emptySet()) = RuntimeHealthSnapshot(
            ProtectionReadiness.DEGRADED, emptyMap(), blockers.toSet(), monitored, null, MonotonicInstant(BootSessionId("b"), 0),
        )
        assertNull(testObstacle(health(RuntimeBlocker.ALERT_TEST_NOT_PASSED), running))
        assertEquals(TestObstacle.NOT_READY, testObstacle(health(), EngineSnapshot.STARTING))
        assertEquals(TestObstacle.NOT_READY, testObstacle(health().copy(lastRecoveryAt = null), running))
        assertEquals(TestObstacle.MONITORING, testObstacle(health(monitored = setOf(device)), running))
        val expected = mapOf(
            RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING to TestObstacle.BLUETOOTH_PERMISSION,
            RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING to TestObstacle.NOTIFICATIONS,
            RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED to TestObstacle.NOTIFICATIONS,
            RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING to TestObstacle.EXACT_ALARM,
            RuntimeBlocker.ALARM_VOLUME_MUTED to TestObstacle.VOLUME,
        )
        for ((blocker, obstacle) in expected) assertEquals(obstacle, testObstacle(health(blocker), running))
    }
}
