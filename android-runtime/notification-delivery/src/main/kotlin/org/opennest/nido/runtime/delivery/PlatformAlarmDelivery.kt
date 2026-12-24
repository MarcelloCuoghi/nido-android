package org.opennest.nido.runtime.delivery

import android.content.Context
import android.media.AudioManager
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IntentKind
import org.opennest.core.api.MonitoringClass
import org.opennest.core.engine.AlertDelivery
import org.opennest.core.engine.DeliveryUpdate

/**
 * Consegna degli avvisi (RFC-005 §9). `ACCEPTED_BY_PLATFORM` vuol dire che Android ha accettato la richiesta, non che
 * qualcuno abbia visto o sentito. Un canale bloccato non ferma gli altri: ognuno ha il proprio stato e il proprio lock.
 *
 * [classOf]: classe del dispositivo, solo per i testi. [keepAwake]: tiene sveglia la CPU durante la consegna, che è una
 * finestra critica (§8.1).
 */
class PlatformAlarmDelivery internal constructor(
    context: Context,
    scope: CoroutineScope,
    icon: Int,
    tone: AlarmTone,
    private val classOf: (DeviceId) -> MonitoringClass?,
    private val keepAwake: () -> Unit,
) : AlertDelivery {
    constructor(
        context: Context,
        scope: CoroutineScope,
        icon: Int,
        classOf: (DeviceId) -> MonitoringClass?,
        keepAwake: () -> Unit,
    ) : this(context, scope, icon, LoopingTone(), classOf, keepAwake)

    /** Un esito perso lascerebbe un incidente critico in silenzio: si scarta solo il più vecchio, e mai in pratica. */
    private val mutableUpdates = MutableSharedFlow<DeliveryUpdate>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val updates: Flow<DeliveryUpdate> = mutableUpdates

    private val notifications = AlertNotifications(context, icon)
    private val vibration = AlarmVibration(context.getSystemService(VibratorManager::class.java).defaultVibrator)
    internal val audio = AlarmAudio(context.getSystemService(AudioManager::class.java), scope, tone, AUDIO_CHECK_MS) { key, outcome ->
        mutableUpdates.tryEmit(DeliveryUpdate(key, outcome))
    }

    /** Ultimo `intentSeq` per incidente o sessione, per canale. L'oggetto fa anche da lock del canale. */
    private class Sequence : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > MAX_OWNERS
    }

    private val sequences = DeliveryChannel.entries.associateWith { Sequence() }

    override suspend fun execute(intent: AlarmIntent): DeliveryOutcome {
        keepAwake()
        val owner = intent.incidentId?.let { "incident:${it.value}" } ?: "session:${intent.deviceId?.value}"
        val caller = currentCoroutineContext()
        val sequence = sequences.getValue(intent.channel)
        return synchronized(sequence) {
            caller.ensureActive() // annullata mentre attendeva: il suono non parte (ENG-018)
            if (intent.incidentId != null) {
                val last = sequence[owner]
                if (last != null && intent.intentSeq < last) return DeliveryOutcome(DeliveryStatus.UNKNOWN, "superseded")
                sequence[owner] = intent.intentSeq
            }
            try {
                deliver(owner, intent)
            } catch (e: RuntimeException) {
                DeliveryOutcome(DeliveryStatus.FAILED, "exception:${e.javaClass.simpleName}")
            }
        }
    }

    private fun deliver(owner: String, intent: AlarmIntent): DeliveryOutcome {
        val stop = intent.kind == IntentKind.ALERT_STOP
        return when (intent.channel) {
            DeliveryChannel.SYSTEM_NOTIFICATION ->
                if (stop) accepted { notifications.remove(owner) } else notifications.show(owner, intent, intent.deviceId?.let(classOf))
            DeliveryChannel.LOCAL_AUDIO -> when {
                stop -> accepted { audio.stop(owner) }
                intent.continuous -> audio.start(owner, intent.idempotencyKey, intent.intensity)
                else -> DeliveryOutcome(DeliveryStatus.FAILED, "single-sound-unsupported") // nessuna policy lo chiede
            }
            DeliveryChannel.VIBRATION -> when {
                stop -> accepted { vibration.stop(owner) }
                intent.continuous -> vibration.start(owner)
                else -> vibration.once()
            }
            // L'interfaccia mostra gli incidenti dallo snapshot dell'engine: non c'è nulla da inviare.
            DeliveryChannel.IN_APP -> ACCEPTED
            DeliveryChannel.REMOTE_MESSAGE -> DeliveryOutcome(DeliveryStatus.FAILED, "remote-unsupported") // fuori dalla 0.x
        }
    }

    private inline fun accepted(block: () -> Unit): DeliveryOutcome {
        block()
        return ACCEPTED
    }

    private companion object {
        const val AUDIO_CHECK_MS = 1_500L
        const val MAX_OWNERS = 256
    }
}
