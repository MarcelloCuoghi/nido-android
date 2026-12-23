package org.opennest.nido.runtime.coordinator

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.opennest.core.api.AdapterEvent
import org.opennest.core.api.DeviceAdapter
import org.opennest.core.api.DeviceId
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.LinkCause
import org.opennest.core.api.PhoneMotion
import org.opennest.core.api.PlatformCondition
import org.opennest.core.api.PlatformEvent
import org.opennest.core.api.ProfileId
import org.opennest.core.api.ReasonCode
import org.opennest.core.api.RecoveryGap
import org.opennest.core.engine.EngineInput
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.engine.MonotonicClock
import org.opennest.core.engine.OpenNestEngine
import org.opennest.nido.runtime.recovery.ConfigResult
import org.opennest.nido.runtime.recovery.DeviceRecord
import org.opennest.nido.runtime.recovery.RuntimeConfigStore
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Proprietario unico del monitoraggio (AND-001): ospita l'engine, gli invia configurazione, condizioni e collegamenti, e
 * calcola la prontezza. Una sola istanza per processo. Non interpreta le osservazioni e non valuta il rischio (INV-011).
 *
 * I comandi sono serializzati da [mutex]. Un difetto non previsto si propaga a [scope], come nell'engine.
 */
class MonitoringCoordinator(
    scope: CoroutineScope,
    private val engine: OpenNestEngine,
    private val config: RuntimeConfigStore,
    private val platform: PlatformStatus,
    private val transport: DeviceTransport,
    adapters: List<DeviceAdapter>,
    private val clock: MonotonicClock,
    private val targetSdk: Int,
    private val diagnostics: RuntimeDiagnostics = RuntimeDiagnostics.NONE,
) : AndroidMonitoringRuntime {
    private val job = Job(scope.coroutineContext[Job])
    private val own = scope + job
    private val catalog: Map<ProfileId, Pair<DeviceProfile, DeviceAdapter>> =
        adapters.flatMap { a -> a.profiles.map { it.profileId to (it to a) } }.toMap()

    private val mutex = Mutex()
    private val state = MutableStateFlow(RuntimeState())
    private val blockedBy = MutableStateFlow<LinkCause?>(null)

    private val confirming: MutableSet<DeviceId> = ConcurrentHashMap.newKeySet()

    // Protetti da [mutex].
    private var started = false
    private val connections = mutableMapOf<DeviceId, Job>()

    override val health: StateFlow<RuntimeHealthSnapshot> =
        combine(state, engine.snapshot, platform.blockers, ::health)
            .stateIn(own, SharingStarted.Eagerly, health(state.value, engine.snapshot.value, platform.blockers.value))

    private fun health(state: RuntimeState, engine: EngineSnapshot, blockers: Set<RuntimeBlocker>) =
        healthOf(state, engine, blockers, targetSdk) { catalog[it.profileId]?.first }

    /**
     * Avvio del processo (RFC-005 §5). [previous] viene da `ProcessHistory`. Il ripristino dell'engine non aspetta la
     * lettura della configurazione: un allarme salvato deve ripartire anche se quella è lenta o illeggibile.
     */
    suspend fun start(previous: RecoveryGap?): Unit = mutex.withLock {
        check(!started) { "coordinatore già avviato" }
        started = true
        platform.refresh()
        applyPlatform(platform.blockers.value)
        // Nessuna sorgente del contesto di viaggio prima di M2 (§6.3).
        engine.submit(EngineInput.FromPlatform(PlatformEvent.MotionChanged(PhoneMotion.UNKNOWN)))
        coroutineScope {
            launch { engine.start(previous) }
            configureDevices()
        }
        state.update { it.copy(lastRecoveryAt = clock.now()) }
        own.launch { platform.blockers.collect(::applyPlatform) }
        own.launch {
            // Il percorso d'avviso si verifica a ogni avvio di sessione (§9.1).
            engine.snapshot.map { s -> s.sessions.values.map { it.sessionId }.toSet() }.distinctUntilChanged()
                .collect { if (it.isNotEmpty()) platform.refresh() }
        }
        connectEnabled()
    }

    /** Ultimo insieme inviato: lo usa solo [applyPlatform], mai da due coroutine insieme. */
    private var sentConditions: Set<PlatformCondition>? = null

    /** Prima le condizioni, poi i collegamenti: il Core decide la causa locale dalle condizioni (AND-018). */
    private fun applyPlatform(blockers: Set<RuntimeBlocker>) {
        val conditions = conditionsOf(blockers, targetSdk)
        if (conditions == sentConditions) return
        sentConditions = conditions
        engine.submit(EngineInput.FromPlatform(PlatformEvent.ConditionsChanged(conditions)))
        blockedBy.value = when {
            PlatformCondition.TRANSPORT_PERMISSION_MISSING in conditions -> LinkCause.PERMISSION_DENIED
            PlatformCondition.RADIO_OFF in conditions -> LinkCause.RADIO_OFF
            else -> null
        }
    }

    // --- Configurazione ---

    /** `ConfigurationCompleted` solo se ogni dispositivo è stato letto e inviato (RFC-007 §3). */
    private suspend fun configureDevices() {
        val result = try {
            config.load()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            diagnostics.report(RuntimeDiagnostic.ConfigReadFailed(typeName(e)))
            return
        }
        when (result) {
            is ConfigResult.Lost -> {
                diagnostics.report(RuntimeDiagnostic.ConfigLost(result.diagnosticRef))
                state.update { it.copy(config = ConfigStatus.LOST) }
            }
            is ConfigResult.Loaded -> {
                state.update { it.copy(config = ConfigStatus.LOADED, devices = result.devices.associateBy { d -> d.deviceId }) }
                val complete = result.devices.map(::configure).all { it }
                if (complete) engine.submit(EngineInput.ConfigurationCompleted)
            }
        }
    }

    /** Falso se l'app non conosce più il profilo: l'engine continua a valutare il dispositivo con quello salvato. */
    private fun configure(
        device: DeviceRecord,
        enabled: Boolean = device.monitoringEnabled,
        riskReviewConfirmed: Boolean = false,
    ): Boolean {
        val profile = catalog[device.profileId]?.first
        if (profile == null) {
            diagnostics.report(RuntimeDiagnostic.ProfileUnknown(device.profileId))
            return false
        }
        engine.submit(EngineInput.Configure(device.deviceId, profile, enabled, device.firmwareSupported, riskReviewConfirmed))
        return true
    }

    private fun remember(device: DeviceRecord) = state.update {
        it.copy(config = ConfigStatus.LOADED, devices = it.devices + (device.deviceId to device))
    }

    /** Esito dell'identificazione. L'engine lo riceve anche se il salvataggio fallisce: si rilegge a ogni connessione. */
    private suspend fun firmwareRead(deviceId: DeviceId, supported: Boolean): Unit = mutex.withLock {
        val device = state.value.devices.getValue(deviceId)
        if (device.firmwareSupported == supported) return
        val updated = device.copy(firmwareSupported = supported)
        remember(updated)
        configure(updated)
        try {
            config.save(updated)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            diagnostics.report(RuntimeDiagnostic.ConfigWriteFailed(typeName(e)))
        }
    }

    // --- Collegamenti ---

    private fun connectEnabled() = state.value.devices.values.filter { it.monitoringEnabled }.forEach(::connect)

    private fun connect(device: DeviceRecord) {
        if (connections[device.deviceId]?.isActive == true) return
        val connection = connectionOf(device) {} ?: return
        connections[device.deviceId] = own.launch { connection.run() }
    }

    private fun connectionOf(device: DeviceRecord, onEvent: (AdapterEvent) -> Unit): DeviceConnection? {
        val (profile, adapter) = catalog[device.profileId] ?: return null
        val id = device.deviceId
        return DeviceConnection(
            deviceId = id,
            profile = profile,
            adapter = adapter,
            transport = transport,
            blockedBy = blockedBy,
            nextConnectionId = { config.nextConnectionId(id) },
            submitLink = { engine.submit(EngineInput.FromPlatform(it)) },
            onFirmware = { firmwareRead(id, it) },
            onEvent = { event ->
                engine.submit(EngineInput.FromAdapter(event))
                if (event is AdapterEvent.Observation) state.update { it.copy(lastSensorObservationAt = clock.now()) }
                onEvent(event)
            },
            diagnostics = diagnostics,
        )
    }

    // --- Comandi ---

    /**
     * Registra un dispositivo, non ancora monitorabile: serve [confirmAssociation]. Il `DeviceId` è sempre nuovo (RFC-005
     * §4.1). L'associazione CDM arriva in M2.
     */
    suspend fun associate(profileId: ProfileId): DeviceId = mutex.withLock {
        requireStarted()
        require(profileId in catalog) { "profilo sconosciuto" }
        // Se la lettura era fallita i dispositivi già associati esistono ancora: prima si ritrovano quelli.
        reloadIfNeeded()
        check(state.value.config != ConfigStatus.NOT_LOADED) { "configurazione non leggibile" }
        val device = DeviceRecord(
            deviceId = DeviceId(UUID.randomUUID().toString()),
            profileId = profileId,
            monitoringEnabled = false,
            associationConfirmed = false,
            firmwareSupported = false,
        )
        config.save(device)
        remember(device)
        configure(device)
        device.deviceId
    }

    /**
     * Sospende finché **questo** dispositivo non mostra un cambio di stato di prova (AND-024, H-22); il limite di tempo è di
     * chi chiama. Falso se il dispositivo non esiste o una conferma è già in corso.
     */
    suspend fun confirmAssociation(deviceId: DeviceId): Boolean {
        val device = mutex.withLock {
            requireStarted()
            val device = state.value.devices[deviceId] ?: return false
            if (device.associationConfirmed) return true
            if (!confirming.add(deviceId)) return false
            device
        }
        try {
            val profile = catalog[device.profileId]?.first ?: return false
            val changed = CompletableDeferred<Unit>()
            val check = StateChangeCheck()
            val connection = connectionOf(device) { if (check.accept(it, profile)) changed.complete(Unit) } ?: return false
            coroutineScope {
                val attempt = launch { connection.run() }
                changed.await()
                attempt.cancelAndJoin()
            }
            mutex.withLock {
                val confirmed = state.value.devices.getValue(deviceId).copy(associationConfirmed = true)
                config.save(confirmed)
                remember(confirmed)
            }
            return true
        } finally {
            confirming.remove(deviceId)
        }
    }

    /** Rifiuta se un blocco porta la prontezza sotto `DEGRADED`: niente si salva e niente cambia. */
    override suspend fun enableMonitoring(deviceId: DeviceId): EnableResult = mutex.withLock {
        requireStarted()
        val device = state.value.devices[deviceId]
            ?: return EnableResult.Rejected(setOf(RuntimeBlocker.DEVICE_NOT_ASSOCIATED))
        platform.refresh()
        val profile = catalog[device.profileId]?.first
        val limits = (platform.blockers.value + deviceBlockers(device, profile, engine.snapshot.value))
            .mapNotNull { blocker -> blocker.limit(targetSdk)?.let { blocker to it } }.toMap()
        val blocking = limits.filterValues { it < ProtectionReadiness.DEGRADED }.keys
        if (blocking.isNotEmpty() && !device.monitoringEnabled) return EnableResult.Rejected(blocking)
        if (!device.monitoringEnabled) {
            val enabled = device.copy(monitoringEnabled = true)
            config.save(enabled)
            remember(enabled)
            configure(enabled)
            connect(enabled)
        }
        if (limits.isEmpty()) EnableResult.Enabled else EnableResult.Degraded(limits.keys)
    }

    /**
     * Prima l'engine, poi il salvataggio, poi il collegamento (RFC-005 §11, RFC-007 §4.3). Un'interruzione a metà lascia il
     * monitoraggio abilitato. Lancia se l'engine non risponde o il salvataggio fallisce: il monitoraggio resta abilitato.
     */
    override suspend fun disableMonitoring(deviceId: DeviceId, riskReviewConfirmed: Boolean): DisableResult = mutex.withLock {
        requireStarted()
        val device = state.value.devices[deviceId] ?: return DisableResult.Disabled
        if (!device.monitoringEnabled) return DisableResult.Disabled
        if (!riskReviewConfirmed) riskReview(engine.snapshot.value, deviceId)?.let { return it }

        val disabled = device.copy(monitoringEnabled = false)
        try {
            check(configure(disabled, riskReviewConfirmed = riskReviewConfirmed)) { "profilo sconosciuto" }
            // Il rischio può essere comparso dopo il controllo: allora l'engine ha rifiutato.
            val settled = withTimeoutOrNull(ENGINE_WAIT_MS) {
                engine.snapshot.first {
                    it.phase == EnginePhase.CLOSED || isDisabled(it, deviceId) ||
                        (!riskReviewConfirmed && riskReview(it, deviceId) != null)
                }
            }
            check(settled != null && settled.phase != EnginePhase.CLOSED) { "l'engine non ha confermato la disattivazione" }
            if (!isDisabled(settled, deviceId)) {
                configure(device) // se il rischio è rientrato prima del rifiuto, la disattivazione può essere passata
                return checkNotNull(riskReview(settled, deviceId))
            }
            config.save(disabled)
        } catch (e: Exception) {
            configure(device) // engine e configurazione restano d'accordo, dalla parte del monitoraggio
            throw e
        }
        remember(disabled)
        connections.remove(deviceId)?.cancelAndJoin()
        DisableResult.Disabled
    }

    private fun isDisabled(snapshot: EngineSnapshot, deviceId: DeviceId) =
        deviceId !in snapshot.sessions &&
            snapshot.assessments[deviceId]?.reasons?.contains(ReasonCode.MONITORING_DISABLED) == true

    private fun riskReview(snapshot: EngineSnapshot, deviceId: DeviceId): DisableResult.RequiresRiskReview? {
        val incidents = snapshot.openIncidents.filter { it.deviceId == deviceId }.map { it.id }.toSet()
        val sessionOpen = deviceId in snapshot.sessions
        return if (incidents.isEmpty() && !sessionOpen) null else DisableResult.RequiresRiskReview(incidents, sessionOpen)
    }

    /** Dopo un trigger ammesso (RFC-005 §8.2): rilegge il telefono e riprova ciò che non era riuscito. */
    override suspend fun reconcile(reason: RecoveryReason): Unit = mutex.withLock {
        requireStarted()
        diagnostics.report(RuntimeDiagnostic.Reconciled(reason))
        platform.refresh()
        reloadIfNeeded()
        connectEnabled()
    }

    private suspend fun reloadIfNeeded() {
        if (state.value.config == ConfigStatus.NOT_LOADED) configureDevices()
    }

    private fun requireStarted() = check(started) { "coordinatore non avviato" }

    /** L'engine smette per primo: la chiusura dei collegamenti non è una perdita da valutare. */
    suspend fun close() {
        engine.close()
        job.cancelAndJoin()
    }

    private companion object {
        /** Parametro tecnico: oltre i limiti di tempo dello store dell'engine. */
        const val ENGINE_WAIT_MS = 15_000L
    }
}
