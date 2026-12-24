package org.opennest.nido.runtime.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.GattFailure
import org.opennest.core.api.GattResult
import org.opennest.core.api.LinkCause
import org.opennest.core.api.WriteMode
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostics

@OptIn(ExperimentalCoroutinesApi::class)
class GattSessionTest {
    private val events = mutableListOf<RuntimeDiagnostic>()
    private val ended get() = events.filterIsInstance<RuntimeDiagnostic.LinkEnded>().map { it.cause to it.platformStatus }

    private fun TestScope.session(): Pair<GattSession, ManualClient> {
        val session = GattSession(backgroundScope, TIMEOUT, events::add)
        val client = ManualClient(false, session)
        session.opened(client)
        session.onConnection(true, STATUS_OK)
        return session to client
    }

    /** Servizi già scoperti. */
    private suspend fun TestScope.ready(): Pair<GattSession, ManualClient> {
        val (session, client) = session()
        val services = async { session.services() }
        runCurrent()
        client.found()
        assertEquals(1, services.await().size)
        client.started.clear()
        return session to client
    }

    private fun failure(result: GattResult<*>) = (result as GattResult.Failed).reason

    @Test
    fun `operations run one at a time and in order`() = runTest {
        val (session, client) = session()
        val a = async { session.read(REF) }
        val b = async { session.write(OTHER_REF, byteArrayOf(1), WriteMode.WITH_RESPONSE) }
        runCurrent()
        assertEquals(listOf("discover"), client.started)
        client.found()
        runCurrent()
        assertEquals(listOf("discover", "read a"), client.started)
        client.events.onRead(REF, byteArrayOf(7), STATUS_OK)
        assertArrayEquals(byteArrayOf(7), (a.await() as GattResult.Ok).value)
        runCurrent()
        assertEquals(listOf("discover", "read a", "write b"), client.started)
        client.events.onWrite(OTHER_REF, STATUS_OK)
        assertTrue(b.await() is GattResult.Ok)
    }

    /** Prova di vitalità e adattatore possono scrivere lo stesso UUID in modi diversi. */
    @Test
    fun `the spelling of a uuid does not lose notifications`() = runTest {
        val (session, client) = ready()
        val lower = CharacteristicRef("0000abca-1111-2222-3333-444455556666", "0000abcb-1111-2222-3333-444455556666")
        val upper = CharacteristicRef(lower.serviceUuid.uppercase(), lower.characteristicUuid.uppercase())
        val values = async { session.notifications(upper).toList() }
        runCurrent()
        client.events.onSubscription(lower, STATUS_OK)
        val read = async { session.read(lower) }
        runCurrent()
        client.events.onRead(lower, byteArrayOf(1), STATUS_OK)
        assertTrue(read.await() is GattResult.Ok)
        client.events.onNotification(lower, byteArrayOf(2))
        client.events.onConnection(false, 0x08)
        assertEquals(1, values.await().size)
    }

    @Test
    fun `an unrelated callback does not complete the operation`() = runTest {
        val (session, client) = ready()
        val read = async { session.read(REF) }
        runCurrent()
        client.events.onRead(OTHER_REF, byteArrayOf(1), STATUS_OK)
        client.events.onWrite(REF, STATUS_OK)
        runCurrent()
        assertFalse(read.isCompleted)
        client.events.onRead(REF, byteArrayOf(2), STATUS_OK)
        assertArrayEquals(byteArrayOf(2), (read.await() as GattResult.Ok).value)
    }

    @Test
    fun `an operation without an answer closes the link`() = runTest {
        val (session, client) = ready()
        val first = async { session.read(REF) }
        val second = async { session.read(OTHER_REF) }
        assertEquals(GattFailure.TIMEOUT, failure(first.await()))
        assertEquals(TIMEOUT, testScheduler.currentTime)
        assertEquals(GattFailure.LINK_LOST, failure(second.await()))
        assertEquals(LinkCause.TIMEOUT, session.lost.await())
        assertEquals(1, client.closed)
        assertEquals(listOf("read a"), client.started)
        client.events.onRead(REF, byteArrayOf(1), STATUS_OK) // in ritardo: nessun effetto
        assertEquals(listOf(LinkCause.TIMEOUT to null), ended)
    }

    @Test
    fun `giving up a running operation does not free the queue`() = runTest {
        val (session, client) = ready()
        val abandoned = launch { session.read(REF) }
        runCurrent()
        val waiting = launch { session.read(OTHER_REF) }
        val next = async { session.write(REF, byteArrayOf(1), WriteMode.WITHOUT_RESPONSE) }
        runCurrent()
        abandoned.cancel()
        waiting.cancel() // non è ancora partita: non parte più
        runCurrent()
        assertEquals(listOf("read a"), client.started)
        client.events.onRead(REF, byteArrayOf(1), STATUS_OK)
        runCurrent()
        assertEquals(listOf("read a", "write a"), client.started)
        client.events.onWrite(REF, STATUS_OK)
        assertTrue(next.await() is GattResult.Ok)
    }

    @Test
    fun `a refused or failed operation leaves the link open`() = runTest {
        val (session, client) = ready()
        client.refuse = GattFailure.BUSY
        assertEquals(GattFailure.BUSY, failure(session.read(REF)))
        client.refuse = null
        val read = async { session.read(REF) }
        runCurrent()
        client.events.onRead(REF, ByteArray(0), 0x05)
        assertEquals(GattResult.Failed(GattFailure.NOT_PERMITTED, 0x05), read.await())
        assertFalse(session.lost.isCompleted)
    }

    @Test
    fun `losing the link ends operations and notifications without errors`() = runTest {
        val (session, client) = ready()
        val values = async { session.notifications(REF).toList() }
        runCurrent()
        client.events.onNotification(REF, byteArrayOf(1)) // prima della conferma del CCCD
        client.events.onSubscription(REF, STATUS_OK)
        client.events.onNotification(REF, byteArrayOf(2))
        client.events.onNotification(OTHER_REF, byteArrayOf(9))
        val read = async { session.read(REF) }
        runCurrent()
        client.events.onConnection(false, 0x08)
        client.events.onConnection(false, 0x13)
        client.events.onNotification(REF, byteArrayOf(3))
        assertEquals(GattFailure.LINK_LOST, failure(read.await()))
        assertEquals(listOf(1, 2), values.await().map { it.single().toInt() })
        assertEquals(LinkCause.TIMEOUT, session.lost.await())
        assertEquals(listOf(LinkCause.TIMEOUT to 0x08), ended)
        assertEquals(GattFailure.LINK_LOST, failure(session.read(REF)))
        assertTrue(session.services().isEmpty())
        assertTrue(session.notifications(REF).toList().isEmpty())
        assertEquals(1, client.closed)
    }

    @Test
    fun `a failed subscription is an error and not an end`() = runTest {
        val (session, client) = ready()
        val values = async { runCatching { session.notifications(REF).toList() } }
        runCurrent()
        client.events.onSubscription(REF, 0x03)
        assertTrue(values.await().exceptionOrNull() is GattSubscriptionException)
        assertFalse(session.lost.isCompleted)
    }

    @Test
    fun `stopping the collection turns the notifications off unless they are wanted again`() = runTest {
        val (session, client) = ready()
        val first = launch { session.notifications(REF).collect {} }
        runCurrent()
        client.events.onSubscription(REF, STATUS_OK)
        first.cancel()
        runCurrent()
        assertEquals(listOf("notify a true", "notify a false"), client.started)
        client.events.onSubscription(REF, STATUS_OK)

        val busy = launch { session.read(OTHER_REF) }
        val second = launch { session.notifications(REF).collect {} }
        runCurrent()
        second.cancel()
        runCurrent()
        launch { session.notifications(REF).collect {} }.also { third ->
            runCurrent()
            client.started.clear()
            client.events.onRead(OTHER_REF, ByteArray(0), STATUS_OK)
            runCurrent()
            assertEquals(listOf("notify a true"), client.started)
            third.cancel()
        }
        busy.join()
        session.close()
    }

    @Test
    fun `services changed after the discovery close the link, during it repeat the discovery`() = runTest {
        val (session, client) = session()
        val services = async { session.services() }
        runCurrent()
        client.events.onServicesChanged()
        client.found()
        runCurrent()
        assertEquals(listOf("discover", "discover"), client.started)
        assertFalse(services.isCompleted)
        client.found()
        assertEquals(1, services.await().size)
        client.events.onServicesChanged()
        assertEquals(LinkCause.REQUESTED, session.lost.await())
    }

    @Test
    fun `a failed discovery closes the link`() = runTest {
        val (session, client) = session()
        val read = async { session.read(REF) }
        runCurrent()
        client.events.onServices(emptyList(), 0x81)
        assertTrue(read.await() is GattResult.Failed)
        assertEquals(LinkCause.DEVICE_ERROR, session.lost.await())
        assertEquals(1, client.closed)
    }

    @Test
    fun `AND-T31c a peripheral that stops answering is found by the probe`() = runTest {
        val (session, client) = ready()
        session.watch(REF, 1_000, { testScheduler.currentTime }) {}
        repeat(3) {
            advanceTimeBy(1_000)
            runCurrent()
            client.events.onRead(REF, byteArrayOf(1), STATUS_OK)
            runCurrent()
        }
        assertFalse(session.lost.isCompleted)
        advanceTimeBy(1_000 + TIMEOUT + 1)
        assertEquals(LinkCause.TIMEOUT, session.lost.await())
        assertEquals(4, client.started.size)
        runCurrent()
        assertEquals("nessuna prova dopo la fine", 0, backgroundScope.coroutineContext.job.children.count { it.isActive })
    }

    @Test
    fun `AND-017 the time spent in the queue does not delay the next probe`() = runTest {
        val (session, client) = ready()
        session.watch(OTHER_REF, 1_000, { testScheduler.currentTime }) {}
        val read = async { session.read(REF) }
        advanceTimeBy(1_600)
        client.events.onRead(REF, byteArrayOf(1), STATUS_OK)
        read.await()
        runCurrent()
        client.events.onRead(OTHER_REF, byteArrayOf(1), STATUS_OK)
        advanceTimeBy(401) // 2 001 ms dall'inizio: la prima prova era partita a 1 000
        assertEquals(listOf("read a", "read b", "read b"), client.started)
        session.close()
    }

    @Test
    fun `an exception from the radio closes the link and not the runtime`() = runBlocking {
        val process = CoroutineScope(Job() + Dispatchers.Default)
        val session = GattSession(process, TIMEOUT) {
            events += it
            error("diagnostica")
        }
        val radio = ManualClient(false, session)
        session.opened(object : GattClient by radio {
            override fun discoverServices(): GattFailure? = throw IllegalStateException("stack caduto")
        })
        assertTrue(session.read(REF) is GattResult.Failed)
        assertEquals(LinkCause.TIMEOUT, session.lost.await())
        assertTrue(process.isActive)
        assertEquals(1, radio.closed)
        assertTrue(RuntimeDiagnostic.GattOperationFailed("IllegalStateException") in events)
        process.coroutineContext.job.cancel()
    }

    @Test
    fun `a missing permission is a failed operation`() = runTest {
        val session = GattSession(backgroundScope, TIMEOUT, RuntimeDiagnostics.NONE)
        session.opened(object : GattClient by ManualClient(false, session) {
            override fun discoverServices(): GattFailure? = throw SecurityException()
        })
        assertEquals(GattFailure.NOT_PERMITTED, failure(session.read(REF)))
    }

    /** `Unconfined` riprende chi aspetta dentro la caduta stessa: è il momento peggiore. */
    @Test
    fun `a loss while subscribing keeps the values already received`() = runBlocking {
        val process = CoroutineScope(Job() + Dispatchers.Unconfined)
        val session = GattSession(process, TIMEOUT, RuntimeDiagnostics.NONE)
        val client = ManualClient(false, session)
        session.opened(client)
        val values = process.async { session.notifications(REF).toList() }
        client.found()
        session.onNotification(REF, byteArrayOf(1))
        session.onConnection(false, 0x08)
        assertEquals(1, values.await().size)
        assertEquals(1, client.closed)
        process.coroutineContext.job.cancel()
    }

    @Test
    fun `giving up during the discovery does not start the operation`() = runTest {
        val (session, client) = session()
        val write = launch { session.write(REF, byteArrayOf(1), WriteMode.WITH_RESPONSE) }
        runCurrent()
        write.cancel()
        runCurrent()
        client.found()
        runCurrent()
        assertEquals(listOf("discover"), client.started)
        assertEquals(1, session.services().size)
    }

    @Test
    fun `a probe error closes the link and the probe waits for the first interval`() = runTest {
        val (session, client) = ready()
        session.watch(REF, 1_000, { testScheduler.currentTime }) {}
        advanceTimeBy(999)
        assertTrue(client.started.isEmpty())
        advanceTimeBy(2)
        client.events.onRead(REF, ByteArray(0), 0x85)
        runCurrent()
        assertEquals(listOf(LinkCause.TIMEOUT to 0x85), ended)
    }

    @Test
    fun `a write keeps the value it was called with`() = runTest {
        val session = GattSession(backgroundScope, TIMEOUT, RuntimeDiagnostics.NONE)
        val sent = CompletableDeferred<ByteArray>()
        val base = ManualClient(false, session)
        session.opened(object : GattClient by base {
            override fun write(ref: CharacteristicRef, value: ByteArray, mode: WriteMode): GattFailure? {
                sent.complete(value)
                return null
            }
        })
        val value = byteArrayOf(1)
        launch { session.write(REF, value, WriteMode.WITH_RESPONSE) }
        runCurrent()
        value[0] = 9
        base.found()
        assertArrayEquals(byteArrayOf(1), sent.await())
        session.close()
    }

    @Test
    fun `raw codes have a different meaning for the link and for an operation`() {
        assertEquals(LinkCause.TIMEOUT, linkCauseOf(0x08)) // AND-T29
        assertEquals(LinkCause.TIMEOUT, linkCauseOf(147))
        assertEquals(LinkCause.DEVICE_ERROR, linkCauseOf(0x3D))
        assertEquals(LinkCause.UNKNOWN, linkCauseOf(0x85))
        assertEquals(LinkCause.UNKNOWN, linkCauseOf(0x13))
        assertEquals(LinkCause.UNKNOWN, linkCauseOf(0))
        assertEquals(GattFailure.NOT_PERMITTED, gattFailureOf(0x08))
        assertEquals(GattFailure.OTHER, gattFailureOf(0x85))
    }

    private companion object {
        const val TIMEOUT = 5_000L
    }
}
