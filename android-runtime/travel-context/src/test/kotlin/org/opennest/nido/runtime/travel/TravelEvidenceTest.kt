package org.opennest.nido.runtime.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.opennest.core.api.PhoneMotion
import org.opennest.core.api.PhoneMotion.ON_FOOT
import org.opennest.core.api.PhoneMotion.STATIONARY
import org.opennest.core.api.PhoneMotion.UNKNOWN
import org.opennest.core.api.PhoneMotion.VEHICLE_MOVING
import kotlin.random.Random

/** Valori solo per test. */
internal val testPolicy = TravelPolicy(
    activityMaxAgeMs = 60_000, speedMaxAgeMs = 10_000, vehicleConfirmMs = 20_000,
    vehicleSpeed = 7f, vehicleSpeedSustainMs = 10_000, stoppedSpeed = 0.5f, motionRefreshMs = 10_000,
)

internal fun activity(value: Activity, at: Long) = TravelInput.ActivityRead(value, at)
internal fun speed(value: Float, at: Long, accuracy: Float = 0f) = TravelInput.SpeedRead(value, accuracy, at)

class TravelEvidenceTest {
    private fun after(vararg inputs: TravelInput, now: Long = inputs.maxOf(::time)): PhoneMotion =
        inputs.fold(TravelEvidence(testPolicy)) { evidence, input -> evidence.plus(input, time(input)) }.motionAt(now)

    private fun time(input: TravelInput): Long = when (input) {
        is TravelInput.ActivityRead -> input.atMs
        is TravelInput.SpeedRead -> input.atMs
        is TravelInput.SourceLost -> 0
    }

    private val fast = arrayOf(speed(15f, 0), speed(15f, 5_000), speed(15f, 10_000))

    @Test
    fun `nothing read is unknown`() = assertEquals(UNKNOWN, TravelEvidence(testPolicy).motionAt(0))

    @Test
    fun `speed alone must be sustained`() {
        assertEquals(UNKNOWN, after(speed(15f, 0)))
        assertEquals(UNKNOWN, after(speed(15f, 0), speed(15f, 9_999)))
        assertEquals(VEHICLE_MOVING, after(*fast))
        assertEquals("un buco interrompe la serie", UNKNOWN, after(speed(15f, 0), speed(15f, 10_000)))
        assertEquals("un rallentamento la interrompe", UNKNOWN, after(speed(15f, 0), speed(3f, 5_000), speed(15f, 10_000)))
    }

    @Test
    fun `speed alone never says stationary`() {
        assertEquals(UNKNOWN, after(speed(0f, 0)))
        assertEquals(UNKNOWN, after(*fast, speed(0f, 11_000)))
        assertEquals(UNKNOWN, after(*fast, speed(1.4f, 11_000)))
    }

    @Test
    fun `uncertainty counts against the vehicle`() {
        assertEquals(UNKNOWN, after(speed(8f, 0, 2f), speed(8f, 5_000, 2f), speed(8f, 10_000, 2f)))
        assertEquals(UNKNOWN, after(activity(Activity.STILL, 0), speed(0.2f, 0, 1f)))
        assertEquals(UNKNOWN, after(speed(Float.NaN, 0), speed(-1f, 1), speed(15f, 2, Float.POSITIVE_INFINITY)))
    }

    @Test
    fun `on foot wins at once over any vehicle sign`() {
        assertEquals(ON_FOOT, after(activity(Activity.ON_FOOT, 0)))
        assertEquals(ON_FOOT, after(*fast, activity(Activity.IN_VEHICLE, 10_000), activity(Activity.ON_FOOT, 10_001)))
    }

    @Test
    fun `vehicle activity alone needs repeated readings`() {
        assertEquals(UNKNOWN, after(activity(Activity.IN_VEHICLE, 0)))
        assertEquals("una transizione non si riconferma da sola", UNKNOWN, after(activity(Activity.IN_VEHICLE, 0), now = 30_000))
        assertEquals(VEHICLE_MOVING, after(activity(Activity.IN_VEHICLE, 0), activity(Activity.IN_VEHICLE, 20_000)))
    }

    @Test
    fun `walking away with a late recognition is never moving`() {
        val driving = arrayOf(*fast, activity(Activity.IN_VEHICLE, 0), activity(Activity.IN_VEHICLE, 30_000))
        for (pace in listOf(0f, 1.4f, 3f, 6.9f)) assertEquals("$pace", STATIONARY, after(*driving, speed(pace, 31_000)))
    }

    @Test
    fun `disagreeing sources are unknown`() {
        assertEquals(UNKNOWN, after(activity(Activity.STILL, 0), *fast))
        assertEquals(UNKNOWN, after(activity(Activity.STILL, 0), speed(1.4f, 0)))
        assertEquals(UNKNOWN, after(activity(Activity.OTHER, 0), *fast))
    }

    @Test
    fun `a still vehicle is stationary`() {
        assertEquals(STATIONARY, after(activity(Activity.STILL, 0)))
        assertEquals(STATIONARY, after(activity(Activity.IN_VEHICLE, 0), speed(0f, 0)))
    }

    @Test
    fun `old readings do not count`() {
        assertEquals(VEHICLE_MOVING, after(*fast, now = 19_999))
        assertEquals(UNKNOWN, after(*fast, now = 20_000))
        assertEquals(ON_FOOT, after(activity(Activity.ON_FOOT, 0), now = 59_999))
        assertEquals(UNKNOWN, after(activity(Activity.ON_FOOT, 0), now = 60_000))
    }

    @Test
    fun `future and late readings are ignored`() {
        val walking = TravelEvidence(testPolicy).plus(activity(Activity.ON_FOOT, 100), 100)
        assertEquals(ON_FOOT, walking.plus(activity(Activity.STILL, 200), 150).motionAt(200))
        assertEquals(ON_FOOT, walking.plus(activity(Activity.STILL, 50), 150).motionAt(200))
    }

    @Test
    fun `AND-T44 a lost source is forgotten`() {
        assertEquals(UNKNOWN, after(*fast, TravelInput.SourceLost(TravelSource.SPEED)))
        assertEquals(UNKNOWN, after(activity(Activity.STILL, 0), TravelInput.SourceLost(TravelSource.ACTIVITY)))
        assertEquals(VEHICLE_MOVING, after(*fast, TravelInput.SourceLost(TravelSource.ACTIVITY)))
        assertEquals(
            "la serie riparte da capo", UNKNOWN,
            after(*fast, TravelInput.SourceLost(TravelSource.SPEED), speed(15f, 11_000)),
        )
    }

    /** H-34: con una velocità corrente sotto la soglia il telefono non risulta mai in un veicolo in movimento. */
    @Test
    fun `random sequences never move below the threshold`() {
        val random = Random(1)
        repeat(3_000) {
            var evidence = TravelEvidence(testPolicy)
            var now = 0L
            repeat(30) {
                now += random.nextLong(1, 12_000)
                evidence = when (random.nextInt(5)) {
                    0 -> evidence.plus(activity(Activity.entries.random(random), now), now)
                    1 -> evidence.plus(TravelInput.SourceLost(TravelSource.entries.random(random)), now)
                    else -> evidence.plus(speed(random.nextFloat() * 20, now), now)
                }
                val slow = evidence.plus(speed(random.nextFloat() * 6.9f, now + 1), now + 1)
                assertNotEquals(VEHICLE_MOVING, slow.motionAt(now + 1))
                evidence.nextExpiry(now)?.let { assertEquals(evidence.motionAt(now), evidence.motionAt(it - 1)) }
            }
        }
    }
}
