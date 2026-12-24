package org.opennest.nido.runtime.delivery

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus

/**
 * Vibrazione condivisa tra gli incidenti (ALM-017). Android non segnala una vibrazione ignorata o interrotta, per
 * esempio dalle impostazioni dell'utente: qui «accettata» vuol dire solo che la richiesta è partita.
 *
 * In AOSP lo spegnimento dello schermo con il tasto annulla ogni vibrazione delle app, anche d'allarme. Per questo
 * quella continua si richiede di nuovo a ogni spegnimento e, come rete di sicurezza, ogni [REPEAT_MS].
 *
 * [start], [once] e [stop] si chiamano con [lock] preso.
 */
@SuppressLint("MissingPermission") // VIBRATE è nel manifest del modulo e si concede all'installazione
internal class AlarmVibration(
    private val context: Context,
    private val vibrator: Vibrator,
    private val scope: CoroutineScope,
    private val lock: Mutex,
    private val keepAwake: () -> Unit,
    private val report: (idempotencyKey: String, outcome: DeliveryOutcome) -> Unit,
) {
    /** Incidente → chiave dell'ultimo `ALERT`. */
    private val owners = mutableMapOf<String, String>()
    private var repeat: Job? = null

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            keepAwake() // finita la vibrazione la CPU potrebbe sospendersi prima della nuova richiesta
            scope.launch {
                delay(AFTER_SCREEN_OFF_MS) // dopo l'annullamento del sistema, che riceve lo stesso evento
                renew()
            }
        }
    }

    fun start(owner: String, key: String): DeliveryOutcome {
        if (!vibrator.hasVibrator()) return NO_VIBRATOR
        owners[owner] = key
        vibrateContinuously()
        if (repeat == null) {
            repeat = scope.launch {
                while (true) {
                    delay(REPEAT_MS)
                    renew()
                }
            }
            val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(screenOff, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @SuppressLint("UnspecifiedRegisterReceiverFlag") // il flag esiste da API 33; l'evento è riservato al sistema
                context.registerReceiver(screenOff, filter)
            }
        }
        return ACCEPTED
    }

    /**
     * Avviso breve. Non sostituisce una vibrazione continua, perché Android tiene solo l'ultima richiesta di ogni app:
     * allora si rinnova quella, così un guasto si vede anche qui.
     */
    fun once(): DeliveryOutcome {
        if (!vibrator.hasVibrator()) return NO_VIBRATOR
        if (owners.isEmpty()) vibrate(VibrationEffect.createWaveform(longArrayOf(0, 200, 150, 200), -1)) else vibrateContinuously()
        return ACCEPTED
    }

    fun stop(owner: String) {
        owners.remove(owner)
        if (owners.isNotEmpty()) return
        vibrator.cancel() // per primo: un errore qui sotto non deve lasciarla accesa
        if (repeat != null) {
            repeat?.cancel()
            repeat = null
            try {
                context.unregisterReceiver(screenOff)
            } catch (_: IllegalArgumentException) {
                // la registrazione non era riuscita
            }
        }
    }

    private suspend fun renew() = lock.withLock {
        if (owners.isEmpty()) return@withLock
        try {
            vibrateContinuously()
        } catch (e: RuntimeException) {
            val outcome = DeliveryOutcome(DeliveryStatus.FAILED, "vibration:${e.javaClass.simpleName}")
            owners.values.forEach { report(it, outcome) }
        }
    }

    /** Periodo di 1 s, di cui [REPEAT_MS] è un multiplo: il rinnovo non cambia il ritmo. */
    private fun vibrateContinuously() = vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 1))

    private fun vibrate(effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION") // unica forma con un uso prima di API 33
            vibrator.vibrate(effect, ALARM_ATTRIBUTES)
        }
    }

    internal companion object {
        const val AFTER_SCREEN_OFF_MS = 500L
        const val REPEAT_MS = 5_000L
        val NO_VIBRATOR = DeliveryOutcome(DeliveryStatus.BLOCKED, "no-vibrator")
    }
}
