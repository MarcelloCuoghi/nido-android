package org.opennest.nido.runtime.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.DeviceId
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.LinkCause
import org.opennest.core.api.UpdateMode
import org.opennest.nido.runtime.coordinator.ConnectFailedException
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
    private val profileOf: (DeviceId) -> DeviceProfile?,
    private val diagnostics: RuntimeDiagnostics = RuntimeDiagnostics.NONE,
) : DeviceTransport {
    private val directFailures = ConcurrentHashMap<DeviceId, Int>()

    override suspend fun connect(deviceId: DeviceId): LinkConnection {
        val direct = (directFailures[deviceId] ?: 0) < policy.directAttempts
        val session = GattSession(scope, policy.operationTimeoutMs, diagnostics)
        try {
            session.opened(driver.open(deviceId, autoConnect = !direct, session))
            if (direct) {
                withTimeoutOrNull(policy.directTimeoutMs) { session.connected.await() } ?: session.end(LinkCause.TIMEOUT)
            }
            session.connected.await() // la richiesta persistente non ha limite (AND-019)
            // Il tempo può scadere insieme alla connessione: allora la sessione è già finita.
            if (session.lost.isCompleted) throw ConnectFailedException(session.lost.await())
        } catch (e: Exception) {
            session.close()
            currentCoroutineContext().ensureActive() // una rinuncia non è un tentativo fallito
            if (direct) directFailures.merge(deviceId, 1, Int::plus)
            throw e
        }
        directFailures.remove(deviceId)
        livenessProbeOf(deviceId)?.let { session.watch(it, policy.linkLivenessMs) }
        return session
    }

    /** Solo per `ON_CHANGE`: gli altri modi di aggiornamento provano già da soli che la periferica risponde (RFC-005 §7.4). */
    private fun livenessProbeOf(deviceId: DeviceId): CharacteristicRef? {
        val profile = profileOf(deviceId) ?: return null
        if (profile.capabilities[profile.primarySignal]?.semantics?.updateMode != UpdateMode.ON_CHANGE) return null
        val probe = profile.transportRequirements.livenessProbe
        if (probe == null) runCatching { diagnostics.report(RuntimeDiagnostic.LivenessUnverified(profile.profileId)) }
        return probe
    }
}
