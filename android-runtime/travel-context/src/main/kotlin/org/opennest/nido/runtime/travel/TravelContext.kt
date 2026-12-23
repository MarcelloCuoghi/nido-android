package org.opennest.nido.runtime.travel

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import org.opennest.core.api.PhoneMotion

/**
 * Valori da inviare come `MotionChanged` (RFC-005 §6.3): `UNKNOWN` all'inizio, poi ogni cambio di categoria e una
 * riconferma almeno ogni `motionRefreshMs`, **solo se è arrivata una lettura nuova**. Riconfermare un dato vecchio
 * ne allungherebbe la validità nel Core. Se le sorgenti finiscono, l'ultimo valore è `UNKNOWN`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun Flow<TravelInput>.toPhoneMotion(policy: TravelPolicy, elapsedMs: () -> Long): Flow<PhoneMotion> = channelFlow {
    val inputs = this@toPhoneMotion.produceIn(this)
    var evidence = TravelEvidence(policy)
    var sent = PhoneMotion.UNKNOWN
    var sentAt = elapsedMs()
    var confirmedBy: Long? = null
    send(sent)

    while (true) {
        val now = elapsedMs()
        val motion = evidence.motionAt(now)
        val refreshAt = (sentAt + policy.motionRefreshMs).takeIf { motion != PhoneMotion.UNKNOWN && evidence.latestAtMs != confirmedBy }
        if (motion != sent || (refreshAt != null && now >= refreshAt)) {
            sent = motion
            sentAt = now
            confirmedBy = evidence.latestAtMs
            send(motion)
            continue
        }
        val wakeAt = listOfNotNull(refreshAt, evidence.nextExpiry(now)).minOrNull()
        val open = select {
            inputs.onReceiveCatching { result ->
                result.exceptionOrNull()?.let { throw it }
                result.getOrNull()?.let { evidence = evidence.plus(it, elapsedMs()) } != null
            }
            if (wakeAt != null) onTimeout(wakeAt - now) { true }
        }
        if (!open) break
    }
    if (sent != PhoneMotion.UNKNOWN) send(PhoneMotion.UNKNOWN)
}
