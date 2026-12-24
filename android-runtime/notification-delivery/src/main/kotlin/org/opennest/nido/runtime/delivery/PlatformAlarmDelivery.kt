package org.opennest.nido.runtime.delivery

import android.content.Context
import android.media.AudioManager
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
 * qualcuno abbia visto o sentito. Un canale bloccato non ferma gli altri: ognuno ha il proprio stato e il proprio lock,
 * e chi lo attende non occupa un thread. Le chiamate al sistema stanno su [io], non sui thread che servono all'engine.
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
    private val io: CoroutineDispatcher,
) : AlertDelivery {
    constructor(
        context: Context,
        scope: CoroutineScope,
        icon: Int,
        classOf: (DeviceId) -> MonitoringClass?,
        keepAwake: () -> Unit,
    ) : this(context, scope, icon, LoopingTone(), classOf, keepAwake, Dispatchers.IO)

    /** Un esito perso lascerebbe un incidente critico in silenzio: si scarta solo il più vecchio, e mai in pratica. */
    private val mutableUpdates = MutableSharedFlow<DeliveryUpdate>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val updates: Flow<DeliveryUpdate> = mutableUpdates

    /** Ultimo `intentSeq` per incidente. */
    private class Lane {
        val lock = Mutex()
        val sequence = object : LinkedHashMap<String, Long>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean = size > MAX_OWNERS
        }
    }

    private val lanes = DeliveryChannel.entries.associateWith { Lane() }
    private val notifications = AlertNotifications(context, icon)
    private val background = CoroutineScope(scope.coroutineContext + io)
    private val vibration = AlarmVibration(
        context, context.getSystemService(VibratorManager::class.java).defaultVibrator, background,
        lanes.getValue(DeliveryChannel.VIBRATION).lock, keepAwake, ::update,
    )
    internal val audio = AlarmAudio(
        context.getSystemService(AudioManager::class.java), background, tone,
        lanes.getValue(DeliveryChannel.LOCAL_AUDIO).lock, AUDIO_CHECK_MS, ::update,
    )

    private fun update(key: String, outcome: DeliveryOutcome) {
        mutableUpdates.tryEmit(DeliveryUpdate(key, outcome))
    }

    override suspend fun execute(intent: AlarmIntent): DeliveryOutcome {
        keepAwake()
        val owner = intent.incidentId?.let { "incident:${it.value}" } ?: intent.deviceId?.let(::sessionOwner) ?: "session"
        val lane = lanes.getValue(intent.channel)
        // Una chiamata annullata mentre attende non parte: né qui né in `withContext` (ENG-018).
        return lane.lock.withLock {
            withContext(io) {
                val last = lane.sequence[owner]
                if (intent.incidentId != null && last != null && intent.intentSeq < last) {
                    return@withContext DeliveryOutcome(DeliveryStatus.UNKNOWN, "superseded")
                }
                if (intent.incidentId != null) lane.sequence[owner] = intent.intentSeq
                try {
                    deliver(owner, intent)
                } catch (e: RuntimeException) {
                    DeliveryOutcome(DeliveryStatus.FAILED, "exception:${e.javaClass.simpleName}")
                }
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
                intent.continuous -> vibration.start(owner, intent.idempotencyKey)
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
