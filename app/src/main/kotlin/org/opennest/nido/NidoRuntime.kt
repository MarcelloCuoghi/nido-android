package org.opennest.nido

import android.app.Application
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opennest.adapters.simulator.SimulatedDevice
import org.opennest.adapters.simulator.SimulatorAdapter
import org.opennest.core.alarm.AlarmUserAction
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IncidentId
import org.opennest.core.api.LoadState
import org.opennest.core.engine.AuditIdentity
import org.opennest.core.engine.EngineInput
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.engine.OpenNestEngine
import org.opennest.nido.runtime.coordinator.AndroidPlatformStatus
import org.opennest.nido.runtime.coordinator.DisableResult
import org.opennest.nido.runtime.coordinator.EnableResult
import org.opennest.nido.runtime.coordinator.MonitoringCoordinator
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RecoveryReason
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.opennest.nido.runtime.recovery.ProcessHistory
import org.opennest.nido.runtime.recovery.RoomConfigStore
import org.opennest.nido.runtime.recovery.RoomStateStore
import org.opennest.nido.runtime.service.AndroidMonotonicClock
import org.opennest.nido.runtime.service.AndroidWallClock
import org.opennest.nido.runtime.service.MissingAlertDelivery
import org.opennest.nido.runtime.service.MonitoringHost
import org.opennest.nido.runtime.service.MonitoringHostProvider
import org.opennest.nido.runtime.service.MonitoringService
import org.opennest.nido.runtime.service.TimedWakeLock
import org.opennest.nido.runtime.service.WakeDeadlineScheduler
import org.opennest.nido.runtime.service.createNotificationChannels
import org.opennest.nido.runtime.simulated.SimulatedTransport
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class NidoApplication : Application(), MonitoringHostProvider {
    internal lateinit var runtime: NidoRuntime
        private set
    override val monitoringHost: MonitoringHost get() = runtime

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels(this)
        runtime = NidoRuntime(this)
    }
}

/** Che cosa fa il sensore finto; `null` = non ancora mosso. Non è lo stato letto da Nido. */
internal data class SimulatedState(val loaded: Boolean? = null, val inRange: Boolean = true)

/** Esito dell'ultimo comando, da mostrare all'utente. */
internal enum class Notice { ENABLE_REJECTED, REVIEW_BEFORE_DISABLE, COMMAND_FAILED }

/**
 * Compone il runtime all'avvio del processo, chiunque lo abbia avviato (RFC-005 §5). In M1 i dispositivi sono solo
 * simulati: nessun codice qui può connettersi a un seggiolino vero.
 *
 * Un difetto non previsto termina il processo: la ripartenza ripristina lo stato salvato, un engine fermo no.
 */
internal class NidoRuntime(private val context: Context) : MonitoringHost {
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val transport = SimulatedTransport()
    private val serviceDenied = AtomicBoolean(false)
    private val processing = TimedWakeLock(context, "nido:deadline", ::log)
    private val deadlines = CompletableDeferred<WakeDeadlineScheduler>()
    private val platform = CompletableDeferred<AndroidPlatformStatus>()
    private val coordinator = CompletableDeferred<MonitoringCoordinator>()
    private val engineHost = CompletableDeferred<OpenNestEngine>()

    private val mutableHealth = MutableStateFlow(
        RuntimeHealthSnapshot(ProtectionReadiness.UNAVAILABLE, emptyMap(), emptySet(), emptySet(), null, null),
    )
    private val mutableEngine = MutableStateFlow(EngineSnapshot.STARTING)
    private val mutableConfirmed = MutableStateFlow<Set<DeviceId>>(emptySet())
    private val mutableNotice = MutableStateFlow<Notice?>(null)
    override val health: StateFlow<RuntimeHealthSnapshot> = mutableHealth.asStateFlow()
    override val engine: StateFlow<EngineSnapshot> = mutableEngine.asStateFlow()
    val confirmed: StateFlow<Set<DeviceId>> = mutableConfirmed.asStateFlow()
    val notice: StateFlow<Notice?> = mutableNotice.asStateFlow()
    private val mutableSimulated = MutableStateFlow<Map<DeviceId, SimulatedState>>(emptyMap())
    val simulated: StateFlow<Map<DeviceId, SimulatedState>> = mutableSimulated.asStateFlow()

    init {
        scope.launch { start() }
    }

    private suspend fun start() {
        val process = withContext(Dispatchers.IO) { ProcessHistory(context).begin() }
        val clock = AndroidMonotonicClock(process.boot)
        val status = AndroidPlatformStatus(context, serviceDenied = serviceDenied::get)
        val scheduler = WakeDeadlineScheduler(context, scope, clock, processing, WAKE_MARGIN_MS, PROCESSING_MS, ::log)
        val host = OpenNestEngine(
            scope, clock, AndroidWallClock, scheduler, RoomStateStore(context), MissingAlertDelivery,
            SimulationPolicy.safety, SimulationPolicy.alarm,
            AuditIdentity(UUID.randomUUID().toString(), context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"),
            diagnostics = { log(it) },
        )
        val runtime = MonitoringCoordinator(
            scope, host, RoomConfigStore(context), status, transport,
            listOf(SimulatorAdapter(listOf(SimulationPolicy.pad), readIntervalMs = 5_000)),
            clock, context.applicationInfo.targetSdkVersion, diagnostics = { log(it) },
        )
        scope.launch { host.snapshot.collect { mutableEngine.value = it } }
        scope.launch {
            runtime.health.collect { snapshot ->
                snapshot.deviceReadiness.keys.filter { transport.deviceOf(it) == null }
                    .forEach { transport.place(it, SimulatedDevice(SimulationPolicy.pad)) }
                mutableHealth.value = snapshot
            }
        }
        platform.complete(status)
        deadlines.complete(scheduler)
        runtime.start(process.previous)
        engineHost.complete(host)
        coordinator.complete(runtime)
        // La conferma si interrompe con il processo: si riprende. Per i dispositivi già confermati ritorna subito.
        health.first { it.lastRecoveryAt != null }.deviceReadiness.keys.forEach(::confirm)
    }

    /** Solo tipi di evento e di eccezione: mai indirizzi, nomi o posizioni (AND-T40). */
    private fun log(event: Any) {
        Log.i(TAG, event.toString())
    }

    override fun onServiceStart(denied: Boolean, reason: String?) {
        if (denied) log("ServiceDenied($reason)")
        if (serviceDenied.getAndSet(denied) != denied) scope.launch { platform.await().refresh() }
    }

    /** In un processo appena avviato la scadenza la recupera il ripristino dell'engine: basta restare svegli. */
    override fun onDeadlineAlarm() {
        processing.hold(PROCESSING_MS)
        scope.launch { deadlines.await().onAlarm() }
    }

    /** L'app è visibile: è il momento ammesso per riprovare ad avviare il servizio (RFC-005 §4.5). */
    fun onAppVisible(): Job = command {
        serviceDenied.set(false)
        it.reconcile(RecoveryReason.USER_OPENED_APP)
        health.first { h -> h.lastRecoveryAt != null }
        MonitoringService.startIfNeeded(context, this)
    }

    // --- Comandi dell'interfaccia ---

    private fun command(block: suspend (MonitoringCoordinator) -> Unit): Job = scope.launch {
        val runtime = coordinator.await()
        try {
            block(runtime)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log("CommandFailed(${e.javaClass.simpleName})")
            mutableNotice.value = Notice.COMMAND_FAILED
        }
    }

    fun associate(): Job = command { confirm(it.associate(SimulationPolicy.pad.profileId)) }

    private fun confirm(id: DeviceId) {
        command { if (it.confirmAssociation(id)) mutableConfirmed.update { ids -> ids + id } }
    }

    fun enable(id: DeviceId): Job = command {
        if (it.enableMonitoring(id) is EnableResult.Rejected) {
            mutableNotice.value = Notice.ENABLE_REJECTED
        } else {
            mutableNotice.value = null
            health.first { h -> id in h.monitoredDeviceIds }
            MonitoringService.startIfNeeded(context, this)
        }
    }

    /** Due passi se c'è un rischio aperto (RFC-005 §11): il secondo è [reviewed]. */
    fun disable(id: DeviceId, reviewed: Boolean): Job = command {
        val result = it.disableMonitoring(id, riskReviewConfirmed = reviewed)
        mutableNotice.value = if (result is DisableResult.RequiresRiskReview) Notice.REVIEW_BEFORE_DISABLE else null
    }

    /** Presa visione: non chiude il rischio (RFC-004 §7). */
    fun acknowledge(id: IncidentId): Job = command { engineHost.await().submit(EngineInput.User(AlarmUserAction.Acknowledge(id))) }

    /** Attestazione, già confermata in due passi dall'interfaccia (ALM-015). L'esito si legge da [engine]. */
    fun confirmPhysicalCheck(id: DeviceId): Job =
        command { engineHost.await().submit(EngineInput.User(AlarmUserAction.ConfirmPhysicalCheck(id))) }

    fun clearNotice() {
        mutableNotice.value = null
    }

    // --- Dispositivo simulato ---

    fun setLoad(id: DeviceId, loaded: Boolean) {
        val device = transport.deviceOf(id) ?: return
        device.setLoad(if (loaded) LoadState.LOAD_DETECTED else LoadState.NO_LOAD)
        simulate(id) { it.copy(loaded = loaded) }
    }

    fun setInRange(id: DeviceId, inRange: Boolean) {
        if (transport.deviceOf(id) == null) return
        transport.setInRange(id, inRange)
        simulate(id) { it.copy(inRange = inRange) }
    }

    private fun simulate(id: DeviceId, change: (SimulatedState) -> SimulatedState) =
        mutableSimulated.update { it + (id to change(it[id] ?: SimulatedState())) }

    private companion object {
        const val TAG = "Nido"

        // Valori di simulazione, da misurare (AND-T25).
        const val WAKE_MARGIN_MS = 5_000L
        const val PROCESSING_MS = 10_000L
    }
}
