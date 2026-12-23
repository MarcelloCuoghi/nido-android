package org.opennest.nido.runtime.coordinator

import kotlinx.coroutines.flow.MutableStateFlow
import org.opennest.core.api.DeviceId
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
