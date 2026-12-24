package org.opennest.nido.runtime.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opennest.adapters.simulator.SimulatedDevice
import org.opennest.adapters.simulator.SimulatorAdapter
import org.opennest.adapters.simulator.SimulatorProfiles
import org.opennest.adapters.simulator.SimulatorVariant
import org.opennest.core.alarm.IncidentLifecycle
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.DeviceId
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.FirmwareInfo
import org.opennest.core.api.LinkCause
import org.opennest.core.api.LoadState
import org.opennest.core.api.ReasonCode
import org.opennest.core.api.PhysicalSignal
import org.opennest.core.api.StateOnConnect
import org.opennest.core.api.UpdateMode
import org.opennest.core.engine.AuditIdentity
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.engine.OpenNestEngine
import org.opennest.core.safety.ProfilePolicy
import org.opennest.nido.runtime.coordinator.MonitoringCoordinator
import org.opennest.nido.runtime.coordinator.PlatformStatus
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic
import org.opennest.nido.runtime.recovery.ConfigResult
import org.opennest.nido.runtime.recovery.DeviceRecord
import org.opennest.nido.runtime.recovery.RuntimeConfigStore
import org.opennest.testfixtures.FixedWallClock
import org.opennest.testfixtures.InMemoryStateStore
import org.opennest.testfixtures.RecordingDelivery
import org.opennest.testfixtures.Synthetic
import org.opennest.testfixtures.VirtualClock
import org.opennest.testfixtures.VirtualScheduler
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Coordinatore, engine e trasporto BLE veri; la radio è finta e il seggiolino è simulato. */
class BleMonitoringTest {
    private val pad = SimulatorProfiles.pad(
        SimulatorVariant("change-read", UpdateMode.ON_CHANGE, StateOnConnect.READ_AVAILABLE, connectSampleFresh = true),
    ).let { it.copy(transportRequirements = it.transportRequirements.copy(livenessProbe = anyCharacteristicOf(it))) }
    private val beat = SimulatorProfiles.pad(SimulatorVariant("beat", UpdateMode.HEARTBEAT, StateOnConnect.HEARTBEAT_ONLY, 50))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val clock = VirtualClock()
    private val scheduler = VirtualScheduler(clock)
    private val store = InMemoryStateStore()
    private val radio = SimulatedRadio(scope)
    private val blockers = MutableStateFlow(emptySet<RuntimeBlocker>())
    private val diagnostics = CopyOnWriteArrayList<RuntimeDiagnostic>()
    private val records = ConcurrentHashMap<DeviceId, DeviceRecord>()
    private val safety = Synthetic.safetyPolicy.copy(
        byProfile = mapOf(
            pad.profileId to ProfilePolicy(emptyMap(), 3_000, 5_000, 2_000),
            beat.profileId to ProfilePolicy(mapOf(PhysicalSignal.SEAT_OCCUPANCY to 300), 3_000, 5_000, 2_000),
        ),
    )
    private val engine = OpenNestEngine(
        scope, clock, FixedWallClock(), scheduler, store, RecordingDelivery(),
        safety, Synthetic.alarmPolicy, AuditIdentity("p", "test"),
    )
    private val transport = BleTransport(
        scope, radio,
        BleTransportPolicy(
            operationTimeoutMs = 300, directTimeoutMs = 300, directAttempts = 2, linkLivenessMs = 200, linkLivenessIdleMs = 1_000,
            heartbeatSilenceMs = mapOf(beat.profileId to 400),
        ),
        safety, { id -> listOf(pad, beat).single { it.profileId == records.getValue(id).profileId } }, engine.snapshot.map { it.sessions.keys }, { System.nanoTime() / 1_000_000 }, {}, diagnostics::add,
    )
    private val runtime = MonitoringCoordinator(
        scope, engine, Config(), Platform(), transport, listOf(SimulatorAdapter(listOf(pad, beat), readIntervalMs = 100)), clock,
        targetSdk = 36, diagnostics::add,
    )

    private fun anyCharacteristicOf(profile: DeviceProfile) = runBlocking {
        SimulatedDevice(profile).connect().services().first().let { CharacteristicRef(it.uuid, it.characteristicUuids.last()) }
    }

    private inner class Config : RuntimeConfigStore {
        private val counters = ConcurrentHashMap<DeviceId, Long>()
        override suspend fun load() = ConfigResult.Loaded(records.values.toList())
        override suspend fun save(device: DeviceRecord) {
            records[device.deviceId] = device
        }
        override suspend fun nextConnectionId(deviceId: DeviceId) = counters.merge(deviceId, 1L, Long::plus)!!
    }

    private inner class Platform : PlatformStatus {
        override val blockers get() = this@BleMonitoringTest.blockers
        override fun refresh() = Unit
    }

    @After
    fun stop() = scope.cancel()

    private suspend fun until(condition: (EngineSnapshot) -> Boolean) = withTimeout(WAIT_MS) { engine.snapshot.first(condition) }

    private suspend fun eventually(condition: () -> Boolean) = withTimeout(WAIT_MS) { while (!condition()) delay(10) }

    private suspend fun untilSeparation() = eventually {
        clock.advance(500)
        scheduler.fireIfDue()
        engine.snapshot.value.openIncidents.any { it.family == RiskFamily.POSSIBLE_SEPARATION }
    }

    private fun device(id: String, load: LoadState = LoadState.LOAD_DETECTED, profile: DeviceProfile = pad): Pair<DeviceId, SimulatedDevice> {
        val deviceId = DeviceId(id)
        val device = SimulatedDevice(profile).also { it.setLoad(load) }
        records[deviceId] = DeviceRecord(deviceId, profile.profileId, true, associationConfirmed = true, firmwareSupported = true)
        radio.place(deviceId, device)
        return deviceId to device
    }

    private fun links() = store.audit.map { it.inputKind }.count { it == "Platform.LinkChanged" }

    private fun occupied(snapshot: EngineSnapshot, id: DeviceId) =
        snapshot.assessments[id]?.reasons?.contains(ReasonCode.OCCUPANCY_OBSERVED) == true

    @Test
    fun `AND-T12 a long loss raises the alarm and the reconnection does not close it`() = runBlocking {
        val (id, _) = device("a")
        runtime.start(null)
        until { id in it.sessions }
        radio.setInRange(id, false)
        untilSeparation()
        assertTrue(RuntimeDiagnostic.LinkEnded(LinkCause.TIMEOUT, 0x08) in diagnostics)
        eventually { radio.attempts.last() } // esauriti i tentativi diretti resta la richiesta persistente
        radio.setInRange(id, true)
        val back = until { s -> occupied(s, id) && s.openIncidents.any { it.lifecycle == IncidentLifecycle.RESOLUTION_PENDING } }
        assertTrue(back.openIncidents.any { it.family == RiskFamily.POSSIBLE_SEPARATION })
        assertTrue(store.audit.flatMap { it.safety }.all { it.rejected == null })
    }

    @Test
    fun `AND-T31c a frozen peripheral does not stay monitored`() = runBlocking {
        val (id, _) = device("a")
        runtime.start(null)
        until { id in it.sessions }
        radio.frozen = true
        eventually { diagnostics.any { it is RuntimeDiagnostic.LinkEnded && it.cause == LinkCause.TIMEOUT } }
        untilSeparation()
    }

    @Test
    fun `AND-T49 a peripheral that reconnects and stays silent raises the alarm`() = runBlocking {
        val (id, device) = device("a", profile = beat)
        val beats = scope.launch { while (true) { device.emitHeartbeat(); delay(50) } }
        runtime.start(null)
        until { id in it.sessions }
        delay(1_000)
        assertTrue("dati regolari: nessuna chiusura", diagnostics.none { it is RuntimeDiagnostic.LinkEnded })
        radio.muted = true
        fun silences() = diagnostics.count { it is RuntimeDiagnostic.HeartbeatSilent }
        eventually { silences() >= 2 } // si riconnette, e tace ancora
        val subscribed = radio.subscriptions.get()
        untilSeparation()
        eventually { radio.subscriptions.get() > subscribed }
        assertTrue("la riconnessione muta non lo chiude", engine.snapshot.value.openIncidents.any { it.family == RiskFamily.POSSIBLE_SEPARATION })
        assertFalse(occupied(engine.snapshot.value, id))
        beats.cancel()
    }

    /** Nido non raccoglie i dati di un firmware che non conosce: il silenzio è il suo, non della periferica. */
    @Test
    fun `AND-T49 an unsupported firmware does not count as silence`() = runBlocking {
        val (id, device) = device("a", profile = beat)
        val beats = scope.launch { while (true) { device.emitHeartbeat(); delay(50) } }
        runtime.start(null)
        until { id in it.sessions }
        device.info = FirmwareInfo(beat.model, "sim-hw-1", "sim-fw-2")
        radio.setInRange(id, false)
        radio.setInRange(id, true)
        eventually { !records.getValue(id).firmwareSupported }
        val ended = diagnostics.count { it is RuntimeDiagnostic.LinkEnded }
        delay(1_500)
        assertEquals("nessuna chiusura", ended, diagnostics.count { it is RuntimeDiagnostic.LinkEnded })
        assertTrue(engine.snapshot.value.openIncidents.none { it.family == RiskFamily.POSSIBLE_SEPARATION })
        radio.frozen = true
        eventually { diagnostics.count { it is RuntimeDiagnostic.LinkEnded } > ended } // ma se muore si rileva
        untilSeparation()
        beats.cancel()
    }

    @Test
    fun `AND-T04 AND-T31a radio off closes the link without waiting for callbacks`() = runBlocking {
        val (id, _) = device("a")
        runtime.start(null)
        until { id in it.sessions }
        val before = links()
        blockers.value = setOf(RuntimeBlocker.BLUETOOTH_OFF)
        until { ReasonCode.RADIO_OFF in it.assessments.getValue(id).reasons }
        eventually { links() > before }
        val attempts = radio.attempts.size
        delay(400)
        assertEquals(attempts, radio.attempts.size)
        // Prima un avviso, poi l'allarme critico: la seduta non risulta mai vuota.
        eventually { engine.snapshot.value.openIncidents.any { it.family == RiskFamily.MONITORING_DEGRADED } }
        assertTrue(engine.snapshot.value.openIncidents.none { it.family == RiskFamily.POSSIBLE_SEPARATION })
        untilSeparation()
        assertTrue(id in engine.snapshot.value.sessions)
        blockers.value = emptySet()
        until { occupied(it, id) && ReasonCode.RADIO_OFF !in it.assessments.getValue(id).reasons }
        assertTrue(radio.attempts.size > attempts)
    }

    @Test
    fun `AND-T14 losing one device does not touch the other`() = runBlocking {
        val (a, _) = device("a")
        val (b, second) = device("b", LoadState.NO_LOAD)
        runtime.start(null)
        until { a in it.sessions }
        radio.setInRange(a, false)
        untilSeparation()
        assertTrue(engine.snapshot.value.openIncidents.all { it.deviceId == a })
        assertFalse(b in engine.snapshot.value.sessions)
        second.setLoad(LoadState.LOAD_DETECTED)
        until { b in it.sessions }
        assertFalse(occupied(engine.snapshot.value, a))
    }

    @Test
    fun `AND-T19 the firmware is read again at every connection`() = runBlocking {
        val (id, device) = device("a")
        runtime.start(null)
        until { id in it.sessions }
        val subscriptions = radio.subscriptions.get()
        assertTrue(subscriptions > 0)
        device.info = FirmwareInfo(pad.model, "sim-hw-1", "sim-fw-2")
        radio.setInRange(id, false)
        radio.setInRange(id, true)
        eventually { diagnostics.any { it is RuntimeDiagnostic.FirmwareUnsupported } }
        eventually { !records.getValue(id).firmwareSupported }
        device.setLoad(LoadState.NO_LOAD)
        delay(300)
        assertEquals("attach non si raccoglie", subscriptions, radio.subscriptions.get())
        assertTrue("la sessione non si chiude", id in engine.snapshot.value.sessions)
    }

    private companion object {
        const val WAIT_MS = 10_000L
    }
}
