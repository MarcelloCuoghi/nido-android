package org.opennest.nido.runtime.recovery

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.execSQL

/**
 * - Journal `TRUNCATE` e `synchronous = FULL` su **ogni** connessione: Room imposta il journal solo sulla prima, e
 *   fuori da WAL la modalità non resta nel file.
 * - Ricorda le connessioni aperte: Room non chiude quella su cui fallisce la configurazione iniziale, il caso
 *   tipico di un file corrotto, e il file va spostato in quarantena senza nessuno che lo usi.
 */
internal class DurableDriver(private val delegate: SQLiteDriver) : SQLiteDriver {
    private val opened = mutableListOf<SQLiteConnection>()

    override fun open(fileName: String): SQLiteConnection {
        val connection = delegate.open(fileName)
        synchronized(opened) { opened += connection }
        connection.execSQL("PRAGMA journal_mode = TRUNCATE")
        connection.execSQL("PRAGMA synchronous = FULL")
        return connection
    }

    /** Chiudere due volte la stessa connessione non ha effetto. */
    fun closeAll() = synchronized(opened) {
        opened.forEach { val _ = runCatching { it.close() } }
        opened.clear()
    }
}
