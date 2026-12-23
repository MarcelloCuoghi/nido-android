package org.opennest.nido.tools.travel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opennest.core.api.PhoneMotion.ON_FOOT
import org.opennest.core.api.PhoneMotion.UNKNOWN
import org.opennest.core.api.PhoneMotion.VEHICLE_MOVING

class TravelTallyTest {
    private val tally = TravelTally(motionMaxAgeMs = 30_000)

    private fun line(truth: Truth, candidate: Candidate = Candidate.BOTH) =
        tally.report().lines().single { it.startsWith("$truth/$candidate ") }

    @Test
    fun `a trip and a walk give shares and delays`() {
        tally.mark(Truth.VEHICLE, 0)
        for (t in 60_000L until 180_000L step 20_000) tally.sent(Candidate.BOTH, VEHICLE_MOVING, t)
        tally.mark(Truth.FOOT, 180_000)
        tally.sent(Candidate.BOTH, ON_FOOT, 195_000)
        tally.finish(205_000)
        assertEquals("VEHICLE/BOTH minuti=3 VEHICLE_MOVING=67% UNKNOWN=33% riconosciuto=1/1 ritardo_s=60..60 riconferma_max_s=20", line(Truth.VEHICLE))
        // I primi 10 s a piedi valgono ancora «in auto», poi l'ultimo invio scade: non è un falso nuovo, ma il tempo si conta.
        assertEquals("FOOT/BOTH minuti=0 VEHICLE_MOVING=40% ON_FOOT=40% UNKNOWN=20% riconosciuto=1/1 ritardo_s=15..15 falsi_in_auto=0", line(Truth.FOOT))
        assertEquals("FOOT/SPEED minuti=0 UNKNOWN=100% riconosciuto=0/1 falsi_in_auto=0", line(Truth.FOOT, Candidate.SPEED))
    }

    @Test
    fun `a false vehicle on foot is counted once per episode`() {
        tally.mark(Truth.FOOT, 0)
        tally.sent(Candidate.BOTH, VEHICLE_MOVING, 1_000)
        tally.sent(Candidate.BOTH, VEHICLE_MOVING, 11_000) // riconferma
        tally.sent(Candidate.BOTH, UNKNOWN, 12_000)
        tally.sent(Candidate.BOTH, VEHICLE_MOVING, 13_000)
        tally.sent(Candidate.BOTH, VEHICLE_MOVING, 60_000) // il precedente era scaduto
        tally.finish(61_000)
        assertTrue(line(Truth.FOOT).endsWith("falsi_in_auto=3 riconferma_max_s=10"))
    }

    @Test
    fun `nothing is counted outside a declared activity`() {
        tally.sent(Candidate.BOTH, VEHICLE_MOVING, 0)
        tally.mark(Truth.STILL, 5_000)
        tally.finish(10_000)
        tally.sent(Candidate.BOTH, VEHICLE_MOVING, 20_000)
        assertEquals("STILL/BOTH minuti=0 VEHICLE_MOVING=100% falsi_in_auto=0", line(Truth.STILL))
    }

    @Test
    fun `the report does not reveal the order`() {
        fun run(vararg order: Truth) = TravelTally(30_000).apply {
            order.forEachIndexed { i, t -> mark(t, i * 10_000L) }
            finish(order.size * 10_000L)
        }.report()
        assertEquals(run(Truth.FOOT, Truth.VEHICLE, Truth.STILL), run(Truth.STILL, Truth.VEHICLE, Truth.FOOT))
        assertFalse(run(Truth.FOOT).isEmpty())
    }
}
