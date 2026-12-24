package org.opennest.nido

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.AlarmLevel
import org.opennest.core.api.AlertIntensity
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeliveryStatus
import org.opennest.core.api.IntentKind
import org.opennest.core.engine.AlertDelivery
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.opennest.nido.runtime.delivery.ALERT_TEST_INCIDENT
import java.util.concurrent.ConcurrentHashMap

/** Perché il test non può partire (AND-027). */
internal enum class TestObstacle { NOT_READY, MONITORING, BLUETOOTH_PERMISSION, NOTIFICATIONS, EXACT_ALARM, VOLUME }

/** All'istante dell'allarme il percorso non era quello di un allarme vero: non vale né come superato né come fallito. */
internal enum class InvalidTest { NOT_ALLOWED, ALARM_REFUSED, SCREEN_ON, APP_VISIBLE, SERVICE_RUNNING }

internal data class AlertTestReport(
    /** L'allarme esatto non è scattato, o è scattato troppo tardi. */
    val alarmMissed: Boolean = false,
    /** App aperta prima della durata minima: ad app visibile il suono può partire anche dove in background è bloccato. */
    val openedTooSoon: Boolean = false,
    val serviceRefused: Boolean = false,
    /** Canali rifiutati dal telefono o che si sono interrotti. */
    val refused: Set<DeliveryChannel> = emptySet(),
    /** Canali che l'utente non ha percepito. */
    val notPerceived: Set<DeliveryChannel> = emptySet(),
) {
    val passed: Boolean get() = !alarmMissed && !openedTooSoon && !serviceRefused && refused.isEmpty() && notPerceived.isEmpty()
}

internal sealed interface AlertTestState {
    data object Idle : AlertTestState

    /** In attesa che l'app non sia più visibile, poi dell'allarme. */
    data object Armed : AlertTestState

    data object Running : AlertTestState

    data class Asking(val refused: Set<DeliveryChannel>) : AlertTestState

    data class Invalid(val reason: InvalidTest) : AlertTestState

    data class Done(val report: AlertTestReport) : AlertTestState
}

/** Un monitoraggio attivo tiene già acceso il servizio: il test riuscirebbe anche dove un allarme vero non partirebbe. */
internal fun testObstacle(health: RuntimeHealthSnapshot, engine: EngineSnapshot): TestObstacle? = when {
    health.lastRecoveryAt == null || engine.phase != EnginePhase.RUNNING -> TestObstacle.NOT_READY
    health.monitoredDeviceIds.isNotEmpty() || engine.sessions.isNotEmpty() || engine.openIncidents.isNotEmpty() -> TestObstacle.MONITORING
    RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING in health.blockers -> TestObstacle.BLUETOOTH_PERMISSION
    RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING in health.blockers || RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED in health.blockers ->
        TestObstacle.NOTIFICATIONS
    RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING in health.blockers -> TestObstacle.EXACT_ALARM
    RuntimeBlocker.ALARM_VOLUME_MUTED in health.blockers -> TestObstacle.VOLUME
    else -> null
}

internal data class AlertTestTiming(
    /** Da quando l'app non è più visibile. Più lungo del periodo in cui Android la considera ancora visibile (§9.5). */
    val delayMs: Long,
    /** Ritardo oltre il quale l'allarme conta come non scattato. */
    val toleranceMs: Long,
    /** Perché emergano anche i guasti successivi all'avvio. */
    val minMs: Long,
    val maxMs: Long,
)

/** Ciò che il test usa del telefono. */
internal interface AlertTestPhone {
    val appVisible: StateFlow<Boolean>

    /** Ora prevista dell'allarme impostato, o `null`. Sopravvive al processo; stessa base dei tempi di [AlertTest]. */
    val dueAt: Long?
    val screenOn: Boolean
    val serviceRunning: Boolean

    /** Riletto dal telefono a ogni chiamata. */
    suspend fun obstacle(): TestObstacle?

    /** Allarme esatto; `false` se rifiutato. Quando scatta si chiama [AlertTest.onAlarm]. */
    fun arm(delayMs: Long): Boolean

    fun disarm()

    /** Tiene sveglia la CPU mentre l'avviso suona. */
    fun keepAwake(ms: Long)

    /** Avvia il servizio in foreground dal background; `false` se il sistema lo rifiuta. */
    suspend fun startService(): Boolean
}

/**
 * Test d'avviso (RFC-005 §9.5, AND-027): stesso percorso di un allarme vero, dal servizio avviato dal background a schermo
 * spento. Non passa dal Core. [delivery] è della stessa classe di quella degli allarmi, ma un'istanza a parte: gli esiti
 * del test non arrivano all'engine.
 */
internal class AlertTest(
    private val scope: CoroutineScope,
    private val phone: AlertTestPhone,
    private val delivery: AlertDelivery,
    private val timing: AlertTestTiming,
    private val now: () -> Long,
    private val save: (passed: Boolean) -> Unit,
) {
    private val lock = Mutex()
    private var arming: Job? = null
    private var job: Job? = null
    private var sequence = 0L
    private val mutableState = MutableStateFlow<AlertTestState>(AlertTestState.Idle)
    val state: StateFlow<AlertTestState> = mutableState.asStateFlow()

    /** Vero da prima dell'avvio del servizio a dopo lo stop dell'avviso: il servizio vive quanto il test. */
    private val mutableRunning = MutableStateFlow(false)
    val running: StateFlow<Boolean> = mutableRunning.asStateFlow()

    suspend fun start() = lock.withLock {
        if (mutableRunning.value) return@withLock
        arming?.cancelAndJoin()
        phone.disarm()
        if (phone.obstacle() != null) {
            mutableState.value = AlertTestState.Invalid(InvalidTest.NOT_ALLOWED)
            return@withLock
        }
        // Subito: così allarme mai scattato, processo terminato e domande senza risposta valgono come non superato.
        save(false)
        mutableState.value = AlertTestState.Armed
        arming = scope.launch { armWhenHidden() }
    }

    /** L'allarme parte solo con l'app non visibile: altrimenti il servizio partirebbe per la visibilità recente. */
    private suspend fun armWhenHidden() {
        phone.appVisible.first { visible ->
            when {
                !visible -> {
                    val refused = !phone.arm(timing.delayMs)
                    if (refused) mutableState.value = AlertTestState.Invalid(InvalidTest.ALARM_REFUSED)
                    refused
                }
                isLate(phone.dueAt) -> {
                    phone.disarm()
                    finish(AlertTestReport(alarmMissed = true))
                    true
                }
                else -> {
                    phone.disarm()
                    false
                }
            }
        }
    }

    private fun isLate(dueAt: Long?) = dueAt != null && now() - dueAt > timing.toleranceMs

    /**
     * Da chiamare all'avvio del processo, prima di [onAlarm]. Se il processo è terminato durante l'attesa, all'apertura
     * dell'app la prova si chiude: non deve suonare quando nessuno se l'aspetta più. Se è terminato mentre suonava, toglie la
     * notifica rimasta.
     */
    suspend fun resume() = lock.withLock {
        delivery.execute(intent(IntentKind.ALERT_STOP, sequence++, DeliveryChannel.SYSTEM_NOTIFICATION))
        if (phone.dueAt == null) return@withLock
        arming = scope.launch {
            phone.appVisible.first { it }
            val late = isLate(phone.dueAt)
            phone.disarm()
            if (late) finish(AlertTestReport(alarmMissed = true))
        }
    }

    /** Rinuncia, o monitoraggio che si abilita: al ritorno nulla suona più. Una prova senza risposte resta non superata. */
    suspend fun cancel() = lock.withLock {
        arming?.cancelAndJoin()
        phone.disarm()
        job?.cancelAndJoin()
        job = null
        when (mutableState.value) {
            AlertTestState.Armed, AlertTestState.Running, is AlertTestState.Asking -> mutableState.value = AlertTestState.Idle
            AlertTestState.Idle, is AlertTestState.Invalid, is AlertTestState.Done -> Unit
        }
    }

    /** L'allarme può arrivare in un processo nuovo, che non ricorda di averlo impostato. Ritorna a servizio avviato. */
    suspend fun onAlarm() = lock.withLock {
        if (mutableRunning.value) return@withLock
        val dueAt = phone.dueAt ?: return@withLock // annullato mentre l'allarme era in consegna
        arming?.cancelAndJoin()
        phone.disarm()
        if (isLate(dueAt)) {
            finish(AlertTestReport(alarmMissed = true))
            return@withLock
        }
        val invalid = when {
            phone.obstacle() != null -> InvalidTest.NOT_ALLOWED
            phone.appVisible.value -> InvalidTest.APP_VISIBLE
            phone.screenOn -> InvalidTest.SCREEN_ON
            phone.serviceRunning -> InvalidTest.SERVICE_RUNNING
            else -> null
        }
        if (invalid != null) {
            mutableState.value = AlertTestState.Invalid(invalid)
            return@withLock
        }
        phone.keepAwake(timing.maxMs + STOP_MS)
        mutableState.value = AlertTestState.Running
        mutableRunning.value = true
        val started = CompletableDeferred<Unit>()
        // Nello scope del processo: se chi attende rinuncia, il test prosegue.
        job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                if (phone.startService()) {
                    started.complete(Unit)
                    val refused = play()
                    if (refused == null) finish(AlertTestReport(openedTooSoon = true)) else mutableState.value = AlertTestState.Asking(refused)
                } else {
                    finish(AlertTestReport(serviceRefused = true))
                }
            } finally {
                mutableRunning.value = false
                started.complete(Unit)
            }
        }
        started.await()
    }

    /**
     * Suona finché l'utente non apre l'app, al massimo per `maxMs`. Restituisce i canali che il telefono non ha accettato,
     * o `null` se l'app è stata aperta prima di `minMs`.
     */
    private suspend fun play(): Set<DeliveryChannel>? {
        val accepted = ConcurrentHashMap.newKeySet<DeliveryChannel>()
        val broken = ConcurrentHashMap.newKeySet<DeliveryChannel>()
        val alert = sequence++
        val updates = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            delivery.updates.collect { update ->
                CHANNELS.filter { keyOf(alert, it) == update.idempotencyKey && update.outcome.status != DeliveryStatus.ACCEPTED_BY_PLATFORM }
                    .forEach(broken::add)
            }
        }
        val sends = CHANNELS.map { channel ->
            // Nello scope del processo: una chiamata di sistema bloccata non si interrompe e non deve bloccare chi annulla.
            scope.launch { if (delivery.execute(intent(IntentKind.ALERT, alert, channel)).status == DeliveryStatus.ACCEPTED_BY_PLATFORM) accepted += channel }
        }
        try {
            if (withTimeoutOrNull(timing.minMs) { phone.appVisible.first { it } } != null) return null
            withTimeoutOrNull(timing.maxMs - timing.minMs) { phone.appVisible.first { it } }
        } finally {
            sends.forEach { it.cancel() } // una consegna ancora bloccata vale come rifiutata
            updates.cancel()
            withContext(NonCancellable) { stop() }
        }
        return CHANNELS - (accepted - broken)
    }

    /**
     * Ogni canale si ferma per conto suo. Chi attende rinuncia dopo [STOP_MS], ma lo stop resta in coda: un avvio lento si
     * spegne appena finisce.
     */
    private suspend fun stop() {
        val stop = sequence++
        val stops = CHANNELS.map { channel -> scope.launch { delivery.execute(intent(IntentKind.ALERT_STOP, stop, channel)) } }
        withTimeoutOrNull(STOP_MS) { stops.joinAll() }
    }

    suspend fun answer(perceived: Set<DeliveryChannel>) = lock.withLock {
        val asking = mutableState.value as? AlertTestState.Asking ?: return@withLock
        finish(AlertTestReport(refused = asking.refused, notPerceived = CHANNELS - perceived))
    }

    private fun finish(report: AlertTestReport) {
        save(report.passed)
        mutableState.value = AlertTestState.Done(report)
    }

    private fun keyOf(sequence: Long, channel: DeliveryChannel) = "alert-test/$sequence/$channel"

    /** Come il primo passo di un allarme critico. */
    private fun intent(kind: IntentKind, sequence: Long, channel: DeliveryChannel) = AlarmIntent(
        keyOf(sequence, channel), kind, ALERT_TEST_INCIDENT, null, null, AlarmLevel.CRITICAL, channel, AlertIntensity.NORMAL,
        continuous = channel != DeliveryChannel.SYSTEM_NOTIFICATION, 0, sequence, null, emptySet(),
    )

    companion object {
        val CHANNELS: Set<DeliveryChannel> =
            setOf(DeliveryChannel.LOCAL_AUDIO, DeliveryChannel.VIBRATION, DeliveryChannel.SYSTEM_NOTIFICATION)
        private const val STOP_MS = 5_000L
    }
}
