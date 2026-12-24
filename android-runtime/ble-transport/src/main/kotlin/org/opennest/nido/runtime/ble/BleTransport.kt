package org.opennest.nido.runtime.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.opennest.core.api.DeviceId
import org.opennest.nido.runtime.coordinator.DeviceTransport
import org.opennest.nido.runtime.coordinator.LinkConnection
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostics
import java.util.concurrent.ConcurrentHashMap

/** Nessun valore predefinito: si decidono con le misure (RFC-005 §16). */
data class BleTransportPolicy(
    val operationTimeoutMs: Long,
    /** Durata massima di un tentativo diretto. */
    val directTimeoutMs: Long,
    /** Tentativi diretti consecutivi falliti, poi solo la richiesta persistente. */
    val directAttempts: Int,
    val linkLivenessMs: Long,
) {
    init {
        require(operationTimeoutMs > 0 && directTimeoutMs > 0 && directAttempts >= 0 && linkLivenessMs > 0)
    }
}

/**
 * Connessioni BLE (RFC-005 §7). Ogni [connect] è un solo tentativo, perché ha un solo `connectionId`: attese tra i
 * tentativi, radio spenta e ordine degli eventi verso il Core restano a chi chiama.
 */
class BleTransport(
    /** Vive quanto il processo. */
    private val scope: CoroutineScope,
    private val driver: GattDriver,
    private val policy: BleTransportPolicy,
    private val probeOf: (DeviceId) -> LivenessProbe,
    private val diagnostics: RuntimeDiagnostics = RuntimeDiagnostics.NONE,
) : DeviceTransport {
    private val directFailures = ConcurrentHashMap<DeviceId, Int>()

    override suspend fun connect(deviceId: DeviceId): LinkConnection {
        val direct = (directFailures[deviceId] ?: 0) < policy.directAttempts
        val session = GattSession(scope, policy.operationTimeoutMs) { cause, status ->
            diagnostics.report(RuntimeDiagnostic.LinkEnded(cause, status))
        }
        var ready = false
        try {
            session.opened(driver.open(deviceId, autoConnect = !direct, session))
            if (direct) {
                withTimeoutOrNull(policy.directTimeoutMs) { session.connected.await() } ?: throw GattConnectException(null)
            } else {
                session.connected.await() // senza limite: AND-019
            }
            ready = true
        } catch (e: GattConnectException) {
            if (direct) directFailures.merge(deviceId, 1, Int::plus)
            throw e
        } finally {
            if (!ready) session.close()
        }
        directFailures.remove(deviceId)
        session.watch(probeOf(deviceId), policy.linkLivenessMs)
        return session
    }
}
