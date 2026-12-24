package org.opennest.nido.runtime.ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opennest.core.api.DeviceId
import org.opennest.core.api.LinkCause
import org.opennest.nido.runtime.coordinator.ConnectFailedException

@OptIn(ExperimentalCoroutinesApi::class)
class BleTransportTest {
    private val id = DeviceId("d")
    private val driver = ManualDriver()

    private fun TestScope.transport() =
        BleTransport(backgroundScope, driver, BleTransportPolicy(5_000, 30_000, 2, 60_000), { LivenessProbe.Rssi })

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
        runCatching { transport.connect(id) }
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
        repeat(2) { runCatching { transport.connect(id) } }
        launch { transport.connect(DeviceId("other")) }.also {
            runCurrent()
            assertFalse(driver.clients.last().autoConnect)
            it.cancel()
        }
    }
}
