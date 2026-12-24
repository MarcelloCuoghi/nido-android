package org.opennest.nido.runtime.coordinator

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow
import org.opennest.core.api.DeadlineUrgency
import org.opennest.core.api.DeviceId
import org.opennest.core.api.GattLink
import org.opennest.core.api.IncidentId
import org.opennest.core.api.LinkCause
import org.opennest.core.api.ProfileId

/** Interfaccia verso l'app (RFC-005 §11). */
interface AndroidMonitoringRuntime {
    val health: StateFlow<RuntimeHealthSnapshot>

    /** Impostazione persistente, non un'azione per viaggio (AND-015). */
    suspend fun enableMonitoring(deviceId: DeviceId): EnableResult

    suspend fun disableMonitoring(deviceId: DeviceId, riskReviewConfirmed: Boolean = false): DisableResult

    suspend fun reconcile(reason: RecoveryReason)
}

enum class RecoveryReason {
    USER_OPENED_APP, DEVICE_PRESENCE, BOOT_COMPLETED, PACKAGE_REPLACED,
    BLUETOOTH_CHANGED, PERMISSIONS_CHANGED, EXACT_ALARM_PERMISSION_GRANTED,
    PROCESS_RESTARTED,
}

sealed interface EnableResult {
    data object Enabled : EnableResult

    data class Degraded(val blockers: Set<RuntimeBlocker>) : EnableResult

    data class Rejected(val blockers: Set<RuntimeBlocker>) : EnableResult
}

sealed interface DisableResult {
    data object Disabled : DisableResult

    data class RequiresRiskReview(val incidentIds: Set<IncidentId>, val sessionOpen: Boolean) : DisableResult
}

/** Stato del telefono. */
interface PlatformStatus {
    /** Blocchi presenti, esclusi quelli del singolo dispositivo. */
    val blockers: StateFlow<Set<RuntimeBlocker>>

    /** Rilegge tutto: non ogni cambiamento produce un evento di sistema. */
    fun refresh()
}

/** Connessioni verso i dispositivi: finte in M1, BLE in M3. L'ordine degli eventi verso il Core lo tiene [DeviceConnection]. */
interface DeviceTransport {
    /**
     * Sospende finché il dispositivo non è connesso; può attendere senza limite. Se chi chiama annulla, non lascia
     * connessioni aperte. Lancia se il tentativo fallisce, con [ConnectFailedException] se la causa è nota.
     */
    suspend fun connect(deviceId: DeviceId): LinkConnection
}

/** Il tentativo è finito prima di arrivare a una connessione. */
class ConnectFailedException(val linkCause: LinkCause) : Exception("connessione non riuscita: $linkCause")

interface LinkConnection {
    val link: GattLink

    /** Si completa alla caduta, con la causa; mai con un errore. */
    val lost: Deferred<LinkCause>

    /** Idempotente; non sospende. */
    fun close()
}

/** Fatti diagnostici del runtime: solo tipi, mai identificativi né dati personali (AND-T40). Non deve bloccare. */
fun interface RuntimeDiagnostics {
    fun report(event: RuntimeDiagnostic)

    companion object {
        val NONE: RuntimeDiagnostics = RuntimeDiagnostics { }
    }
}

sealed interface RuntimeDiagnostic {
    data class ConfigReadFailed(val exceptionType: String) : RuntimeDiagnostic

    data class ConfigWriteFailed(val exceptionType: String) : RuntimeDiagnostic

    data class ConfigLost(val diagnosticRef: String) : RuntimeDiagnostic

    /** L'app non conosce più il profilo di un dispositivo associato. */
    data class ProfileUnknown(val profileId: ProfileId) : RuntimeDiagnostic

    data class ConnectFailed(val exceptionType: String) : RuntimeDiagnostic

    /** [platformStatus] è il codice grezzo della piattaforma, se c'è (RFC-005 §7.1). */
    data class LinkEnded(val cause: LinkCause, val platformStatus: Int?) : RuntimeDiagnostic

    /**
     * Il profilo `ON_CHANGE` non indica una prova di vitalità: una periferica bloccata resterebbe collegata (AND-017).
     * `null` = profilo sconosciuto.
     */
    data class LivenessUnverified(val profileId: ProfileId?) : RuntimeDiagnostic

    /** Prova di vitalità partita con [latenessMs] di ritardo sulla cadenza a telefono sveglio (AND-T48). */
    data class LivenessProbed(val latenessMs: Long) : RuntimeDiagnostic

    /** Collegamento `HEARTBEAT` chiuso dopo [silentMs] senza ricevere nulla (AND-026, AND-T49). */
    data class HeartbeatSilent(val silentMs: Long) : RuntimeDiagnostic

    data class LivenessAlarmFailed(val exceptionType: String) : RuntimeDiagnostic

    /** Il sistema ha lanciato un'eccezione invece di avviare l'operazione. */
    data class GattOperationFailed(val exceptionType: String) : RuntimeDiagnostic

    /**
     * Scadenza consegnata all'engine con [latenessMs] di ritardo. Non comprende l'elaborazione del `Tick`, quindi è una
     * parte di `DeadlineLateness` (RFC-006 §8.4). [byAlarm]: l'ha consegnata l'allarme di sistema, non il timer.
     */
    data class DeadlineFired(val urgency: DeadlineUrgency, val latenessMs: Long, val byAlarm: Boolean) : RuntimeDiagnostic

    data class DeadlineAlarmFailed(val exceptionType: String) : RuntimeDiagnostic

    data class WakeLockFailed(val exceptionType: String) : RuntimeDiagnostic

    data class AdapterFailed(val exceptionType: String) : RuntimeDiagnostic

    data class FirmwareUnsupported(val profileId: ProfileId) : RuntimeDiagnostic

    data class Reconciled(val reason: RecoveryReason) : RuntimeDiagnostic
}

internal fun typeName(e: Throwable): String = e::class.simpleName ?: "Throwable"
