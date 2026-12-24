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

    /** Un esito che non si riesce a salvare vale solo per questo processo. */
    fun save(passed: Boolean) {
        this.passed = passed
        runCatching { writeDurably(file, if (passed) versions else "") }
    }
}
