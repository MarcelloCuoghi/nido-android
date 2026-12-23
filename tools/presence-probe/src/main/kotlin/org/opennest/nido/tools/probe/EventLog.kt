package org.opennest.nido.tools.probe

import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException

/**
 * Una riga per evento: `tempo dal boot;ora;evento`. Su file, perché le prove lunghe superano la memoria di logcat. Mai
 * indirizzi, nomi o identificativi di associazione (AND-T40).
 */
class EventLog(
    private val file: File,
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
    private val wallMs: () -> Long = System::currentTimeMillis,
) {
    var onChange: () -> Unit = {}

    @Synchronized
    fun add(event: String) {
        Log.i(TAG, event)
        try {
            file.appendText("${elapsedMs()};${wallMs()};$event\n")
        } catch (e: IOException) {
            Log.e(TAG, "LOG_FAILED ${e.javaClass.simpleName}") // la misura resta in logcat
        }
        onChange()
    }

    @Synchronized
    fun last(count: Int): List<String> =
        if (file.exists()) file.readLines().takeLast(count).map { it.substringAfterLast(';') } else emptyList()

    companion object {
        const val TAG = "PresenceProbe"
    }
}
