package org.opennest.nido.tools.travel

import org.opennest.core.api.PhoneMotion
import java.util.Locale

/** Che cosa fa davvero la persona, indicato da lei. */
enum class Truth { VEHICLE, FOOT, OTHER, STILL }

enum class Candidate { ACTIVITY, SPEED, BOTH }

/**
 * Confronta ciò che ogni candidato direbbe al Core con ciò che accade davvero. Tiene **solo totali**: la sequenza delle
 * categorie e i loro istanti descriverebbero gli spostamenti di una persona (AND-023).
 */
class TravelTally(private val motionMaxAgeMs: Long) {
    private class Cell {
        val timeMs = LongArray(PhoneMotion.entries.size)
        var falseMoving = 0
        var longestConfirmGapMs = 0L
        val delaysMs = mutableListOf<Long>()
        var undetected = 0
    }

    private class Track(var motion: PhoneMotion, var sentAt: Long, var countedTo: Long)

    private val cells = mutableMapOf<Pair<Truth, Candidate>, Cell>()
    private val tracks = mutableMapOf<Candidate, Track>()
    private val pending = mutableSetOf<Candidate>()
    private var truth: Truth? = null
    private var truthSince = 0L

    @Synchronized
    fun mark(now: Truth, atMs: Long) {
        if (now == truth) return
        close(atMs)
        truth = now
        truthSince = atMs
        Candidate.entries.forEach { c ->
            tracks.getOrPut(c) { Track(PhoneMotion.UNKNOWN, atMs, atMs) }.countedTo = atMs
            if (expected(now) != null) pending += c
            settle(c, atMs)
        }
    }

    /** Un valore inviato al Core, anche solo per riconferma. */
    @Synchronized
    fun sent(candidate: Candidate, motion: PhoneMotion, atMs: Long) {
        val track = tracks.getOrPut(candidate) { Track(PhoneMotion.UNKNOWN, atMs, atMs) }
        count(candidate, track, atMs)
        val cell = truth?.let { cell(it, candidate) }
        val before = track.effectiveAt(atMs)
        if (cell != null && motion == PhoneMotion.VEHICLE_MOVING) {
            if (before == PhoneMotion.VEHICLE_MOVING) cell.longestConfirmGapMs = maxOf(cell.longestConfirmGapMs, atMs - track.sentAt)
            else if (truth == Truth.FOOT || truth == Truth.STILL) cell.falseMoving++
        }
        track.motion = motion
        track.sentAt = atMs
        settle(candidate, atMs)
    }

    @Synchronized
    fun finish(atMs: Long) {
        close(atMs)
        truth = null
    }

    private fun close(atMs: Long) {
        val current = truth ?: return
        tracks.forEach { (c, t) -> count(c, t, atMs) }
        pending.forEach { cell(current, it).undetected++ }
        pending.clear()
    }

    private fun expected(truth: Truth): PhoneMotion? = when (truth) {
        Truth.VEHICLE -> PhoneMotion.VEHICLE_MOVING
        Truth.FOOT -> PhoneMotion.ON_FOOT
        Truth.OTHER, Truth.STILL -> null
    }

    private fun settle(candidate: Candidate, atMs: Long) {
        val current = truth ?: return
        if (candidate in pending && tracks.getValue(candidate).effectiveAt(atMs) == expected(current)) {
            pending -= candidate
            cell(current, candidate).delaysMs += atMs - truthSince
        }
    }

    /** Come il Core: senza conferme, dopo l'età massima il valore non vale più (RFC-003 §5.5). */
    private fun Track.effectiveAt(atMs: Long) = if (atMs < sentAt + motionMaxAgeMs) motion else PhoneMotion.UNKNOWN

    private fun count(candidate: Candidate, track: Track, atMs: Long) {
        val current = truth
        if (current != null) {
            val times = cell(current, candidate).timeMs
            val validTo = (track.sentAt + motionMaxAgeMs).coerceIn(track.countedTo, maxOf(atMs, track.countedTo))
            times[track.motion.ordinal] += validTo - track.countedTo
            times[PhoneMotion.UNKNOWN.ordinal] += maxOf(atMs, track.countedTo) - validTo
        }
        track.countedTo = maxOf(atMs, track.countedTo)
    }

    private fun cell(truth: Truth, candidate: Candidate) = cells.getOrPut(truth to candidate, ::Cell)

    /** Righe ordinate per categoria, non nell'ordine in cui sono avvenute. */
    @Synchronized
    fun report(): String = Truth.entries.flatMap { t ->
        Candidate.entries.mapNotNull { c -> cells[t to c]?.let { line(t, c, it) } }
    }.joinToString("\n")

    private fun line(truth: Truth, candidate: Candidate, cell: Cell): String {
        val total = cell.timeMs.sum()
        val shares = PhoneMotion.entries.filter { cell.timeMs[it.ordinal] > 0 }
            .joinToString(" ") { "$it=${percent(cell.timeMs[it.ordinal], total)}%" }
        val delays = cell.delaysMs.sorted()
        return buildString {
            append("$truth/$candidate minuti=${total / 60_000} $shares")
            if (expected(truth) != null) {
                append(" riconosciuto=${delays.size}/${delays.size + cell.undetected}")
                if (delays.isNotEmpty()) append(" ritardo_s=${delays.first() / 1000}..${delays.last() / 1000}")
            }
            if (truth == Truth.FOOT || truth == Truth.STILL) append(" falsi_in_auto=${cell.falseMoving}")
            if (cell.longestConfirmGapMs > 0) append(" riconferma_max_s=${cell.longestConfirmGapMs / 1000}")
        }
    }

    private fun percent(part: Long, total: Long) = String.format(Locale.ROOT, "%.0f", 100.0 * part / total)
}
