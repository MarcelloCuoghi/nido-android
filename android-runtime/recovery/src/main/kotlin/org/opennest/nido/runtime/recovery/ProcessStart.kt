package org.opennest.nido.runtime.recovery

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.provider.Settings
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.RecoveryGap
import org.opennest.core.api.TerminationCause
import java.io.File
import java.util.UUID

/** [previous] va passato a `engine.start`: nullo solo al primo avvio assoluto (RFC-005 §10). */
data class ProcessStart(val boot: BootSessionId, val previous: RecoveryGap?)

/** Ciò che serve a riconoscere il processo e il boot precedenti. Nessun dato personale. */
internal data class RunRecord(val bootCount: Int?, val bootId: String, val pid: Int, val appUpdatedAt: Long) {
    fun encode(): String = listOf(bootCount ?: "-", bootId, pid, appUpdatedAt).joinToString("\n")

    companion object {
        fun decode(text: String): RunRecord? {
            val lines = text.split("\n")
            if (lines.size != 4 || lines[1].isBlank()) return null
            val bootCount = if (lines[0] == "-") null else lines[0].toIntOrNull() ?: return null
            return RunRecord(bootCount, lines[1], lines[2].toIntOrNull() ?: return null, lines[3].toLongOrNull() ?: return null)
        }
    }
}

/** Voce della cronologia di uscita. */
internal data class ExitRecord(val pid: Int, val reason: Int)

internal sealed interface LastRun {
    data object None : LastRun

    /** Il file c'è ma non si legge: non è un primo avvio. */
    data object Unreadable : LastRun

    data class Known(val record: RunRecord) : LastRun
}

/** Identità del boot e causa della terminazione precedente (RFC-005 §10). Da chiamare una volta per processo, fuori dal main thread. */
class ProcessHistory(private val context: Context) {
    private val file = File(context.noBackupFilesDir, "last-run")

    fun begin(): ProcessStart {
        val last = when {
            !file.exists() -> LastRun.None
            else -> runCatching { RunRecord.decode(file.readText()) }.getOrNull()?.let(LastRun::Known) ?: LastRun.Unreadable
        }
        val bootCount = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }
        val updatedAt = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        val current = RunRecord(bootCount, bootId(last, bootCount), Process.myPid(), updatedAt)
        val previous = previousTermination(last, current, exits(), wasForceStopped())
        // Se la scrittura fallisce, al prossimo avvio si ha al più un'identità nuova: la via conservativa.
        val _ = runCatching { writeDurably(file, current.encode()) }
        return ProcessStart(BootSessionId(current.bootId), previous)
    }

    private fun exits(): List<ExitRecord> = runCatching {
        activityManager().getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXITS).map { ExitRecord(it.pid, it.reason) }
    }.getOrDefault(emptyList())

    private fun wasForceStopped(): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        return runCatching { activityManager().getHistoricalProcessStartReasons(1).firstOrNull()?.wasForceStopped() }.getOrNull()
    }

    private fun activityManager() = context.getSystemService(ActivityManager::class.java)

    private companion object {
        const val MAX_EXITS = 16
    }
}

/** Senza la prova che il boot è lo stesso l'identità è nuova: istanti di boot diversi non si confrontano (RFC-003 §2). */
internal fun bootId(last: LastRun, bootCount: Int?, newId: () -> String = { UUID.randomUUID().toString() }): String {
    val record = (last as? LastRun.Known)?.record
    return if (bootCount != null && record?.bootCount == bootCount) record.bootId else newId()
}

internal fun previousTermination(
    last: LastRun,
    current: RunRecord,
    exits: List<ExitRecord>,
    wasForceStopped: Boolean?,
): RecoveryGap? {
    val record = when (last) {
        LastRun.None -> return null
        LastRun.Unreadable -> return RecoveryGap(TerminationCause.UNKNOWN, "last-run-unreadable")
        is LastRun.Known -> last.record
    }
    if (record.bootCount != null && current.bootCount != null && record.bootCount != current.bootCount) {
        return RecoveryGap(TerminationCause.DEVICE_REBOOT, null)
    }
    if (record.appUpdatedAt != current.appUpdatedAt) return RecoveryGap(TerminationCause.APP_UPDATED, null)
    // Solo l'uscita del processo precedente: la cronologia ne conserva anche di più vecchie.
    val exit = exits.firstOrNull { it.pid == record.pid } ?: return RecoveryGap(TerminationCause.UNKNOWN, null)
    val (cause, name) = causeOf(exit.reason)
    val detail = if (cause == TerminationCause.USER_REQUESTED && wasForceStopped != null) "$name;forceStopped=$wasForceStopped" else name
    return RecoveryGap(cause, detail)
}

private fun causeOf(reason: Int): Pair<TerminationCause, String> = when (reason) {
    ApplicationExitInfo.REASON_USER_REQUESTED -> TerminationCause.USER_REQUESTED to "USER_REQUESTED"
    ApplicationExitInfo.REASON_PERMISSION_CHANGE -> TerminationCause.PERMISSION_CHANGE to "PERMISSION_CHANGE"
    ApplicationExitInfo.REASON_CRASH -> TerminationCause.CRASH to "CRASH"
    ApplicationExitInfo.REASON_CRASH_NATIVE -> TerminationCause.CRASH to "CRASH_NATIVE"
    ApplicationExitInfo.REASON_ANR -> TerminationCause.ANR to "ANR"
    ApplicationExitInfo.REASON_LOW_MEMORY -> TerminationCause.LOW_MEMORY to "LOW_MEMORY"
    // Il processo è uscito da solo, o il sistema non sa perché: non è una terminazione del sistema.
    ApplicationExitInfo.REASON_UNKNOWN -> TerminationCause.UNKNOWN to "UNKNOWN"
    ApplicationExitInfo.REASON_EXIT_SELF -> TerminationCause.UNKNOWN to "EXIT_SELF"
    else -> TerminationCause.SYSTEM_KILLED to "REASON_$reason"
}
