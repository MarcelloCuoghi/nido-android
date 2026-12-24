package org.opennest.nido.runtime.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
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
    /**
     * In sessione, dopo quanto si chiede il risveglio per una prova con la CPU sospesa (AND-025). Non è un massimo: un
     * allarme non esatto può arrivare molto dopo, anche senza Doze.
     */
    val linkLivenessIdleMs: Long,
) {
    init {
        require(operationTimeoutMs > 0 && directTimeoutMs > 0 && directAttempts >= 0 && linkLivenessMs > 0)
        require(linkLivenessIdleMs >= linkLivenessMs)
    }
}

/** Allarme di sistema che sveglia il telefono: quando scatta, chi lo riceve chiama [BleTransport.onWake]. Non lancia. */
fun interface LivenessWakeUp {
    /** Sostituisce l'allarme precedente; `null` lo toglie. */
    fun set(delayMs: Long?)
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
    /** Dispositivi con una sessione aperta: solo per loro si sveglia il telefono. */
    inSession: Flow<Set<DeviceId>>,
    /** Millisecondi dall'avvio del telefono, compreso il tempo con la CPU sospesa. */
    private val now: () -> Long,
    private val wakeUp: LivenessWakeUp,
    private val diagnostics: RuntimeDiagnostics = RuntimeDiagnostics.NONE,
) : DeviceTransport {
    private val directFailures = ConcurrentHashMap<DeviceId, Int>()

    // Protetti da questo oggetto.
    private val watched = mutableMapOf<DeviceId, GattSession>()
    private var sessions = emptySet<DeviceId>()
    private var armedFor: Long? = null

    init {
        scope.launch {
            inSession.distinctUntilChanged().collect { ids ->
                synchronized(this@BleTransport) { sessions = ids }
                rearm()
            }
        }
    }

    /**
     * Il telefono si è svegliato, per qualunque causa: le prove scadute partono subito (AND-025). Chi chiama tiene sveglia
     * la CPU per il tempo di una prova; se fallisce, il resto spetta alle scadenze dell'engine. L'allarme successivo lo
     * imposta la prova: quando scatta quello corrente, la prova è sempre scaduta.
     */
    fun onWake() = synchronized(this) { watched.values.toList() }.forEach { it.wake() }

    /** Un solo allarme, per la prova più vicina. Ogni prova lo sposta avanti: a telefono sveglio non scatta. */
    @Synchronized
    private fun rearm() {
        val next = watched.filterKeys { it in sessions }.values.mapNotNull { it.probedAt }.minOrNull()?.plus(policy.linkLivenessIdleMs)
        if (next == armedFor) return
        armedFor = next
        wakeUp.set(next?.let { (it - now()).coerceAtLeast(0) })
    }

    private fun watch(deviceId: DeviceId, session: GattSession, probe: CharacteristicRef) {
        session.watch(probe, policy.linkLivenessMs, now) { latenessMs ->
            rearm()
            report(RuntimeDiagnostic.LivenessProbed(latenessMs))
        }
        synchronized(this) { watched[deviceId] = session }
        rearm()
        session.lost.invokeOnCompletion {
            synchronized(this) { watched.remove(deviceId, session) }
            rearm()
        }
    }

    /** Un difetto della diagnostica non deve fermare il runtime. */
    private fun report(event: RuntimeDiagnostic) {
        runCatching { diagnostics.report(event) }
    }

    override suspend fun connect(deviceId: DeviceId): LinkConnection {
        val direct = (directFailures[deviceId] ?: 0) < policy.directAttempts
        val profile = profileOf(deviceId) // prima di aprire: se lancia non resta nulla di aperto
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
        livenessProbeOf(profile)?.let { watch(deviceId, session, it) }
        return session
    }

    /** Solo per `ON_CHANGE`: gli altri modi di aggiornamento provano già da soli che la periferica risponde (RFC-005 §7.4). */
    private fun livenessProbeOf(profile: DeviceProfile?): CharacteristicRef? {
        if (profile != null && profile.capabilities[profile.primarySignal]?.semantics?.updateMode != UpdateMode.ON_CHANGE) return null
        val probe = profile?.transportRequirements?.livenessProbe
        if (probe == null) report(RuntimeDiagnostic.LivenessUnverified(profile?.profileId))
        return probe
    }
}
