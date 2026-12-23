package org.opennest.nido.runtime.recovery

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.SQLiteException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import org.opennest.core.api.DeviceId
import org.opennest.core.api.ProfileId
import java.io.File

/** Dispositivo associato (RFC-005 §10). Nessun MAC, nome Bluetooth o numero di serie. */
data class DeviceRecord(
    val deviceId: DeviceId,
    val profileId: ProfileId,
    /** Stato desiderato: cambia solo con `enableMonitoring` e `disableMonitoring` (AND-016). */
    val monitoringEnabled: Boolean,
    /** Cambio di stato di prova osservato da questo dispositivo (AND-024). */
    val associationConfirmed: Boolean,
    /** Esito dell'ultima identificazione; falso finché il firmware non è mai stato letto. */
    val firmwareSupported: Boolean,
)

sealed interface ConfigResult {
    /** Vuoto solo se nessun dispositivo è mai stato associato. */
    data class Loaded(val devices: List<DeviceRecord>) : ConfigResult

    /** La configurazione è esistita ed è andata persa: un elenco illeggibile non è un elenco vuoto (RFC-007 §3). */
    data class Lost(val diagnosticRef: String) : ConfigResult
}

/** Configurazione del runtime, separata dallo stato di sicurezza. Ogni funzione può lanciare per un errore di I/O. */
interface RuntimeConfigStore {
    suspend fun load(): ConfigResult

    suspend fun save(device: DeviceRecord)

    /** Crescente per dispositivo e salvato prima di essere restituito: non si riusa nemmeno dopo un riavvio (RFC-005 §7.1). */
    suspend fun nextConnectionId(deviceId: DeviceId): Long
}

/** [RuntimeConfigStore] su Room, in un database distinto: una corruzione non coinvolge lo stato di sicurezza. */
class RoomConfigStore internal constructor(
    context: Context,
    directory: File,
    dispatcher: CoroutineDispatcher,
) : RuntimeConfigStore {
    constructor(context: Context) : this(
        context.applicationContext,
        File(context.noBackupFilesDir, "runtime-config"),
        Dispatchers.IO,
    )

    private val durable = DurableDatabase(context, ConfigDatabase::class.java, directory, "config.db", dispatcher)

    override suspend fun load(): ConfigResult = durable.exclusive {
        val rows = try {
            durable.open().dao().devices()
        } catch (e: SQLiteException) {
            if (!e.isCorruption()) throw e
            return@exclusive ConfigResult.Lost(durable.setAside())
        }
        if (rows.isEmpty() && durable.marker.exists()) {
            ConfigResult.Lost(durable.marker.diagnosticRef())
        } else {
            if (rows.isNotEmpty()) durable.marker.ensure(REF_MISSING)
            ConfigResult.Loaded(rows.map { it.toRecord() })
        }
    }

    override suspend fun save(device: DeviceRecord): Unit = durable.exclusive {
        durable.open().dao().putDevice(DeviceRow.of(device))
        durable.marker.ensure(REF_MISSING)
    }

    override suspend fun nextConnectionId(deviceId: DeviceId): Long =
        durable.exclusive { durable.open().dao().nextConnectionId(deviceId.value) }

    suspend fun close(): Unit = durable.exclusive { durable.close() }

    private companion object {
        const val REF_MISSING = "config-missing"
    }
}

@Entity(tableName = "device")
internal data class DeviceRow(
    @PrimaryKey val deviceId: String,
    val profileId: String,
    val monitoringEnabled: Boolean,
    val associationConfirmed: Boolean,
    val firmwareSupported: Boolean,
) {
    fun toRecord() =
        DeviceRecord(DeviceId(deviceId), ProfileId(profileId), monitoringEnabled, associationConfirmed, firmwareSupported)

    companion object {
        fun of(d: DeviceRecord) =
            DeviceRow(d.deviceId.value, d.profileId.value, d.monitoringEnabled, d.associationConfirmed, d.firmwareSupported)
    }
}

/** Tabella a parte: salvare un dispositivo non deve mai riportare indietro il contatore. */
@Entity(tableName = "connection_counter")
internal data class CounterRow(@PrimaryKey val deviceId: String, val last: Long)

@Dao
internal abstract class ConfigDao {
    @Query("SELECT * FROM device ORDER BY deviceId")
    abstract suspend fun devices(): List<DeviceRow>

    @Upsert
    abstract suspend fun putDevice(row: DeviceRow)

    @Query("SELECT last FROM connection_counter WHERE deviceId = :deviceId")
    protected abstract suspend fun lastConnectionId(deviceId: String): Long?

    @Upsert
    protected abstract suspend fun putCounter(row: CounterRow)

    @Transaction
    open suspend fun nextConnectionId(deviceId: String): Long {
        val next = (lastConnectionId(deviceId) ?: 0L) + 1
        putCounter(CounterRow(deviceId, next))
        return next
    }
}

@Database(entities = [DeviceRow::class, CounterRow::class], version = 1)
internal abstract class ConfigDatabase : RoomDatabase() {
    abstract fun dao(): ConfigDao
}
