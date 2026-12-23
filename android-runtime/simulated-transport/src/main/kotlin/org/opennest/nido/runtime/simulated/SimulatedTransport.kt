package org.opennest.nido.runtime.simulated

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import org.opennest.adapters.simulator.SimulatedDevice
import org.opennest.core.api.DeviceId
import org.opennest.core.api.LinkCause
import org.opennest.nido.runtime.coordinator.DeviceTransport
import org.opennest.nido.runtime.coordinator.LinkConnection
import java.util.concurrent.atomic.AtomicInteger

/**
 * Trasporto finto della milestone M1 (RFC-005 §15): nessuna radio, nessun sensore reale. Si connette appena il
 * dispositivo è in portata.
 */
class SimulatedTransport : DeviceTransport {
    private class Peer(val device: SimulatedDevice) {
        val inRange = MutableStateFlow(true)

        @Volatile
        var lost: CompletableDeferred<LinkCause>? = null
    }

    private val peers = MutableStateFlow<Map<DeviceId, Peer>>(emptyMap())
    private val count = AtomicInteger()

    /** Connessioni aperte dall'avvio. */
    val connections: Int get() = count.get()

    /** Rende raggiungibile un dispositivo; fino ad allora `connect` attende. */
    fun place(id: DeviceId, device: SimulatedDevice) = peers.update { it + (id to Peer(device)) }

    fun deviceOf(id: DeviceId): SimulatedDevice? = peers.value[id]?.device

    /** Il telefono si allontana: il collegamento cade per timeout e non torna finché il dispositivo è fuori portata. */
    fun setInRange(id: DeviceId, inRange: Boolean) {
        val peer = peers.value.getValue(id)
        peer.inRange.value = inRange
        if (!inRange) {
            peer.device.dropLink()
            peer.lost?.complete(LinkCause.TIMEOUT)
        }
    }

    override suspend fun connect(deviceId: DeviceId): LinkConnection {
        val peer = peers.first { deviceId in it }.getValue(deviceId)
        peer.inRange.first { it }
        val lost = CompletableDeferred<LinkCause>()
        peer.lost = lost
        count.incrementAndGet()
        val link = peer.device.connect()
        return object : LinkConnection {
            override val link = link
            override val lost = lost
            override fun close() {
                if (peer.lost === lost) peer.device.dropLink()
            }
        }
    }
}
