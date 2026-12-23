package org.opennest.nido.runtime.recovery

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.opennest.core.engine.AuditFormat
import org.opennest.core.engine.LoadResult
import org.opennest.core.engine.PersistedStateCodec
import org.opennest.core.engine.StateCommit
import org.opennest.core.engine.StateStore
import java.io.File
import java.io.IOException

/**
 * `StateStore` su Room (RFC-005 §10, RFC-007 §3). Una sola istanza per processo.
 *
 * - **SQLite incluso nell'app** e non quello di Android: il gestore predefinito di Android cancella il file di un
 *   database corrotto, e una riga oltre 2 MB non si rilegge.
 * - **Journal `TRUNCATE` con `synchronous = FULL`** ([DurableDriver]): con la configurazione WAL di Room un riavvio
 *   improvviso può perdere gli ultimi commit già confermati.
 * - **[StateMarker]** registra che uno stato è esistito: se poi il database è vuoto o assente lo stato è perso, e
 *   `load()` restituisce `Unreadable`, mai `Empty` (ENG-016).
 * - Contenuto illeggibile e corruzione: il database si sposta in quarantena, non si cancella (ENG-014). Ogni altro
 *   errore si propaga: l'engine riprova e non sovrascrive.
 *
 * I file stanno in `noBackupFilesDir` (AND-T39).
 */
class RoomStateStore internal constructor(
    private val context: Context,
    private val directory: File,
    private val dispatcher: CoroutineDispatcher,
    private val keepAudit: Int,
) : StateStore {
    constructor(context: Context) : this(
        context.applicationContext,
        File(context.noBackupFilesDir, "engine-state"),
        Dispatchers.IO,
        KEEP_AUDIT,
    )

    private val file = File(directory, DATABASE_NAME)
    private val marker = StateMarker(File(directory, "state-existed"))
    private val quarantine = Quarantine(File(directory, "quarantine"))
    private val mutex = Mutex()
    private var database: StateDatabase? = null
    private val driver = DurableDriver(BundledSQLiteDriver())

    override suspend fun load(): LoadResult = exclusive {
        val content = try {
            open().dao().state()?.content
        } catch (e: SQLiteException) {
            if (!e.isCorruption()) throw e
            return@exclusive setAside(schemaVersion = null)
        }
        if (content == null) {
            return@exclusive if (marker.exists()) LoadResult.Unreadable(null, marker.diagnosticRef()) else LoadResult.Empty
        }
        when (val decoded = PersistedStateCodec.decode(content)) {
            is PersistedStateCodec.Decoded.Success -> {
                marker.ensure(REF_MISSING)
                LoadResult.Loaded(decoded.state)
            }
            is PersistedStateCodec.Decoded.Failure -> setAside(decoded.schemaVersion)
        }
    }

    override suspend fun commit(change: StateCommit): Unit = exclusive {
        val content = PersistedStateCodec.encode(change.state)
        val audit = change.audit.map(AuditFormat::encode)
        open().dao().save(content, audit, keepAudit)
        // Dopo il commit: prima, un crash tra i due farebbe passare un primo avvio per una perdita.
        marker.ensure(REF_MISSING)
    }

    internal suspend fun audit(): List<String> = exclusive { open().dao().audit() }

    suspend fun close(): Unit = exclusive { closeDatabase() }

    private suspend fun <T> exclusive(block: suspend () -> T): T = withContext(dispatcher) { mutex.withLock { block() } }

    internal fun open(): StateDatabase = database ?: run {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cartella dello stato non disponibile")
        Room.databaseBuilder(context, StateDatabase::class.java, file.path)
            .setJournalMode(RoomDatabase.JournalMode.TRUNCATE)
            .setQueryCoroutineContext(dispatcher)
            .setDriver(driver)
            .build()
            .also { database = it }
    }

    private fun closeDatabase() {
        database?.close()
        database = null
        driver.closeAll()
    }

    /** La perdita si segna prima di spostare i dati: un crash a metà non la trasforma in un primo avvio. */
    private fun setAside(schemaVersion: Int?): LoadResult.Unreadable {
        closeDatabase()
        val ref = quarantine.nextRef()
        marker.write(ref)
        quarantine.move(file, ref)
        return LoadResult.Unreadable(schemaVersion, ref)
    }

    private companion object {
        const val DATABASE_NAME = "state.db"
        const val REF_MISSING = "state-missing"

        /** Limite di spazio, non una soglia di sicurezza: l'audit serve solo alla diagnostica. */
        const val KEEP_AUDIT = 20_000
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
