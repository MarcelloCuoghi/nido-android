package org.opennest.nido.runtime.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.opennest.core.api.DeadlineUrgency
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.api.elapsedSince
import org.opennest.core.engine.DeadlineScheduler
import org.opennest.core.engine.MonotonicClock
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic

/**
 * Wake lock parziale, sempre con un timeout (AND-011). Ogni [hold] crea un lock nuovo e lo prende prima di lasciare il
 * vecchio: la documentazione non dice se un secondo `acquire(timeout)` sullo stesso lock sostituisce il primo timeout.
 */
class TimedWakeLock(context: Context, private val tag: String, private val diagnostics: (RuntimeDiagnostic) -> Unit) {
    private val power = context.getSystemService(PowerManager::class.java)
    private var held: PowerManager.WakeLock? = null

    @get:Synchronized
    internal val isHeld: Boolean get() = held?.isHeld == true

    @Synchronized
    fun hold(timeoutMs: Long) = guarded {
        val next = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag).apply { setReferenceCounted(false) }
        next.acquire(timeoutMs)
        val previous = held
        held = next
        previous?.release()
    }

    @Synchronized
    fun release() = guarded {
        val previous = held
        held = null
        previous?.release()
    }

    /** Un guasto del sistema non deve impedire di pianificare la scadenza: resta il timer. */
    private fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            diagnostics(RuntimeDiagnostic.WakeLockFailed(e.javaClass.simpleName))
        }
    }
}

/**
 * L'unico allarme di sistema delle scadenze. Il `PendingIntent` è sempre lo stesso: ogni allarme sostituisce il
 * precedente, anche di un processo terminato.
 */
class DeadlineAlarm(private val context: Context, private val diagnostics: (RuntimeDiagnostic) -> Unit) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** All'avvio può restare un allarme del processo precedente. */
    private var maySurvive = true
    private var used = false

    /** Istante dell'ultimo allarme impostato, anche se già scattato; `null` se tolto. */
    @get:Synchronized
    internal var armedAt: Long? = null
        private set

    fun canBeExact(): Boolean = alarms.canScheduleExactAlarms()

    /** `true` se esatto, `false` se non esatto (senza permesso, o se l'esatto fallisce), `null` se non impostato. */
    @Synchronized
    fun set(delayMs: Long, exact: Boolean): Boolean? {
        used = true
        return arm(delayMs, exact)
    }

    private fun arm(delayMs: Long, exact: Boolean): Boolean? {
        maySurvive = true
        val at = SystemClock.elapsedRealtime() + delayMs
        val type = AlarmManager.ELAPSED_REALTIME_WAKEUP
        armedAt = at
        if (exact && guarded { alarms.setExactAndAllowWhileIdle(type, at, intent()) }) return true
        return if (guarded { alarms.setAndAllowWhileIdle(type, at, intent()) }) false else null.also { armedAt = null }
    }

    @Synchronized
    fun cancel() {
        used = true
        armedAt = null
        if (maySurvive && guarded { alarms.cancel(intent()) }) maySurvive = false
    }

    /**
     * Un allarme ha svegliato il processo. Se era quello delle scadenze ([deadline]) è già consumato: se il processo
     * termina prima che l'engine ripianifichi, la scadenza andrebbe persa. Se era quello della prova di vitalità, la
     * scadenza può essere ancora impostata e la riserva la ritarderebbe. Non fa nulla se lo scheduler ha già deciso.
     */
    @Synchronized
    fun armFallback(deadline: Boolean, delayMs: Long) {
        if (deadline && !used) arm(delayMs, canBeExact())
    }

    private fun guarded(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: RuntimeException) { // per esempio il permesso revocato tra il controllo e la chiamata
        diagnostics(RuntimeDiagnostic.DeadlineAlarmFailed(e.javaClass.simpleName))
        false
    }

    private fun intent() = wakeIntent(context, action = null)
}

private const val ACTION_LIVENESS = "org.opennest.nido.runtime.service.LIVENESS"
private const val ACTION_ALERT_TEST = "org.opennest.nido.runtime.service.ALERT_TEST"

/** [action] distingue allarmi indipendenti verso lo stesso receiver; `null` = scadenza dell'engine. */
private fun wakeIntent(context: Context, action: String?): PendingIntent = PendingIntent.getBroadcast(
    context,
    0,
    Intent(context, DeadlineAlarmReceiver::class.java).setAction(action).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/**
 * Allarme di sistema della prova di vitalità (AND-025). Le scadenze dell'engine hanno la precedenza:
 * - non è mai esatto. In AOSP gli allarmi non esatti hanno in Doze una quota propria, più bassa: con il permesso di
 *   allarme esatto la prova non consuma quella delle scadenze. Senza permesso la quota è la stessa per entrambe,
 *   quindi la prova non si chiede prima di [minSharedQuotaMs];
 * - se una scadenza cade entro [joinMs] dopo la prova, la prova aspetta il suo allarme.
 *
 * Arriva a [DeadlineAlarmReceiver] come le scadenze: ogni risveglio serve a entrambe.
 */
class LivenessAlarm(
    private val context: Context,
    private val deadlines: DeadlineAlarm,
    private val joinMs: Long,
    private val minSharedQuotaMs: Long,
    private val diagnostics: (RuntimeDiagnostic) -> Unit,
) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** `null` toglie l'allarme. */
    fun set(delayMs: Long?) {
        try {
            val intent = wakeIntent(context, ACTION_LIVENESS)
            if (delayMs == null) return alarms.cancel(intent)
            val delay = if (deadlines.canBeExact()) delayMs else delayMs.coerceAtLeast(minSharedQuotaMs)
            val at = SystemClock.elapsedRealtime() + delay
            val deadline = deadlines.armedAt
            // Resta impostato, solo più tardi: la scadenza potrebbe essere annullata.
            val shifted = if (deadline != null && deadline in at..at + joinMs) at + joinMs else at
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, shifted, intent)
        } catch (e: RuntimeException) {
            diagnostics(RuntimeDiagnostic.LivenessAlarmFailed(e.javaClass.simpleName))
        }
    }
}

/**
 * Scadenze dell'engine con la CPU che può sospendersi (RFC-005 §8.1, AND-011). Tre mezzi insieme:
 * - un timer del processo, che dopo una sospensione è in ritardo di quanto è durata;
 * - in `CRITICAL_WINDOW`, un wake lock fino alla scadenza più [marginMs];
 * - un allarme di sistema, esatto se concesso, che sveglia il telefono e fa ripartire un processo terminato.
 *
 * Chi arriva per primo consegna la scadenza, una volta sola. Alla consegna [processing] tiene sveglia la CPU per
 * [processingMs]: l'engine elabora il `Tick` su un altro thread. Un allarme di riserva dopo [fallbackMs] vale finché
 * l'engine non ripianifica: copre un processo terminato prima.
 *
 * Non garantisce la puntualità: in Doze gli allarmi hanno una frequenza limitata e l'OEM può intervenire. Il ritardo
 * si legge da [RuntimeDiagnostic.DeadlineFired] (AND-T25).
 */
class WakeDeadlineScheduler(
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val alarm: DeadlineAlarm,
    private val window: TimedWakeLock,
    private val processing: TimedWakeLock,
    private val marginMs: Long,
    private val processingMs: Long,
    private val fallbackMs: Long,
    private val diagnostics: (RuntimeDiagnostic) -> Unit,
) : DeadlineScheduler {
    private class Pending(val at: MonotonicInstant, val urgency: DeadlineUrgency, val exact: Boolean, val onDeadline: () -> Unit) {
        var timer: Job? = null

        /** Come [DeadlineAlarm.set]. */
        var alarmExact: Boolean? = null
    }

    private var pending: Pending? = null

    @Synchronized
    override fun scheduleAt(at: MonotonicInstant, urgency: DeadlineUrgency, onDeadline: () -> Unit) {
        val previous = pending
        val next = Pending(at, urgency, alarm.canBeExact(), onDeadline)
        pending = next
        // Il timer si rifà sempre: non conta il tempo passato con la CPU sospesa. E per primo: non dipende dal sistema.
        previous?.timer?.cancel()
        next.timer = scope.launch {
            while (true) {
                val left = remainingMs(at)
                if (left <= 0L) break
                delay(left)
            }
            fire(next, byAlarm = false)
        }
        // L'engine ripianifica a ogni input, quasi sempre la stessa scadenza: lock e allarme riusciti valgono ancora.
        val same = previous != null && previous.at == at && previous.urgency == urgency && previous.exact == next.exact
        val remaining = remainingMs(at)
        if (remaining == 0L) processing.hold(processingMs) // la CPU non si fermi prima che il timer parta
        if (urgency != DeadlineUrgency.CRITICAL_WINDOW) {
            window.release()
        } else if (!same || !window.isHeld) {
            window.hold(remaining + marginMs)
        }
        when {
            remaining == 0L -> alarm.cancel()
            same && previous?.alarmExact == next.exact -> next.alarmExact = next.exact
            else -> next.alarmExact = alarm.set(remaining, next.exact)
        }
    }

    /** Il permesso di allarme esatto è cambiato: l'engine non lo sa e potrebbe non ripianificare a lungo. */
    @Synchronized
    fun rearm() {
        pending?.let { scheduleAt(it.at, it.urgency, it.onDeadline) }
    }

    @Synchronized
    override fun cancel() {
        pending?.timer?.cancel()
        pending = null
        window.release()
        alarm.cancel()
    }

    /** È arrivato un allarme: può essere di una scadenza già sostituita, quindi si guarda solo quella corrente. */
    fun onAlarm() {
        val current = synchronized(this) { pending } ?: return
        if (remainingMs(current.at) == 0L) fire(current, byAlarm = true)
    }

    private fun fire(fired: Pending, byAlarm: Boolean) {
        synchronized(this) {
            if (pending !== fired) return // sostituita, annullata o già consegnata dall'altro mezzo
            pending = null
            processing.hold(processingMs)
            window.release()
            alarm.set(fallbackMs, fired.exact) // l'engine lo sostituisce o lo annulla appena elaborato il `Tick`
        }
        fired.onDeadline()
        if (byAlarm) fired.timer?.cancel()
        val lateness = clock.now().elapsedSince(fired.at) ?: return
        diagnostics(RuntimeDiagnostic.DeadlineFired(fired.urgency, lateness, byAlarm))
    }

    /** Boot diverso: già scaduta (RFC-003 §2). */
    private fun remainingMs(at: MonotonicInstant): Long = (at.elapsedSince(clock.now()) ?: 0L).coerceAtLeast(0L)
}

/**
 * Allarme del test d'avviso (RFC-005 §9.5): solo esatto, perché è l'allarme esatto a permettere l'avvio del servizio dal
 * background.
 */
class AlertTestAlarm(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** `false` se il sistema lo rifiuta. */
    fun set(delayMs: Long): Boolean = try {
        val at = SystemClock.elapsedRealtime() + delayMs
        alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, wakeIntent(context, ACTION_ALERT_TEST))
        true
    } catch (_: RuntimeException) {
        false
    }

    fun cancel() = alarms.cancel(wakeIntent(context, ACTION_ALERT_TEST))
}

/**
 * Riceve gli allarmi delle scadenze, della prova di vitalità e del test d'avviso.
 * Il sistema tiene sveglia la CPU solo durante `onReceive`: l'host prende il proprio
 * wake lock prima di ritornare. `goAsync` tiene il processo tra quelli da non terminare finché l'host non ha finito.
 */
class DeadlineAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val result: PendingResult? = goAsync()
        val alarm = when (intent?.action) {
            ACTION_LIVENESS -> WakeAlarm.LIVENESS
            ACTION_ALERT_TEST -> WakeAlarm.ALERT_TEST
            else -> WakeAlarm.DEADLINE
        }
        (context.applicationContext as MonitoringHostProvider).monitoringHost.onWakeAlarm(alarm) { result?.finish() }
    }
}
