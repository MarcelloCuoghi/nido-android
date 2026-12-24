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
 * Scadenze dell'engine con la CPU che può sospendersi (RFC-005 §8.1, AND-011). Tre mezzi insieme:
 * - un timer del processo, puntuale finché la CPU è sveglia;
 * - in `CRITICAL_WINDOW`, un wake lock fino alla scadenza più [marginMs];
 * - un allarme di sistema, esatto se concesso, che sveglia il telefono e fa ripartire un processo terminato.
 *
 * Chi arriva per primo consegna la scadenza, una volta sola. Alla consegna [processing] tiene sveglia la CPU per
 * [processingMs]: l'engine elabora il `Tick` su un altro thread.
 *
 * Non garantisce la puntualità: in Doze gli allarmi hanno una frequenza limitata e l'OEM può intervenire. Il ritardo
 * si legge da [RuntimeDiagnostic.DeadlineFired] (AND-T25).
 */
class WakeDeadlineScheduler(
    private val context: Context,
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val processing: TimedWakeLock,
    private val marginMs: Long,
    private val processingMs: Long,
    private val diagnostics: (RuntimeDiagnostic) -> Unit,
) : DeadlineScheduler {
    private class Pending(
        val at: MonotonicInstant,
        val urgency: DeadlineUrgency,
        val exact: Boolean,
        var onDeadline: () -> Unit,
    ) {
        var timer: Job? = null
    }

    private val alarms = context.getSystemService(AlarmManager::class.java)
    internal val window = TimedWakeLock(context, "nido:critical-window", diagnostics)
    private var pending: Pending? = null

    /** All'avvio può restare un allarme del processo precedente. */
    private var alarmMaySurvive = true

    @Synchronized
    override fun scheduleAt(at: MonotonicInstant, urgency: DeadlineUrgency, onDeadline: () -> Unit) {
        val exact = alarms.canScheduleExactAlarms()
        pending?.let {
            // L'engine ripianifica a ogni input, quasi sempre la stessa scadenza: allarme, timer e lock valgono ancora.
            if (it.at == at && it.urgency == urgency && it.exact == exact) {
                it.onDeadline = onDeadline
                return
            }
            it.timer?.cancel()
        }
        val next = Pending(at, urgency, exact, onDeadline)
        pending = next
        val remaining = remainingMs(at)
        // Il timer per primo: è l'unico mezzo che non dipende dal sistema.
        next.timer = scope.launch {
            while (true) {
                val left = remainingMs(at)
                if (left <= 0L) break
                delay(left)
            }
            fire(next, byAlarm = false)
        }
        if (urgency == DeadlineUrgency.CRITICAL_WINDOW) window.hold(remaining + marginMs) else window.release()
        if (remaining > 0L) setAlarm(SystemClock.elapsedRealtime() + remaining, exact) else cancelAlarm()
    }

    @Synchronized
    override fun cancel() {
        pending?.timer?.cancel()
        pending = null
        window.release()
        cancelAlarm()
    }

    /** È arrivato un allarme: può essere di una scadenza già sostituita, quindi si guarda solo quella corrente. */
    fun onAlarm() {
        val current = synchronized(this) { pending } ?: return
        if (remainingMs(current.at) <= 0L) fire(current, byAlarm = true)
    }

    private fun fire(fired: Pending, byAlarm: Boolean) {
        val onDeadline = synchronized(this) {
            if (pending !== fired) return // sostituita, annullata o già consegnata dall'altro mezzo
            pending = null
            processing.hold(processingMs)
            window.release()
            cancelAlarm()
            fired.onDeadline
        }
        if (byAlarm) fired.timer?.cancel()
        onDeadline()
        val lateness = clock.now().elapsedSince(fired.at) ?: return
        diagnostics(RuntimeDiagnostic.DeadlineFired(fired.urgency, lateness, byAlarm))
    }

    /** Boot diverso: già scaduta (RFC-003 §2). */
    private fun remainingMs(at: MonotonicInstant): Long = (at.elapsedSince(clock.now()) ?: 0L).coerceAtLeast(0L)

    private fun setAlarm(atElapsedMs: Long, exact: Boolean) {
        alarmMaySurvive = true
        val type = AlarmManager.ELAPSED_REALTIME_WAKEUP
        if (exact) {
            try {
                alarms.setExactAndAllowWhileIdle(type, atElapsedMs, alarmIntent())
                return
            } catch (e: RuntimeException) { // permesso revocato tra il controllo e la chiamata
                diagnostics(RuntimeDiagnostic.DeadlineAlarmFailed(e.javaClass.simpleName))
            }
        }
        try {
            alarms.setAndAllowWhileIdle(type, atElapsedMs, alarmIntent())
        } catch (e: RuntimeException) {
            diagnostics(RuntimeDiagnostic.DeadlineAlarmFailed(e.javaClass.simpleName))
        }
    }

    private fun cancelAlarm() {
        if (!alarmMaySurvive) return
        try {
            alarms.cancel(alarmIntent())
            alarmMaySurvive = false
        } catch (e: RuntimeException) {
            diagnostics(RuntimeDiagnostic.DeadlineAlarmFailed(e.javaClass.simpleName))
        }
    }

    /** Sempre lo stesso: ogni allarme sostituisce il precedente, anche di un processo terminato. */
    private fun alarmIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, DeadlineAlarmReceiver::class.java).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}

/**
 * Riceve l'allarme delle scadenze. Il sistema tiene sveglia la CPU solo durante `onReceive`: l'host prende il proprio
 * wake lock prima di ritornare.
 */
class DeadlineAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        (context.applicationContext as MonitoringHostProvider).monitoringHost.onDeadlineAlarm()
    }
}
