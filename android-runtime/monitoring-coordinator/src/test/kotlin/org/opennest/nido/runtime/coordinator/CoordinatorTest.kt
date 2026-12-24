package org.opennest.nido.runtime.coordinator

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opennest.adapters.simulator.SimulatedDevice
import org.opennest.adapters.simulator.SimulatorAdapter
import org.opennest.adapters.simulator.SimulatorProfiles
import org.opennest.adapters.simulator.SimulatorVariant
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.AdapterEvent
import org.opennest.core.api.DeviceAdapter
import org.opennest.core.api.DeviceId
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.FirmwareInfo
import org.opennest.core.api.GattFailure
import org.opennest.core.api.GattLink
import org.opennest.core.api.LoadState
import org.opennest.core.api.MonitoringClass
import org.opennest.core.api.ReasonCode
import org.opennest.core.api.RecoveryGap
import org.opennest.core.api.StateOnConnect
import org.opennest.core.api.TerminationCause
import org.opennest.core.api.UpdateMode
import org.opennest.core.engine.AuditIdentity
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.engine.LoadResult
import org.opennest.core.engine.OpenNestEngine
import org.opennest.core.safety.ProfilePolicy
import org.opennest.nido.runtime.simulated.SimulatedTransport
import org.opennest.testfixtures.FixedWallClock
import org.opennest.testfixtures.InMemoryStateStore
import org.opennest.testfixtures.RecordingDelivery
import org.opennest.testfixtures.Synthetic
import org.opennest.testfixtures.VirtualClock
import org.opennest.testfixtures.VirtualScheduler
import java.util.concurrent.CopyOnWriteArrayList

/** Coordinatore ed engine veri, con dispositivi simulati: nessun sensore e nessun telefono reale. */
class CoordinatorTest {
    private val pad = SimulatorProfiles.pad(
        SimulatorVariant("change-read", UpdateMode.ON_CHANGE, StateOnConnect.READ_AVAILABLE, connectSampleFresh = true),
    )
    private val clock = VirtualClock()
    private val store = InMemoryStateStore()
    private val config = FakeConfig()
    private val platform = FakePlatform()
    private val transport = SimulatedTransport()
    private val simulator: DeviceAdapter = SimulatorAdapter(listOf(pad), readIntervalMs = 100)
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun stop() = scopes.forEach { it.cancel() }

    /** Un processo: gli store restano, il resto no. */
    private inner class Run(store: InMemoryStateStore = this@CoordinatorTest.store, adapter: DeviceAdapter = simulator) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        val scheduler = VirtualScheduler(clock)
        val delivery = RecordingDelivery()
        val diagnostics = CopyOnWriteArrayList<RuntimeDiagnostic>()
        val engine = OpenNestEngine(
            scope, clock, FixedWallClock(), scheduler, store, delivery,
            Synthetic.safetyPolicy.copy(byProfile = mapOf(pad.profileId to ProfilePolicy(emptyMap(), 3_000, 5_000, 2_000))),
            Synthetic.alarmPolicy, AuditIdentity("p", "test"),
        )
        val runtime = MonitoringCoordinator(
            scope, engine, config, platform, transport, listOf(adapter), clock, targetSdk = 36, diagnostics::add,
        )

        suspend fun until(condition: (EngineSnapshot) -> Boolean): EngineSnapshot =
            withTimeout(WAIT_MS) { engine.snapshot.first(condition) }

        suspend fun untilHealth(condition: (RuntimeHealthSnapshot) -> Boolean): RuntimeHealthSnapshot =
            withTimeout(WAIT_MS) { runtime.health.first(condition) }

        fun kill() = scope.cancel()
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { block() }

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(WAIT_MS) { while (!condition()) delay(10) }

    private fun kinds() = store.audit.map { it.inputKind }

    /** Dispositivo già configurato e abilitato, connesso, con la seduta occupata. */
    private suspend fun Run.inSession(device: SimulatedDevice = SimulatedDevice(pad)): DeviceId {
        val id = config.preset("dev1", pad.profileId)
        device.setLoad(LoadState.LOAD_DETECTED)
        transport.place(id, device)
        runtime.start(null)
        until { id in it.sessions }
        return id
    }

    // --- Associazione e abilitazione ---

    @Test
    fun `AND-T23 enabling without an association is rejected`() = test {
        val run = Run()
        run.runtime.start(null)
        assertEquals(ProtectionReadiness.NOT_CONFIGURED, run.untilHealth { it.readiness != ProtectionReadiness.UNAVAILABLE }.readiness)
        val rejected = EnableResult.Rejected(setOf(RuntimeBlocker.DEVICE_NOT_ASSOCIATED))
        assertEquals(rejected, run.runtime.enableMonitoring(DeviceId("nobody")))

        val id = run.runtime.associate(pad.profileId)
        assertEquals(rejected, run.runtime.enableMonitoring(id).let { r ->
            EnableResult.Rejected((r as EnableResult.Rejected).blockers - RuntimeBlocker.FIRMWARE_UNSUPPORTED)
        })
        val health = run.untilHealth { id in it.deviceReadiness }
        assertEquals(ProtectionReadiness.SETUP_REQUIRED, health.readiness)
        assertEquals(ProtectionReadiness.SETUP_REQUIRED, health.deviceReadiness[id])
        assertFalse(config.devices.getValue(id).monitoringEnabled)
    }

    @Test
    fun `AND-T47 only the state change of the same device confirms it`() = test {
        val run = Run()
        run.runtime.start(null)
        val first = run.runtime.associate(pad.profileId)
        val second = run.runtime.associate(pad.profileId)
        assertNotEquals(first, second)
        val seats = listOf(first, second).associateWith { SimulatedDevice(pad).also { d -> d.setLoad(LoadState.NO_LOAD) } }
        seats.forEach(transport::place)

        val confirmation = async { run.runtime.confirmAssociation(first) }
        eventually { transport.connections == 1 }
        seats.getValue(second).setLoad(LoadState.LOAD_DETECTED)
        seats.getValue(second).setLoad(LoadState.NO_LOAD)
        assertNull(withTimeoutOrNull(300) { confirmation.await() })
        assertTrue(run.runtime.enableMonitoring(first) is EnableResult.Rejected)

        eventually { run.runtime.health.value.lastSensorObservationAt != null }
        seats.getValue(first).setLoad(LoadState.LOAD_DETECTED)
        assertNull("posato ma non tolto", withTimeoutOrNull(300) { confirmation.await() })
        seats.getValue(first).setLoad(LoadState.NO_LOAD)
        assertTrue(withTimeout(WAIT_MS) { confirmation.await() })
        assertEquals(EnableResult.Enabled, run.runtime.enableMonitoring(first))
        assertTrue(run.runtime.enableMonitoring(second) is EnableResult.Rejected)
        assertTrue(run.engine.snapshot.value.sessions.isEmpty())
    }

    @Test
    fun `a cancelled confirmation can be repeated`() = test {
        val run = Run()
        run.runtime.start(null)
        val id = run.runtime.associate(pad.profileId)
        val attempt = launch { run.runtime.confirmAssociation(id) }
        delay(50)
        attempt.cancelAndJoin()
        val device = SimulatedDevice(pad).also { it.setLoad(LoadState.LOAD_DETECTED) }
        transport.place(id, device)
        val again = async { run.runtime.confirmAssociation(id) }
        eventually { run.runtime.health.value.lastSensorObservationAt != null }
        device.setLoad(LoadState.NO_LOAD)
        assertTrue(withTimeout(WAIT_MS) { again.await() })
    }

    @Test
    fun `a blocker under DEGRADED rejects the activation and saves nothing`() = test {
        val id = config.preset("dev1", pad.profileId, enabled = false)
        platform.blockers.value = setOf(RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED, RuntimeBlocker.ALERT_TEST_NOT_PASSED)
        val run = Run()
        run.runtime.start(null)
        assertEquals(EnableResult.Rejected(setOf(RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED)), run.runtime.enableMonitoring(id))
        assertFalse(config.devices.getValue(id).monitoringEnabled)

        platform.blockers.value = setOf(RuntimeBlocker.ALERT_TEST_NOT_PASSED, RuntimeBlocker.TRAVEL_CONTEXT_UNAVAILABLE)
        assertEquals(EnableResult.Degraded(setOf(RuntimeBlocker.ALERT_TEST_NOT_PASSED)), run.runtime.enableMonitoring(id))
        assertTrue(config.devices.getValue(id).monitoringEnabled)
    }

    // --- Sessione e collegamento ---

    @Test
    fun `AND-022 a session with a simulated device is only experimental`() = test {
        val run = Run()
        val id = run.inSession()
        // Engine e configurazione arrivano in parallelo: si aspettano entrambi.
        val health = run.untilHealth { it.readiness == ProtectionReadiness.EXPERIMENTAL_ACTIVE && it.lastSensorObservationAt != null }
        assertEquals(setOf(id), health.monitoredDeviceIds)
        assertEquals(clock.now(), health.lastSensorObservationAt)
        assertTrue(store.audit.flatMap { it.safety }.all { it.rejected == null })
    }

    @Test
    fun `AND-016 monitoring resumes after the process dies`() = test {
        val first = Run()
        val id = first.inSession()
        first.kill()
        val second = Run()
        second.runtime.start(RecoveryGap(TerminationCause.USER_REQUESTED, "USER_REQUESTED"))
        second.until { s -> s.assessments[id]?.reasons?.contains(ReasonCode.OCCUPANCY_OBSERVED) == true && id in s.sessions }
        assertTrue(store.audit.flatMap { it.safety }.all { it.rejected == null }) // connectionId sempre crescente
    }

    @Test
    fun `losing the device raises the critical alarm and coming back does not close it`() = test {
        val run = Run()
        val id = run.inSession()
        transport.setInRange(id, false)
        withTimeout(WAIT_MS) {
            while (run.engine.snapshot.value.openIncidents.none { it.family == RiskFamily.POSSIBLE_SEPARATION }) {
                clock.advance(1_000)
                run.scheduler.fireIfDue()
                delay(10)
            }
        }
        run.untilHealth { it.readiness == ProtectionReadiness.DEGRADED }
        val before = transport.connections
        transport.setInRange(id, true)
        eventually { transport.connections > before }
        run.until { it.assessments[id]?.reasons?.contains(ReasonCode.OCCUPANCY_OBSERVED) == true }
        assertTrue(run.engine.snapshot.value.openIncidents.any { it.family == RiskFamily.POSSIBLE_SEPARATION })
    }

    @Test
    fun `AND-018 conditions reach the core before the link`() = test {
        val run = Run()
        val id = run.inSession()
        val from = kinds().size
        val before = transport.connections
        platform.blockers.value = setOf(RuntimeBlocker.BLUETOOTH_OFF)
        eventually { "Platform.LinkChanged" in kinds().drop(from) }
        assertEquals(listOf("Platform.ConditionsChanged", "Platform.LinkChanged"), kinds().drop(from).filter { it.startsWith("Platform") })
        assertTrue(ReasonCode.RADIO_OFF in run.until { ReasonCode.RADIO_OFF in it.assessments.getValue(id).reasons }.assessments.getValue(id).reasons)
        assertEquals(ProtectionReadiness.UNAVAILABLE, run.untilHealth { it.readiness == ProtectionReadiness.UNAVAILABLE }.readiness)
        delay(400)
        assertEquals("nessun tentativo a radio spenta", before, transport.connections)
        platform.blockers.value = emptySet()
        eventually { transport.connections > before }
    }

    @Test
    fun `an adapter that stops while connected does not freeze the last value`() = test {
        val stopping = object : DeviceAdapter by simulator {
            override fun attach(deviceId: DeviceId, profile: DeviceProfile, link: GattLink): Flow<AdapterEvent> =
                simulator.attach(deviceId, profile, link).take(1)
        }
        Run(adapter = stopping).inSession()
        eventually { transport.connections >= 3 }
    }

    @Test
    fun `the wait between attempts grows up to a limit and varies`() {
        assertEquals(listOf(250L, 500L, 1_000L), (0..2).map { DeviceConnection.retryDelayMs(it, 0.0) })
        assertEquals(30_000L, DeviceConnection.retryDelayMs(1_000, 0.0))
        assertEquals(37_500L, DeviceConnection.retryDelayMs(1_000, 1.0))
    }

    // --- Firmware ---

    @Test
    fun `AND-T19 an unsupported firmware stops the readings`() = test {
        val run = Run()
        val id = config.preset("dev1", pad.profileId)
        val device = SimulatedDevice(pad, FirmwareInfo(pad.model, "sim-hw-1", "sim-fw-2"))
        device.setLoad(LoadState.LOAD_DETECTED)
        transport.place(id, device)
        run.runtime.start(null)
        val health = run.untilHealth { RuntimeBlocker.FIRMWARE_UNSUPPORTED in it.blockers }
        assertEquals(ProtectionReadiness.UNAVAILABLE, health.readiness)
        run.until { it.assessments[id]?.monitoringClass == MonitoringClass.RESEARCH_ONLY }
        assertNull(run.runtime.health.value.lastSensorObservationAt)
        // Il salvataggio segue l'engine: si aspetta.
        eventually { !config.devices.getValue(id).firmwareSupported }

        // Alla connessione successiva il firmware si rilegge.
        device.info = FirmwareInfo(pad.model, "sim-hw-1", "sim-fw-1")
        transport.setInRange(id, false)
        transport.setInRange(id, true)
        run.until { id in it.sessions }
        eventually { config.devices.getValue(id).firmwareSupported }
    }

    @Test
    fun `a failed firmware read or a lost link is not an unsupported firmware`() = test {
        val run = Run()
        val id = config.preset("dev1", pad.profileId)
        val device = SimulatedDevice(pad).also { it.setLoad(LoadState.LOAD_DETECTED) }
        device.failInfoReads(GattFailure.BUSY)
        transport.place(id, device)
        run.runtime.start(null)
        eventually { transport.connections == 1 }
        transport.setInRange(id, false)
        transport.setInRange(id, true)
        eventually { transport.connections == 2 }
        delay(200)
        device.failInfoReads(null)
        run.until { id in it.sessions }
        assertTrue(run.diagnostics.none { it is RuntimeDiagnostic.FirmwareUnsupported })
    }

    // --- Configurazione illeggibile ---

    @Test
    fun `an unreadable configuration is not an empty one`() = test {
        val id = config.preset("dev1", pad.profileId)
        config.onLoad = { error("disco") }
        val lost = InMemoryStateStore(LoadResult.Unreadable(null, "ref"))
        val run = Run(store = lost)
        run.runtime.start(null)
        assertEquals(ProtectionReadiness.UNAVAILABLE, run.runtime.health.value.readiness)
        assertTrue(lost.audit.none { it.inputKind == "ConfigurationCompleted" })
        assertTrue(run.engine.snapshot.value.stateLost)

        config.onLoad = {}
        run.runtime.reconcile(RecoveryReason.USER_OPENED_APP)
        run.until { id in it.sessions && !it.stateLost } // sessione presunta (H-30)
    }

    @Test
    fun `a saved alarm restarts even if the configuration hangs`() = test {
        val first = Run()
        val id = first.inSession()
        transport.setInRange(id, false)
        withTimeout(WAIT_MS) {
            while (first.delivery.executed.none { it.continuous }) {
                clock.advance(1_000)
                first.scheduler.fireIfDue()
                delay(10)
            }
        }
        first.kill()
        config.onLoad = { awaitCancellation() }
        val second = Run()
        val start = launch { second.runtime.start(RecoveryGap(TerminationCause.CRASH, null)) }
        eventually { second.delivery.executed.any { it.continuous } }
        start.cancelAndJoin()
    }

    // --- Disattivazione ---

    @Test
    fun `disabling during a session needs a risk review`() = test {
        val run = Run()
        val id = run.inSession()
        assertEquals(DisableResult.RequiresRiskReview(emptySet(), sessionOpen = true), run.runtime.disableMonitoring(id))
        assertTrue(config.devices.getValue(id).monitoringEnabled)
        assertTrue(id in run.engine.snapshot.value.sessions)

        assertEquals(DisableResult.Disabled, run.runtime.disableMonitoring(id, riskReviewConfirmed = true))
        assertFalse(config.devices.getValue(id).monitoringEnabled)
        // Il collegamento si chiude dopo il `Configure` (RFC-007 §4.3); le ricevute degli avvisi arrivano in qualunque momento.
        eventually { kinds().count { it == "Configure" } == 2 && "Platform.LinkChanged" in kinds().takeLastWhile { it != "Configure" } }
        assertTrue(run.engine.snapshot.value.openIncidents.isEmpty())
        assertEquals(ProtectionReadiness.SETUP_REQUIRED, run.untilHealth { it.monitoredDeviceIds.isEmpty() }.readiness)
    }

    @Test
    fun `monitoring stays enabled if the choice cannot be saved`() = test {
        val run = Run()
        val id = run.inSession()
        config.onSave = { error("disco pieno") }
        val failure = runCatching { run.runtime.disableMonitoring(id, riskReviewConfirmed = true) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        run.until { it.assessments[id]?.reasons?.contains(ReasonCode.MONITORING_DISABLED) == false }
        run.untilHealth { it.monitoredDeviceIds == setOf(id) }
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
