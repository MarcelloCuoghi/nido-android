package org.opennest.nido.runtime.recovery

import android.content.Context
import android.os.Build
import java.io.File

/**
 * Test d'avviso superato (RFC-005 §9.5). Vale solo per la versione di Android, dell'app e del target SDK con cui è stato
 * eseguito. Da creare fuori dal main thread.
 */
class AlertTestRecord(context: Context) {
    private val file = File(context.noBackupFilesDir, "alert-test")
    private val versions = listOf(
        Build.FINGERPRINT,
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime,
        context.applicationInfo.targetSdkVersion,
    ).joinToString("\n")

    @Volatile
    var passed: Boolean = runCatching { file.readText() }.getOrNull() == versions
        private set

    private val dueFile = File(context.noBackupFilesDir, "alert-test-due")

    /** Ora prevista dell'allarme della prova in attesa (`elapsedRealtime`). */
    @Volatile
    var dueAt: Long? = runCatching { dueFile.readText().toLong() }.getOrNull()
        private set

    fun saveDueAt(at: Long?) {
        if (at == dueAt) return
        dueAt = at
        val _ = runCatching { if (at == null) dueFile.delete() else writeDurably(dueFile, at.toString()) }
    }

    /** Un esito superato che non si riesce a salvare vale solo per questo processo. Quello vecchio non deve tornare. */
    fun save(passed: Boolean) {
        this.passed = passed
        runCatching { writeDurably(file, if (passed) versions else "") }.onFailure { file.delete() }
    }
}
