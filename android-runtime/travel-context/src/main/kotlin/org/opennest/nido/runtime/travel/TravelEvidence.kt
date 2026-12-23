package org.opennest.nido.runtime.travel

import org.opennest.core.api.PhoneMotion

enum class Activity { IN_VEHICLE, ON_FOOT, STILL, OTHER }

enum class TravelSource { ACTIVITY, SPEED }

/** Ciò che arriva dalle sorgenti. I tempi sono `elapsedRealtime` della rilevazione, non della consegna. Mai coordinate (AND-023). */
sealed interface TravelInput {
    data class ActivityRead(val activity: Activity, val atMs: Long) : TravelInput

    /** Non si registra e non si persiste (AND-023). */
    class SpeedRead(val metersPerSecond: Float, val accuracy: Float, val atMs: Long) : TravelInput

    /** Permesso negato o revocato, localizzazione spenta, Google Play services assente. */
    data class SourceLost(val source: TravelSource) : TravelInput
}

/** Nessun valore predefinito: si decidono con le misure di M2. */
data class TravelPolicy(
    val activityMaxAgeMs: Long,
    val speedMaxAgeMs: Long,
    /** Il solo `IN_VEHICLE`, senza velocità, vale come movimento dopo letture ripetute per questo tempo. */
    val vehicleConfirmMs: Long,
    /** Sopra la corsa a piedi. */
    val vehicleSpeed: Float,
    val vehicleSpeedSustainMs: Long,
    val stoppedSpeed: Float,
    /** Minore di `motionMaxAgeMs` del Core (RFC-003 §5.5). */
    val motionRefreshMs: Long,
) {
    init {
        require(listOf(activityMaxAgeMs, speedMaxAgeMs, vehicleConfirmMs, vehicleSpeedSustainMs, motionRefreshMs).all { it > 0 })
        require(stoppedSpeed >= 0 && vehicleSpeed > stoppedSpeed)
    }
}

/**
 * Traduzione prudente delle sorgenti in [PhoneMotion] (RFC-005 §6.3, H-34). Un falso `VEHICLE_MOVING` ritarda un allarme
 * critico, un falso `UNKNOWN` lo anticipa: nel dubbio vale `UNKNOWN`.
 */
class TravelEvidence private constructor(
    private val policy: TravelPolicy,
    private val activity: Reading<Activity>?,
    private val speed: Reading<Pace>?,
) {
    constructor(policy: TravelPolicy) : this(policy, null, null)

    /** [since] = prima lettura uguale di una serie senza interruzioni più lunghe dell'età massima. */
    private data class Reading<T>(val value: T, val atMs: Long, val since: Long)

    private enum class Pace { STOPPED, SLOW, FAST }

    /** Scarta le letture datate nel futuro o non più recenti dell'ultima. */
    fun plus(input: TravelInput, nowMs: Long): TravelEvidence = when (input) {
        is TravelInput.ActivityRead ->
            TravelEvidence(policy, next(activity, input.activity, input.atMs, nowMs, policy.activityMaxAgeMs), speed)
        is TravelInput.SpeedRead ->
            paceOf(input)?.let { TravelEvidence(policy, activity, next(speed, it, input.atMs, nowMs, policy.speedMaxAgeMs)) } ?: this
        is TravelInput.SourceLost -> when (input.source) {
            TravelSource.ACTIVITY -> TravelEvidence(policy, null, speed)
            TravelSource.SPEED -> TravelEvidence(policy, activity, null)
        }
    }

    private fun <T> next(last: Reading<T>?, value: T, atMs: Long, nowMs: Long, maxAgeMs: Long): Reading<T>? {
        if (atMs > nowMs || (last != null && atMs <= last.atMs)) return last
        val continues = last != null && last.value == value && atMs - last.atMs < maxAgeMs
        return Reading(value, atMs, if (continues) last!!.since else atMs)
    }

    /** L'incertezza conta sempre contro: per il veicolo si toglie, per il veicolo fermo si aggiunge. */
    private fun paceOf(read: TravelInput.SpeedRead): Pace? {
        val (value, accuracy) = read.metersPerSecond to read.accuracy
        if (!value.isFinite() || !accuracy.isFinite() || value < 0 || accuracy < 0) return null
        return when {
            value - accuracy >= policy.vehicleSpeed -> Pace.FAST
            value + accuracy <= policy.stoppedSpeed -> Pace.STOPPED
            else -> Pace.SLOW
        }
    }

    fun motionAt(nowMs: Long): PhoneMotion {
        val activity = activity?.takeIf { nowMs < it.atMs + policy.activityMaxAgeMs }
        val speed = speed?.takeIf { nowMs < it.atMs + policy.speedMaxAgeMs }
        val sustained = speed != null && speed.value == Pace.FAST && speed.atMs - speed.since >= policy.vehicleSpeedSustainMs
        return when (activity?.value) {
            Activity.ON_FOOT -> PhoneMotion.ON_FOOT
            Activity.IN_VEHICLE -> when {
                sustained -> PhoneMotion.VEHICLE_MOVING
                // Anche a passo d'uomo: può essere una coda, o l'adulto che cammina con il riconoscimento in ritardo. Come
                // sosta il viaggio non si interrompe, ma il Core lo limita con `vehicleStopToleranceMs`.
                speed != null -> PhoneMotion.STATIONARY
                activity.atMs - activity.since >= policy.vehicleConfirmMs -> PhoneMotion.VEHICLE_MOVING
                else -> PhoneMotion.UNKNOWN
            }
            Activity.STILL -> if (speed == null || speed.value == Pace.STOPPED) PhoneMotion.STATIONARY else PhoneMotion.UNKNOWN
            Activity.OTHER -> PhoneMotion.UNKNOWN
            // Con la sola velocità, sotto la soglia non si distingue una coda da chi cammina.
            null -> if (sustained) PhoneMotion.VEHICLE_MOVING else PhoneMotion.UNKNOWN
        }
    }

    /** Prossima scadenza di una lettura dopo [nowMs]: solo lì [motionAt] può cambiare senza nuovi dati. */
    fun nextExpiry(nowMs: Long): Long? =
        listOfNotNull(activity?.let { it.atMs + policy.activityMaxAgeMs }, speed?.let { it.atMs + policy.speedMaxAgeMs })
            .filter { it > nowMs }.minOrNull()

    /** Istante dell'ultima lettura accettata. */
    val latestAtMs: Long? get() = listOfNotNull(activity?.atMs, speed?.atMs).maxOrNull()
}
