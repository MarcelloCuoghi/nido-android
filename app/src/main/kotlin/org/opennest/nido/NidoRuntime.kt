package org.opennest.nido

import android.app.Application
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.opennest.adapters.simulator.SimulatedDevice
import org.opennest.adapters.simulator.SimulatorAdapter
import org.opennest.core.alarm.AlarmUserAction
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IncidentId
import org.opennest.core.api.LoadState
import org.opennest.core.engine.AuditIdentity
import org.opennest.core.engine.EngineInput
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.engine.OpenNestEngine
import org.opennest.nido.runtime.coordinator.AndroidPlatformStatus
import org.opennest.nido.runtime.coordinator.DisableResult
import org.opennest.nido.runtime.coordinator.EnableResult
import org.opennest.nido.runtime.coordinator.MonitoringCoordinator
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RecoveryReason
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.opennest.nido.runtime.delivery.PlatformAlarmDelivery
import org.opennest.nido.runtime.recovery.AlertTestRecord
import org.opennest.nido.runtime.recovery.ProcessHistory
import org.opennest.nido.runtime.recovery.RoomConfigStore
import org.opennest.nido.runtime.recovery.RoomStateStore
import org.opennest.nido.runtime.service.AlertTestAlarm
import org.opennest.nido.runtime.service.AndroidMonotonicClock
import org.opennest.nido.runtime.service.AndroidWallClock
import org.opennest.nido.runtime.service.DeadlineAlarm
import org.opennest.nido.runtime.service.MonitoringHost
import org.opennest.nido.runtime.service.MonitoringHostProvider
import org.opennest.nido.runtime.service.MonitoringService
import org.opennest.nido.runtime.service.TimedWakeLock
import org.opennest.nido.runtime.service.WakeAlarm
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
    private val deadlineAlarm = DeadlineAlarm(context, ::log)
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

    /** Un'activity di Nido è visibile. */
    val appVisible = MutableStateFlow(false)
    internal val testRecord by lazy { AlertTestRecord(context) }
    private val testAlarm = AlertTestAlarm(context)
    private val testLock = TimedWakeLock(context, "nido:alert-test", ::log)

    @Volatile
    private var testStart: CompletableDeferred<Boolean>? = null
    private val test = AlertTest(
        scope, TestPhone(),
        PlatformAlarmDelivery(
            context, scope, org.opennest.nido.runtime.service.R.drawable.nido_ic_status, classOf = { null }, keepAwake = {},
        ),
        AlertTestTiming(delayMs = 30_000, toleranceMs = 30_000, minMs = 5_000, maxMs = 45_000), // di simulazione, da misurare (M4)
        SystemClock::elapsedRealtime,
    ) { passed ->
        log("AlertTest(passed=$passed)")
        testRecord.save(passed)
        scope.launch { platform.await().refresh() }
    }
    val alertTest: StateFlow<AlertTestState> = test.state
    override val alertTestRunning: StateFlow<Boolean> = test.running

    init {
        scope.launch { start() }
    }

    private suspend fun start() {
        val process = withContext(Dispatchers.IO) { ProcessHistory(context).begin() }
        val clock = AndroidMonotonicClock(process.boot)
        withContext(Dispatchers.IO) { testRecord } // legge un file
        val status = AndroidPlatformStatus(context, alertTestPassed = { testRecord.passed }, serviceDenied = serviceDenied::get)
        val scheduler = WakeDeadlineScheduler(
            scope, clock, deadlineAlarm, TimedWakeLock(context, "nido:critical-window", ::log), processing,
            WAKE_MARGIN_MS, PROCESSING_MS, FALLBACK_ALARM_MS, ::log,
        )
        val delivery = PlatformAlarmDelivery(
            context, scope, org.opennest.nido.runtime.service.R.drawable.nido_ic_status,
            classOf = { mutableEngine.value.assessments[it]?.monitoringClass },
            keepAwake = { processing.hold(PROCESSING_MS) },
        )
        val host = OpenNestEngine(
            scope, clock, AndroidWallClock, scheduler, RoomStateStore(context), delivery,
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
        scope.launch {
            status.blockers.map { RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING in it }.distinctUntilChanged().drop(1)
                .collect { scheduler.rearm() }
        }
        test.resume()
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
        testStart?.complete(!denied)
        if (serviceDenied.getAndSet(denied) != denied) scope.launch { platform.await().refresh() }
    }

    /**
     * In un processo appena avviato la scadenza la recupera il ripristino dell'engine. Il servizio non c'è ancora: il
     * processo resta protetto solo fino a [done], e un allarme di riserva copre il caso in cui termini prima.
     */
    override fun onWakeAlarm(alarm: WakeAlarm, done: () -> Unit) {
        processing.hold(PROCESSING_MS)
        deadlineAlarm.armFallback(deadline = alarm == WakeAlarm.DEADLINE, FALLBACK_ALARM_MS)
        scope.launch {
            try {
                withTimeoutOrNull(BROADCAST_MS) {
                    deadlines.await().onAlarm()
                    engineHost.await()
                    if (alarm == WakeAlarm.ALERT_TEST) {
                        health.first { it.lastRecoveryAt != null }
                        engine.first { it.phase == EnginePhase.RUNNING }
                        test.onAlarm()
                    }
                }
            } finally {
                done()
            }
        }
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
        test.cancel() // un allarme vero non deve confondersi con la prova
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

    fun startAlertTest(): Job = command { test.start() }

    fun cancelAlertTest(): Job = command { test.cancel() }

    fun answerAlertTest(perceived: Set<DeliveryChannel>): Job = command { test.answer(perceived) }

    private inner class TestPhone : AlertTestPhone {
        override val appVisible: StateFlow<Boolean> get() = this@NidoRuntime.appVisible
        override val dueAt: Long? get() = testRecord.dueAt
        override val screenOn: Boolean get() = context.getSystemService(PowerManager::class.java).isInteractive
        override val serviceRunning: Boolean get() = MonitoringService.isRunning

        /** Il volume non ha un ascoltatore: si rilegge. */
        override suspend fun obstacle(): TestObstacle? {
            val status = platform.await()
            status.refresh()
            return testObstacle(health.value.copy(blockers = status.blockers.value), engine.value)
        }

        override fun arm(delayMs: Long): Boolean {
            testRecord.saveDueAt(SystemClock.elapsedRealtime() + delayMs)
            return testAlarm.set(delayMs).also { if (!it) testRecord.saveDueAt(null) }
        }

        override fun disarm() {
            testAlarm.cancel()
            testRecord.saveDueAt(null)
        }

        override fun keepAwake(ms: Long) = testLock.hold(ms)

        override suspend fun startService(): Boolean {
            val started = CompletableDeferred<Boolean>()
            testStart = started
            MonitoringService.startForAlertTest(context, this@NidoRuntime)
            return try {
                withTimeoutOrNull(SERVICE_START_MS) { started.await() } ?: false
            } finally {
                testStart = null
            }
        }
    }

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
        const val PROCESSING_MS = 20_000L

        /** Oltre 2 minuti: in AOSP due crash più ravvicinati bloccano gli avvii dal background. */
        const val FALLBACK_ALARM_MS = 150_000L

        /** Sotto i 10 secondi concessi a un broadcast in foreground. */
        const val BROADCAST_MS = 8_000L
        const val SERVICE_START_MS = 4_000L
    }
}
