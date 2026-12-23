package org.opennest.nido.runtime.coordinator

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.opennest.adapters.simulator.SimulatedDevice
import org.opennest.core.api.DeviceId
import org.opennest.core.api.LinkCause
import org.opennest.core.api.ProfileId
import org.opennest.nido.runtime.recovery.ConfigResult
import org.opennest.nido.runtime.recovery.DeviceRecord
import org.opennest.nido.runtime.recovery.RuntimeConfigStore
import java.util.concurrent.ConcurrentHashMap

/** Telefono finto: senza blocchi, salvo quelli impostati. */
class FakePlatform(initial: Set<RuntimeBlocker> = emptySet()) : PlatformStatus {
    override val blockers = MutableStateFlow(initial)
    override fun refresh() = Unit
}

/** Configurazione in memoria: sopravvive ai «processi» come un file. */
class FakeConfig : RuntimeConfigStore {
    val devices = ConcurrentHashMap<DeviceId, DeviceRecord>()
    private val counters = ConcurrentHashMap<DeviceId, Long>()

    @Volatile
    var onLoad: suspend () -> Unit = {}

    @Volatile
    var onSave: suspend (DeviceRecord) -> Unit = {}

    override suspend fun load(): ConfigResult {
        onLoad()
        return ConfigResult.Loaded(devices.values.sortedBy { it.deviceId.value })
    }

    override suspend fun save(device: DeviceRecord) {
        onSave(device)
        devices[device.deviceId] = device
    }

    override suspend fun nextConnectionId(deviceId: DeviceId): Long = counters.merge(deviceId, 1L, Long::plus)!!

    /** Dispositivo già configurato in un processo precedente. */
    fun preset(id: String, profile: ProfileId, enabled: Boolean = true): DeviceId {
        val deviceId = DeviceId(id)
        devices[deviceId] = DeviceRecord(deviceId, profile, enabled, associationConfirmed = true, firmwareSupported = true)
        return deviceId
    }
}

/** Trasporto finto sopra i dispositivi simulati: si connette appena il dispositivo è in portata. */
class FakeTransport : DeviceTransport {
    private class Peer(val device: SimulatedDevice) {
        val inRange = MutableStateFlow(true)

        @Volatile
        var lost: CompletableDeferred<LinkCause>? = null
    }

    private val peers = MutableStateFlow<Map<DeviceId, Peer>>(emptyMap())

    @Volatile
    var connections = 0
        private set

    fun place(id: DeviceId, device: SimulatedDevice) {
        peers.value += id to Peer(device)
    }

    /** Il telefono si allontana: il collegamento cade per timeout e non torna finché [inRange] è falso. */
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
        connections++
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
