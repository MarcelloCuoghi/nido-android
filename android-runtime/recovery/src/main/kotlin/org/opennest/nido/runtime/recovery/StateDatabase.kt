package org.opennest.nido.runtime.recovery

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert

/** Riga unica con il blob di `PersistedStateCodec`: la versione del formato sta nel blob, non nello schema. */
@Entity(tableName = "engine_state")
internal class StateRow(
    @PrimaryKey val id: Int,
    val content: ByteArray,
) {
    companion object {
        const val ID = 0
    }
}

/** Una riga di `AuditFormat`. */
@Entity(tableName = "audit")
internal class AuditRow(
    @PrimaryKey(autoGenerate = true) val id: Long,
    val content: String,
)

@Dao
internal abstract class StateDao {
    @Query("SELECT * FROM engine_state WHERE id = ${StateRow.ID}")
    abstract suspend fun state(): StateRow?

    @Query("SELECT content FROM audit ORDER BY id")
    abstract suspend fun audit(): List<String>

    @Upsert
    protected abstract suspend fun putState(row: StateRow)

    @Insert
    protected abstract suspend fun addAudit(rows: List<AuditRow>)

    @Query("DELETE FROM audit WHERE id <= (SELECT MAX(id) FROM audit) - :keep")
    protected abstract suspend fun trimAudit(keep: Int)

    /** Stato e audit nella stessa transazione (ENG-003). */
    @Transaction
    open suspend fun save(content: ByteArray, audit: List<String>, keepAudit: Int) {
        putState(StateRow(StateRow.ID, content))
        addAudit(audit.map { AuditRow(0, it) })
        trimAudit(keepAudit)
    }
}

@Database(entities = [StateRow::class, AuditRow::class], version = 1)
internal abstract class StateDatabase : RoomDatabase() {
    abstract fun dao(): StateDao
}
