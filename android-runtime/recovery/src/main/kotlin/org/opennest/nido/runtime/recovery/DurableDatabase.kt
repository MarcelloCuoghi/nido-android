package org.opennest.nido.runtime.recovery

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Un database Room con le regole di RFC-005 §10, usato da un chiamante alla volta:
 *
 * - **SQLite incluso nell'app** e non quello di Android: il gestore predefinito di Android cancella il file di un
 *   database corrotto, e una riga oltre 2 MB non si rilegge.
 * - **Journal `TRUNCATE` con `synchronous = FULL`** ([DurableDriver]): con la configurazione WAL di Room un riavvio
 *   improvviso può perdere gli ultimi commit già confermati.
 * - **[marker]** registra che i dati sono esistiti: se poi mancano sono persi, non è un primo avvio.
 * - Un database corrotto si sposta in quarantena, non si cancella.
 */
internal class DurableDatabase<T : RoomDatabase>(
    private val context: Context,
    private val type: Class<T>,
    private val directory: File,
    name: String,
    private val dispatcher: CoroutineDispatcher,
) {
    private val file = File(directory, name)
    private val quarantine = Quarantine(File(directory, "quarantine"))
    private val driver = DurableDriver(BundledSQLiteDriver())
    private val mutex = Mutex()
    private var database: T? = null
    val marker = StateMarker(File(directory, "state-existed"))

    suspend fun <R> exclusive(block: suspend () -> R): R = withContext(dispatcher) { mutex.withLock { block() } }

    fun open(): T = database ?: run {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cartella dei dati non disponibile")
        Room.databaseBuilder(context, type, file.path)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .setQueryCoroutineContext(dispatcher)
            .setDriver(driver)
            .build()
            .also { database = it }
    }

    fun close() {
        database?.close()
        database = null
        driver.closeAll()
    }

    /**
     * Sposta il database in quarantena e restituisce il riferimento diagnostico. La perdita si segna prima di spostare
     * i dati: un crash a metà non la trasforma in un primo avvio.
     */
    fun setAside(): String {
        close()
        val ref = quarantine.nextRef()
        marker.write(ref)
        quarantine.move(file, ref)
        return ref
    }
}

private const val SQLITE_CORRUPT = 11
private const val SQLITE_NOTADB = 26
private val ERROR_CODE = Regex("""^Error code: (\d+)""")

/** `androidx.sqlite` riporta il codice solo nel messaggio; il byte basso è il codice primario. */
internal fun SQLiteException.isCorruption(): Boolean {
    val code = message?.let { ERROR_CODE.find(it) }?.groupValues?.get(1)?.toIntOrNull() ?: return false
    return (code and 0xFF) == SQLITE_CORRUPT || (code and 0xFF) == SQLITE_NOTADB
}
