package org.opennest.nido.runtime.recovery

import android.content.Context
import androidx.sqlite.SQLiteException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.opennest.core.engine.AuditFormat
import org.opennest.core.engine.LoadResult
import org.opennest.core.engine.PersistedStateCodec
import org.opennest.core.engine.StateCommit
import org.opennest.core.engine.StateStore
import java.io.File

/**
 * `StateStore` su Room (RFC-005 §10, RFC-007 §3), con le regole di [DurableDatabase]. Una sola istanza per processo.
 *
 * - Se lo stato è esistito e il database è vuoto o assente, `load()` restituisce `Unreadable`, mai `Empty` (ENG-016).
 * - Contenuto illeggibile e corruzione: quarantena (ENG-014). Ogni altro errore si propaga: l'engine riprova e non
 *   sovrascrive.
 *
 * I file stanno in `noBackupFilesDir` (AND-T39).
 */
class RoomStateStore internal constructor(
    context: Context,
    directory: File,
    dispatcher: CoroutineDispatcher,
    private val keepAudit: Int,
) : StateStore {
    constructor(context: Context) : this(
        context.applicationContext,
        File(context.noBackupFilesDir, "engine-state"),
        Dispatchers.IO,
        KEEP_AUDIT,
    )

    private val durable = DurableDatabase(context, StateDatabase::class.java, directory, "state.db", dispatcher)
    private val marker get() = durable.marker

    override suspend fun load(): LoadResult = durable.exclusive {
        val content = try {
            open().dao().state()?.content
        } catch (e: SQLiteException) {
            if (!e.isCorruption()) throw e
            return@exclusive LoadResult.Unreadable(null, durable.setAside())
        }
        if (content == null) {
            return@exclusive if (marker.exists()) LoadResult.Unreadable(null, marker.diagnosticRef()) else LoadResult.Empty
        }
        when (val decoded = PersistedStateCodec.decode(content)) {
            is PersistedStateCodec.Decoded.Success -> {
                marker.ensure(REF_MISSING)
                LoadResult.Loaded(decoded.state)
            }
            is PersistedStateCodec.Decoded.Failure -> LoadResult.Unreadable(decoded.schemaVersion, durable.setAside())
        }
    }

    override suspend fun commit(change: StateCommit): Unit = durable.exclusive {
        val content = PersistedStateCodec.encode(change.state)
        val audit = change.audit.map(AuditFormat::encode)
        open().dao().save(content, audit, keepAudit)
        // Dopo il commit: prima, un crash tra i due farebbe passare un primo avvio per una perdita.
        marker.ensure(REF_MISSING)
    }

    internal suspend fun audit(): List<String> = durable.exclusive { open().dao().audit() }

    suspend fun close(): Unit = durable.exclusive { durable.close() }

    internal fun open(): StateDatabase = durable.open()

    private companion object {
        const val REF_MISSING = "state-missing"

        /** Limite di spazio, non una soglia di sicurezza: l'audit serve solo alla diagnostica. */
        const val KEEP_AUDIT = 20_000
    }
}
