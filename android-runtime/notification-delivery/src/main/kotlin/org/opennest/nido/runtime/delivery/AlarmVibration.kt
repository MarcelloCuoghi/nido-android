package org.opennest.nido.runtime.delivery

import android.annotation.SuppressLint
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus

/**
 * Vibrazione condivisa tra gli incidenti (ALM-017). Android non segnala una vibrazione ignorata o interrotta, per
 * esempio dalle impostazioni dell'utente: qui «accettata» vuol dire solo che la richiesta è partita.
 */
@SuppressLint("MissingPermission") // VIBRATE è nel manifest del modulo e si concede all'installazione
internal class AlarmVibration(private val vibrator: Vibrator) {
    private val owners = mutableSetOf<String>()

    @Synchronized
    fun start(owner: String): DeliveryOutcome {
        owners += owner
        return vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 1)) // riparte dal 600: in loop
    }

    /** Avviso breve. Non sostituisce una vibrazione continua: Android tiene solo l'ultima richiesta di ogni app. */
    @Synchronized
    fun once(): DeliveryOutcome =
        if (owners.isNotEmpty()) ACCEPTED else vibrate(VibrationEffect.createWaveform(longArrayOf(0, 200, 150, 200), -1))

    @Synchronized
    fun stop(owner: String) {
        owners -= owner
        if (owners.isEmpty()) vibrator.cancel()
    }

    private fun vibrate(effect: VibrationEffect): DeliveryOutcome {
        if (!vibrator.hasVibrator()) return DeliveryOutcome(DeliveryStatus.BLOCKED, "no-vibrator")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION") // unica forma con un uso prima di API 33
            vibrator.vibrate(effect, ALARM_ATTRIBUTES)
        }
        return ACCEPTED
    }
}
