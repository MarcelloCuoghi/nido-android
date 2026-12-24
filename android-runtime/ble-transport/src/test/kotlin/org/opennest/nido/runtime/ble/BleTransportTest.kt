package org.opennest.nido.runtime.ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opennest.adapters.simulator.SimulatorProfiles
import org.opennest.adapters.simulator.SimulatorVariant
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.DeviceId
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.LinkCause
import org.opennest.core.api.PhysicalSignal
import org.opennest.core.api.StateOnConnect
import org.opennest.core.api.UpdateMode
import org.opennest.core.safety.ProfilePolicy
import org.opennest.nido.runtime.coordinator.ConnectFailedException
import org.opennest.nido.runtime.coordinator.LinkConnection
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic
import org.opennest.testfixtures.Synthetic

@OptIn(ExperimentalCoroutinesApi::class)
class BleTransportTest {
    private val id = DeviceId("d")
    private val driver = ManualDriver()

    private val diagnostics = mutableListOf<RuntimeDiagnostic>()

    private val beat = profile(UpdateMode.HEARTBEAT, null)
    private val policy = BleTransportPolicy(5_000, 30_000, 2, 60_000, 900_000, mapOf(beat.profileId to 20_000))
    private val safety = Synthetic.safetyPolicy.copy(
        coTravelMinMs = 60_000,
        byProfile = mapOf(beat.profileId to ProfilePolicy(mapOf(PhysicalSignal.SEAT_OCCUPANCY to 15_000), 3_000, 5_000, 2_000)),
    )

    private fun TestScope.transport(profile: DeviceProfile? = null) =
        BleTransport(
            backgroundScope, driver, policy, safety, { profile },
            sessions, { testScheduler.currentTime + suspendedMs }, { wakeUps += it }, diagnostics::add,
        )

    private val sessions = MutableStateFlow(emptySet<DeviceId>())
    private val wakeUps = mutableListOf<Long?>()

    /** Tempo passato con la CPU sospesa: i timer non lo contano. */
    private var suspendedMs = 0L

    private suspend fun TestScope.watched(transport: BleTransport, device: DeviceId = id): Pair<LinkConnection, ManualClient> {
        driver.onOpen = { it.events.onConnection(true, STATUS_OK) }
        val connection = transport.connect(device)
        val client = driver.clients.last()
        client.refuse = null
        launch { connection.link.services() }
        runCurrent()
        client.found()
        runCurrent()
        client.started.clear()
        return connection to client
    }

    /** Come [watched], con le notifiche attive. */
    private suspend fun TestScope.beating(transport: BleTransport, device: DeviceId = id): Pair<LinkConnection, ManualClient> {
        val (connection, client) = watched(transport, device)
        backgroundScope.launch { connection.link.notifications(REF).collect {} }
        runCurrent()
        client.events.onSubscription(REF, STATUS_OK)
        runCurrent()
        return connection to client
    }

    @Test
    fun `AND-025 after a suspension the probe starts at the wake up and finds a frozen peripheral`() = runTest {
        sessions.value = setOf(id)
        val transport = transport(profile(UpdateMode.ON_CHANGE, REF))
        val (connection, client) = watched(transport)
        assertEquals(900_000L, wakeUps.last())
        transport.onWake()
        runCurrent()
        assertTrue("non ancora scaduta", client.started.isEmpty())

        suspendedMs = 900_000
        runCurrent()
        assertTrue("i timer sono fermi", client.started.isEmpty())
        transport.onWake()
        runCurrent()
        assertEquals(listOf("read a"), client.started)
        assertEquals("il prossimo allarme parte da questa prova", 900_000L, wakeUps.last())
        client.events.onRead(REF, byteArrayOf(1), STATUS_OK)
        runCurrent()
        assertEquals("una sola prova, non quelle saltate", listOf("read a"), client.started)
        advanceTimeBy(60_000)
        runCurrent()
        assertFalse("nessun allarme immediato inutile", 0L in wakeUps)
        assertTrue(RuntimeDiagnostic.LivenessProbed(840_000) in diagnostics)
        advanceTimeBy(5_001)
        assertEquals(LinkCause.TIMEOUT, connection.lost.await())
        assertEquals("nessun collegamento da provare", null, wakeUps.last())
    }

    @Test
    fun `AND-025 the end of an old link does not stop the watch of the new one`() = runTest {
        sessions.value = setOf(id)
        val transport = transport(profile(UpdateMode.ON_CHANGE, REF))
        val (old, _) = watched(transport)
        advanceTimeBy(1_000)
        val (current, client) = watched(transport)
        old.close()
        assertEquals(900_000L, wakeUps.last())
        suspendedMs = 900_000
        transport.onWake()
        runCurrent()
        assertEquals(listOf("read a"), client.started)
        current.close()
    }

    @Test
    fun `AND-025 a notification also starts a late probe`() = runTest {
        val (connection, client) = watched(transport(profile(UpdateMode.ON_CHANGE, REF)))
        suspendedMs = 600_000
        client.events.onNotification(OTHER_REF, byteArrayOf(1))
        runCurrent()
        assertEquals(listOf("read a"), client.started)
        connection.close()
    }

    @Test
    fun `AND-025 while the phone is awake every probe moves the alarm forward`() = runTest {
        sessions.value = setOf(id)
        val (connection, client) = watched(transport(profile(UpdateMode.ON_CHANGE, REF)))
        repeat(3) {
            advanceTimeBy(60_000)
            runCurrent()
            client.events.onRead(REF, byteArrayOf(1), STATUS_OK)
            runCurrent()
        }
        assertEquals(List(4) { 900_000L }, wakeUps.filterNotNull())
        connection.close()
    }

    @Test
    fun `AND-025 the phone is woken only during a session and for the earliest probe`() = runTest {
        val transport = transport(profile(UpdateMode.ON_CHANGE, REF))
        val (first, _) = watched(transport)
        advanceTimeBy(10_000)
        val (second, _) = watched(transport, DeviceId("other"))
        assertTrue(wakeUps.all { it == null })

        sessions.value = setOf(id, DeviceId("other"))
        runCurrent()
        assertEquals(890_000L, wakeUps.last())
        first.close()
        assertEquals("resta l'altro", 900_000L, wakeUps.last())
        sessions.value = emptySet()
        runCurrent()
        assertEquals(null, wakeUps.last())
        second.close()
    }

    private fun profile(mode: UpdateMode, probe: CharacteristicRef?): DeviceProfile {
        val variant = SimulatorVariant("test-$mode", mode, StateOnConnect.READ_AVAILABLE, if (mode == UpdateMode.HEARTBEAT) 1_000 else null)
        return SimulatorProfiles.pad(variant).let {
            it.copy(transportRequirements = it.transportRequirements.copy(livenessProbe = probe))
        }
    }

    private suspend fun TestScope.probesOf(profile: DeviceProfile): List<String> {
        driver.onOpen = { it.events.onConnection(true, STATUS_OK) }
        val connection = transport(profile).connect(id)
        val client = driver.clients.last()
        advanceTimeBy(60_001)
        client.found()
        runCurrent()
        return client.started.toList().also { connection.close() }
    }

    @Test
    fun `AND-017 the probe comes from the profile and only for a sensor that reports changes`() = runTest {
        assertEquals(listOf("discover", "read a"), probesOf(profile(UpdateMode.ON_CHANGE, REF)))
        assertEquals(emptyList<String>(), probesOf(profile(UpdateMode.HEARTBEAT, REF)))
        assertEquals(emptyList<String>(), probesOf(profile(UpdateMode.READ_ON_DEMAND, REF)))
        assertTrue(diagnostics.none { it is RuntimeDiagnostic.LivenessUnverified })
    }

    @Test
    fun `an unknown profile is reported and an error leaves nothing open`() = runTest {
        driver.onOpen = { it.events.onConnection(true, STATUS_OK) }
        transport(profile = null).connect(id).close()
        assertTrue(RuntimeDiagnostic.LivenessUnverified(null) in diagnostics)

        val broken = BleTransport(
            backgroundScope, driver, policy, safety, { error("profilo") },
            sessions, { testScheduler.currentTime }, {},
        )
        assertTrue(runCatching { broken.connect(id) }.exceptionOrNull() is IllegalStateException)
        assertTrue(driver.clients.all { it.closed == 1 })
    }

    @Test
    fun `a missing probe is reported`() = runTest {
        val profile = profile(UpdateMode.ON_CHANGE, null)
        assertEquals(emptyList<String>(), probesOf(profile))
        assertTrue(RuntimeDiagnostic.LivenessUnverified(profile.profileId) in diagnostics)
    }

    @Test
    fun `AND-T49 a silent heartbeat link is closed after the limit`() = runTest {
        val (connection, client) = beating(transport(beat))
        repeat(3) {
            advanceTimeBy(19_000)
            client.events.onNotification(OTHER_REF, byteArrayOf(1)) // tace solo il primario, o si perde qualche notifica
        }
        launch { connection.link.read(REF) }
        advanceTimeBy(1_000)
        client.events.onRead(REF, byteArrayOf(1), STATUS_OK)
        advanceTimeBy(19_999)
        assertFalse(connection.lost.isCompleted)
        advanceTimeBy(2)
        assertEquals(LinkCause.TIMEOUT, connection.lost.await())
        assertEquals(1, client.closed)
        assertTrue(RuntimeDiagnostic.HeartbeatSilent(20_000) in diagnostics)
    }

    @Test
    fun `AND-026 a failed answer is not traffic and each link counts from its start`() = runTest {
        val transport = transport(beat)
        val (connection, client) = beating(transport)
        launch { connection.link.read(REF) }
        advanceTimeBy(4_000)
        client.events.onRead(REF, ByteArray(0), 0x85)
        advanceTimeBy(16_001)
        assertTrue(connection.lost.isCompleted)
        assertEquals(LinkCause.TIMEOUT, connection.lost.await())
        val (again, _) = beating(transport)
        advanceTimeBy(19_999)
        assertFalse("non dall'ultimo dato di prima", again.lost.isCompleted)
        again.close()
    }

    @Test
    fun `AND-T49 with the screen off the alarm follows the data and an expired silence closes at the wake up`() = runTest {
        sessions.value = setOf(id)
        val transport = transport(beat)
        val (connection, client) = beating(transport)
        assertEquals("la sottoscrizione anticipa l'allarme", listOf(900_000L, 20_000L), wakeUps.filterNotNull())
        wakeUps.clear()
        advanceTimeBy(500)
        client.events.onNotification(REF, byteArrayOf(1))
        assertTrue("spostamento troppo piccolo", wakeUps.isEmpty())
        advanceTimeBy(5_000)
        client.events.onNotification(REF, byteArrayOf(1))
        assertEquals(listOf(20_000L), wakeUps.filterNotNull())
        advanceTimeBy(500)
        client.events.onNotification(REF, byteArrayOf(1))

        suspendedMs = 19_500 // l'allarme scatta mezzo secondo prima della scadenza vera
        transport.onWake()
        runCurrent()
        assertFalse(connection.lost.isCompleted)
        assertEquals(500L, wakeUps.last())
        suspendedMs = 120_000
        runCurrent()
        assertFalse("i timer sono fermi", connection.lost.isCompleted)
        transport.onWake()
        runCurrent()
        assertEquals(LinkCause.TIMEOUT, connection.lost.await())
        assertTrue(RuntimeDiagnostic.HeartbeatSilent(120_000) in diagnostics)
        assertEquals(null, wakeUps.last())
        assertFalse(0L in wakeUps)
    }

    @Test
    fun `AND-026 without a subscription a read tells a quiet peripheral from a dead one`() = runTest {
        sessions.value = setOf(id)
        val transport = transport(beat)
        val (connection, client) = watched(transport)
        assertEquals("cadenza della prova di vitalità", 900_000L, wakeUps.last())
        launch { connection.link.read(OTHER_REF) }
        runCurrent()
        client.events.onRead(OTHER_REF, byteArrayOf(1), STATUS_OK)
        repeat(3) {
            client.started.clear()
            advanceTimeBy(20_001)
            assertEquals(listOf("read b"), client.started)
            client.events.onRead(OTHER_REF, byteArrayOf(1), STATUS_OK)
            runCurrent()
            assertFalse(connection.lost.isCompleted)
        }
        suspendedMs = 900_000
        transport.onWake()
        runCurrent()
        advanceTimeBy(5_001)
        assertTrue("nessuna risposta", connection.lost.isCompleted)
        assertTrue(diagnostics.any { it is RuntimeDiagnostic.HeartbeatSilent && it.silentMs > 900_000 })
        assertEquals(LinkCause.TIMEOUT, connection.lost.await())
    }

    /** Dopo la fine della sottoscrizione decide la prova: un errore non dimostra nulla, dati arrivati intanto sì. */
    @Test
    fun `AND-T49 after the subscription has ended a failed read closes the link`() = runTest {
        for (dataMeanwhile in listOf(true, false)) {
            val (connection, client) = watched(transport(beat))
            val collecting = backgroundScope.launch { connection.link.notifications(REF).collect {} }
            runCurrent()
            client.events.onSubscription(REF, STATUS_OK)
            launch { connection.link.read(OTHER_REF) }
            runCurrent()
            client.events.onRead(OTHER_REF, byteArrayOf(1), STATUS_OK)
            collecting.cancel()
            runCurrent()
            client.events.onSubscription(REF, STATUS_OK)
            runCurrent()
            client.started.clear()
            advanceTimeBy(20_001)
            assertEquals(listOf("read b"), client.started)
            if (dataMeanwhile) client.events.onNotification(REF, byteArrayOf(1))
            client.events.onRead(OTHER_REF, ByteArray(0), 0x85)
            runCurrent()
            assertEquals(!dataMeanwhile, connection.lost.isCompleted)
            connection.close()
        }
    }

    /** La sottoscrizione è stata rifiutata o è finita: senza una lettura riuscita vale il silenzio. */
    @Test
    fun `AND-026 a link without data and without a known read is closed`() = runTest {
        val (connection, _) = watched(transport(beat))
        advanceTimeBy(20_001)
        assertTrue(connection.lost.isCompleted)
    }

    @Test
    fun `AND-026 while subscribed a silence closes without a read`() = runTest {
        val (connection, client) = beating(transport(beat))
        launch { connection.link.read(OTHER_REF) }
        runCurrent()
        client.events.onRead(OTHER_REF, byteArrayOf(1), STATUS_OK)
        client.started.clear()
        advanceTimeBy(20_001)
        assertTrue(connection.lost.isCompleted)
        assertTrue(client.started.none { it.startsWith("read") })
    }

    @Test
    fun `AND-026 the alarm moves back for a device that expires sooner`() = runTest {
        val other = DeviceId("other")
        sessions.value = setOf(id, other)
        val profiles = mapOf(id to profile(UpdateMode.ON_CHANGE, REF), other to beat)
        val transport = BleTransport(
            backgroundScope, driver, policy, safety, profiles::get, sessions, { testScheduler.currentTime }, { wakeUps += it },
        )
        val (first, _) = watched(transport)
        val (second, _) = beating(transport, other)
        assertEquals(listOf(900_000L, 20_000L), wakeUps.filterNotNull())
        second.close()
        assertEquals(900_000L, wakeUps.last())
        first.close()
    }

    @Test
    fun `AND-026 an invalid limit does not connect`() = runTest {
        fun limit(silence: Long?, coTravelMs: Long = 60_000) = runCatching {
            heartbeatSilenceOf(
                beat, policy.copy(heartbeatSilenceMs = silence?.let { mapOf(beat.profileId to it) }.orEmpty()), safety.copy(coTravelMinMs = coTravelMs),
            )
        }.getOrNull()
        assertTrue(runCatching { heartbeatSilenceOf(beat, policy.copy(operationTimeoutMs = 20_001), safety) }.isFailure)
        assertEquals(15_000L, limit(15_000))
        assertEquals(20_000L, limit(20_000))
        for (invalid in listOf(limit(14_999), limit(20_001), limit(null), limit(18_000, coTravelMs = 18_000))) assertEquals(null, invalid)
        assertEquals(null, heartbeatSilenceOf(profile(UpdateMode.ON_CHANGE, REF), policy, safety))

        val broken = BleTransport(backgroundScope, driver, policy.copy(heartbeatSilenceMs = emptyMap()), safety, { beat }, sessions, { 0 }, {})
        assertTrue(runCatching { broken.connect(id) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(driver.clients.isEmpty())
    }

    @Test
    fun `AND-019 after the direct attempts the request stays open without a limit`() = runTest {
        val transport = transport()
        repeat(2) {
            val failure = runCatching { transport.connect(id) }.exceptionOrNull()
            assertEquals(LinkCause.TIMEOUT, (failure as ConnectFailedException).linkCause)
        }
        assertEquals(60_000L, testScheduler.currentTime)
        val waiting = async { transport.connect(id) }
        advanceTimeBy(24 * 3_600_000L)
        assertFalse(waiting.isCompleted)
        assertEquals(listOf(false, false, true), driver.clients.map { it.autoConnect })
        assertEquals(listOf(1, 1, 0), driver.clients.map { it.closed })

        driver.clients.last().events.onConnection(true, STATUS_OK)
        val connection = waiting.await()
        assertFalse(connection.lost.isCompleted)
        connection.close()
        connection.close()
        assertEquals(1, driver.clients.last().closed)

        // Dopo una connessione riuscita si riparte dai tentativi diretti.
        val again = launch { transport.connect(id) }
        runCurrent()
        assertFalse(driver.clients.last().autoConnect)
        again.cancel()
        runCurrent()
        assertEquals(1, driver.clients.last().closed)
    }

    @Test
    fun `a failed attempt and a late callback leave nothing open`() = runTest {
        val transport = transport()
        driver.onOpen = { it.events.onConnection(false, 0x85) } // prima ancora che `open` ritorni
        assertTrue(runCatching { transport.connect(id) }.exceptionOrNull() is ConnectFailedException)
        assertEquals(1, driver.clients.single().closed)
        driver.clients.single().events.onConnection(true, STATUS_OK)
        assertEquals(1, driver.clients.single().closed)

        driver.onOpen = { it.events.onConnection(true, STATUS_OK) }
        val connection = transport.connect(id)
        assertFalse(connection.lost.isCompleted)
        connection.close()
        assertEquals(1, driver.clients.last().closed)
    }

    @Test
    fun `a link that is already over is a failed attempt`() = runTest {
        val transport = transport()
        driver.onOpen = {
            it.events.onConnection(true, STATUS_OK)
            it.events.onConnection(false, 0x08)
        }
        val failure = runCatching { transport.connect(id) }.exceptionOrNull()
        assertEquals(LinkCause.TIMEOUT, (failure as ConnectFailedException).linkCause)
        assertEquals(1, driver.clients.single().closed)
    }

    @Test
    fun `an attempt that cannot start counts as failed`() = runTest {
        val transport = transport()
        driver.onOpen = { error("radio") }
        repeat(2) { assertTrue(runCatching { transport.connect(id) }.exceptionOrNull() is IllegalStateException) }
        val _ = runCatching { transport.connect(id) }
        assertEquals(listOf(false, false, true), driver.clients.map { it.autoConnect })
    }

    @Test
    fun `cancelling is not a failed attempt and other devices do not count`() = runTest {
        val transport = transport()
        repeat(5) {
            launch { transport.connect(id) }.also { attempt ->
                runCurrent()
                attempt.cancel()
                runCurrent()
            }
        }
        assertTrue(driver.clients.all { !it.autoConnect && it.closed == 1 })
        repeat(2) { val _ = runCatching { transport.connect(id) } }
        launch { transport.connect(DeviceId("other")) }.also {
            runCurrent()
            assertFalse(driver.clients.last().autoConnect)
            it.cancel()
        }
    }
}
