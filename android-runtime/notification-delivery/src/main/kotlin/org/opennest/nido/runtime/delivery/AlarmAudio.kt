package org.opennest.nido.runtime.delivery

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.opennest.core.api.AlertIntensity
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

internal val ALARM_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .build()

/** Suono in loop. Un guasto è una `RuntimeException`. */
internal interface AlarmTone {
    fun start(gain: Float)

    fun setGain(gain: Float)

    /** Avanza finché il suono è riprodotto davvero. */
    fun position(): Int

    fun stop()
}

/**
 * Suono generato e tenuto in memoria: nessun file da aprire e nessuna suoneria dell'utente che può mancare. Il loop lo
 * esegue il sistema audio, non un thread dell'app.
 */
internal class LoopingTone : AlarmTone {
    private var track: AudioTrack? = null

    override fun start(gain: Float) {
        stop()
        val samples = alarmSamples()
        val bytes = ByteBuffer.allocate(samples.size * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
        bytes.asShortBuffer().put(samples)
        val created = AudioTrack.Builder()
            .setAudioAttributes(ALARM_ATTRIBUTES)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(bytes.capacity())
            .build()
        track = created
        check(created.write(bytes.array(), 0, bytes.capacity()) == bytes.capacity()) { "write" }
        check(created.setLoopPoints(0, samples.size, -1) == AudioTrack.SUCCESS) { "loop" }
        created.setVolume(gain)
        created.play()
    }

    override fun setGain(gain: Float) {
        track?.setVolume(gain)
    }

    override fun position(): Int = track?.playbackHeadPosition ?: 0

    override fun stop() {
        track?.release()
        track = null
    }
}

internal const val SAMPLE_RATE = 44_100

/** Due note alternate, 300 ms ciascuna con 100 ms di pausa. Le rampe evitano i clic. */
internal fun alarmSamples(): ShortArray {
    val slot = SAMPLE_RATE * 400 / 1000
    val tone = SAMPLE_RATE * 300 / 1000
    val ramp = SAMPLE_RATE * 5 / 1000
    return ShortArray(slot * 4) { i ->
        val at = i % slot
        if (at >= tone) return@ShortArray 0
        val frequency = if (i / slot % 2 == 0) 880.0 else 1_175.0
        val envelope = min(1.0, min(at, tone - at) / ramp.toDouble())
        (sin(2 * PI * frequency * at / SAMPLE_RATE) * envelope * Short.MAX_VALUE).toInt().toShort()
    }
}

/**
 * Suono condiviso tra gli incidenti (ALM-017): ognuno ha un contributo e si suona all'intensità maggiore finché ne resta
 * uno. L'intensità è il guadagno entro il volume dell'utente, mai `setStreamVolume` (AND-012).
 *
 * Senza audio focus si prova a suonare comunque, ma lo si dichiara: su Android il rifiuto può voler dire audio soppresso
 * in silenzio (RFC-005 §9.3). Se un'altra app prende il focus il suono continua, e l'engine lo richiede di nuovo.
 *
 * [start] e [stop] si chiamano con [lock] preso; controlli e callback lo prendono da soli, mai sul thread principale.
 */
internal class AlarmAudio(
    private val audio: AudioManager,
    private val scope: CoroutineScope,
    private val tone: AlarmTone,
    private val lock: Mutex,
    private val checkMs: Long,
    private val report: (idempotencyKey: String, outcome: DeliveryOutcome) -> Unit,
) {
    private class Contribution(val key: String, val gain: Float)

    private val contributions = mutableMapOf<String, Contribution>()
    private var playing = false
    private var focused = false
    private var watch: Job? = null

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(ALARM_ATTRIBUTES)
        .setOnAudioFocusChangeListener(::onFocusChange, Handler(Looper.getMainLooper()))
        .build()

    fun start(owner: String, key: String, intensity: AlertIntensity): DeliveryOutcome {
        contributions[owner] = Contribution(key, gainOf(intensity))
        if (!focused) focused = attempt { audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED } == true
        val gain = contributions.values.maxOf { it.gain }
        try {
            if (playing) tone.setGain(gain) else play(gain)
        } catch (e: RuntimeException) {
            halt()
            // Se suonava già per altri incidenti si è fermato anche per loro.
            val code = "audio:${e.javaClass.simpleName}"
            contributions.filterKeys { it != owner }.values.forEach { report(it.key, DeliveryOutcome(DeliveryStatus.FAILED, code)) }
            return DeliveryOutcome(DeliveryStatus.FAILED, code)
        }
        return if (focused) ACCEPTED else DeliveryOutcome(DeliveryStatus.BLOCKED, "audio-focus")
    }

    fun stop(owner: String) {
        contributions.remove(owner)
        if (contributions.isNotEmpty()) {
            if (playing) attempt { tone.setGain(contributions.values.maxOf { it.gain }) }
            return
        }
        halt()
        attempt { audio.abandonAudioFocusRequest(focus) }
        focused = false
    }

    private fun play(gain: Float) {
        tone.start(gain)
        playing = true
        watch = scope.launch { watchPosition() }
    }

    private fun halt() {
        watch?.cancel()
        watch = null
        playing = false
        attempt { tone.stop() }
    }

    /** Nessun callback segnala un suono interrotto dal sistema: si controlla che la posizione avanzi. */
    private suspend fun watchPosition() {
        var last = -1
        var stalled = 0
        while (true) {
            delay(checkMs)
            lock.withLock {
                if (!playing) return
                val position = attempt { tone.position() } ?: last
                stalled = if (position == last) stalled + 1 else 0
                last = position
                if (stalled < STALLED_CHECKS) return@withLock
                halt()
                reportAll("audio-stopped")
                return
            }
        }
    }

    internal fun onFocusChange(change: Int) {
        if (change != AudioManager.AUDIOFOCUS_LOSS) return
        scope.launch {
            lock.withLock {
                focused = false
                reportAll("audio-focus-lost")
            }
        }
    }

    private fun reportAll(code: String) =
        contributions.values.forEach { report(it.key, DeliveryOutcome(DeliveryStatus.FAILED, code)) }

    private fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (_: RuntimeException) {
        null
    }

    private companion object {
        const val STALLED_CHECKS = 2
    }
}

/** Valori di simulazione, da misurare (AND-T26). */
internal fun gainOf(intensity: AlertIntensity): Float = when (intensity) {
    AlertIntensity.NORMAL -> 0.5f
    AlertIntensity.HIGH -> 0.75f
    AlertIntensity.MAX -> 1f
}

/** Android ha accettato la richiesta. Non prova che qualcuno abbia visto o sentito (RFC-004 §9). */
internal val ACCEPTED = DeliveryOutcome(DeliveryStatus.ACCEPTED_BY_PLATFORM, null)
