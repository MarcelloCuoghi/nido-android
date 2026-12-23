package org.opennest.nido.tools.peripheral

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeripheralTest {
    private class FakeRadio : Radio {
        val answers = mutableListOf<(PeripheralState.Failed?) -> Unit>()
        var active = false
        override fun start(onResult: (PeripheralState.Failed?) -> Unit) { active = true; answers += onResult }
        override fun stop() { active = false }
    }

    private class FakeTimer : Timer {
        val pending = mutableListOf<Pair<Long, () -> Unit>>()
        override fun after(delayMs: Long, action: () -> Unit): () -> Unit {
            val entry = delayMs to action
            pending += entry
            return { pending -= entry }
        }
    }

    private val radio = FakeRadio()
    private val timer = FakeTimer()
    private val seen = mutableListOf<PeripheralState>()
    private val peripheral = Peripheral(radio, timer, seen::add)

    @Test
    fun `it transmits only after the radio confirms`() {
        peripheral.turnOn()
        assertEquals(PeripheralState.Starting, peripheral.state)
        radio.answers.last()(null)
        assertEquals(listOf(PeripheralState.Starting, PeripheralState.On), seen)
        assertTrue(timer.pending.isEmpty())
    }

    @Test
    fun `the timer counts from the real start and turns it off`() {
        peripheral.turnOn(5_000)
        assertTrue(timer.pending.isEmpty())
        radio.answers.last()(null)
        assertEquals(5_000L, timer.pending.single().first)
        timer.pending.single().second()
        assertEquals(PeripheralState.Off, peripheral.state)
        assertFalse(radio.active)
    }

    @Test
    fun `a late answer to a cancelled start is ignored`() {
        peripheral.turnOn()
        peripheral.turnOff()
        radio.answers.last()(null)
        assertEquals(PeripheralState.Off, peripheral.state)
    }

    @Test
    fun `a new command cancels the previous timer`() {
        peripheral.turnOn(5_000)
        radio.answers.last()(null)
        peripheral.turnOn()
        radio.answers.last()(null)
        assertTrue(timer.pending.isEmpty())
        assertEquals(PeripheralState.On, peripheral.state)
    }

    @Test
    fun `a failure releases the radio`() {
        peripheral.turnOn()
        radio.answers.last()(PeripheralState.Failed(Failure.RADIO, 3))
        assertEquals(PeripheralState.Failed(Failure.RADIO, 3), peripheral.state)
        assertFalse(radio.active)
    }

    @Test
    fun `Bluetooth off is shown only while transmitting`() {
        peripheral.bluetoothTurnedOff()
        assertEquals(PeripheralState.Off, peripheral.state)
        peripheral.turnOn(5_000)
        radio.answers.last()(null)
        peripheral.bluetoothTurnedOff()
        assertEquals(PeripheralState.Failed(Failure.BLUETOOTH_OFF), peripheral.state)
        assertFalse(radio.active)
        assertTrue(timer.pending.isEmpty())
    }
}
