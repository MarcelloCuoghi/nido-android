package org.opennest.nido.tools.travel

import android.app.Application
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.opennest.nido.runtime.travel.TravelInput
import org.opennest.nido.runtime.travel.TravelPolicy
import org.opennest.nido.runtime.travel.TravelSource
import org.opennest.nido.runtime.travel.toPhoneMotion
import java.io.File
import java.io.IOException

/** Valori di partenza **solo per la prova**: servono a scegliere quelli veri, non sono una proposta. */
internal val TEST_POLICY = TravelPolicy(
    activityMaxAgeMs = 60_000,
    speedMaxAgeMs = 15_000,
    vehicleConfirmMs = 20_000,
    vehicleSpeed = 7f,
    vehicleSpeedSustainMs = 10_000,
    stoppedSpeed = 0.5f,
    motionRefreshMs = 10_000,
)
internal const val TEST_MOTION_MAX_AGE_MS = 30_000L

internal fun Candidate.uses(input: TravelInput): Boolean {
    val source = when (input) {
        is TravelInput.ActivityRead -> TravelSource.ACTIVITY
        is TravelInput.SpeedRead -> TravelSource.SPEED
        is TravelInput.SourceLost -> input.source
    }
    return this == Candidate.BOTH || name == source.name
}

class TravelApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val flow = MutableSharedFlow<TravelInput>(extraBufferCapacity = 256)
    private var trial: Job? = null
    private var tally = TravelTally(TEST_MOTION_MAX_AGE_MS)
    private val reportFile by lazy { File(filesDir, "report.txt") }

    private val mutableRunning = MutableStateFlow(false)
    val running: StateFlow<Boolean> = mutableRunning.asStateFlow()

    val inputs: (TravelInput) -> Unit = { flow.tryEmit(it) }

    /** Una prova nuova parte da zero: i totali di prove diverse non si mescolano. */
    fun begin() {
        if (mutableRunning.value) return
        val current = TravelTally(TEST_MOTION_MAX_AGE_MS)
        tally = current
        trial = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            Candidate.entries.forEach { c ->
                launch(start = CoroutineStart.UNDISPATCHED) {
                    flow.filter(c::uses).toPhoneMotion(TEST_POLICY, SystemClock::elapsedRealtime)
                        .collect { current.sent(c, it, SystemClock.elapsedRealtime()) }
                }
            }
        }
        mutableRunning.value = true
    }

    /** Senza una prova in corso non fa nulla. */
    fun mark(truth: Truth) {
        if (!mutableRunning.value) return
        tally.mark(truth, SystemClock.elapsedRealtime())
        save()
    }

    fun end() {
        if (!mutableRunning.value) return
        tally.finish(SystemClock.elapsedRealtime())
        trial?.cancel()
        mutableRunning.value = false
        save()
    }

    fun report(): String = try {
        if (reportFile.exists()) reportFile.readText() else ""
    } catch (_: IOException) {
        ""
    }

    /** Solo i totali, sovrascritti: il file non conserva l'ordine degli spostamenti. */
    private fun save() = try {
        reportFile.writeText(tally.report())
    } catch (_: IOException) {
        // Il resoconto si riscrive al prossimo cambio.
    }
}
