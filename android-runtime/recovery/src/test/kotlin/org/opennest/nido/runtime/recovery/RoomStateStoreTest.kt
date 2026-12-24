package org.opennest.nido.runtime.recovery

import android.content.Context
import androidx.room.Transactor
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteException
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.alarm.AlarmState
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeviceId
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.engine.AuditEnvelope
import org.opennest.core.engine.LoadResult
import org.opennest.core.engine.PersistedState
import org.opennest.core.engine.PersistedStateCodec
import org.opennest.core.engine.StateCommit
import org.opennest.core.safety.SafetyState
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** I nomi restano brevi: finiscono nel percorso dei file, che SQLite su Windows limita a 260 caratteri. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36])
class RoomStateStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val directory = File(context.noBackupFilesDir, "engine-state")
    private val file = File(directory, "state.db")

    private fun state(ms: Long, devices: Int = 1) = PersistedState(
        PersistedState.CURRENT_SCHEMA_VERSION,
        SafetyState.EMPTY.copy(retiredDevices = (1..devices).map { DeviceId("dev-$it") }.toSet()),
        AlarmState.EMPTY,
        at(ms),
        stateLost = false,
    )

    private fun at(ms: Long) = MonotonicInstant(BootSessionId("boot-1"), ms)

    private fun commit(ms: Long, audit: Int = 1) = StateCommit(
        state(ms),
        List(audit) { AuditEnvelope("p1", BootSessionId("boot-1"), at(ms), 1_000, "test", "Tick-$ms-$it", emptyList(), emptyList()) },
    )

    /** Un processo: nuova istanza, chiusa alla fine. */
    private fun <T> process(keepAudit: Int = 100, block: suspend (RoomStateStore) -> T): T = runBlocking {
        val store = RoomStateStore(context, directory, Dispatchers.IO, keepAudit)
        try {
            block(store)
        } finally {
            store.close()
        }
    }

    private suspend fun RoomStateStore.sql(statement: String): Unit =
        open().useWriterConnection { c -> c.usePrepared(statement) { it.step() } }

    private suspend fun RoomStateStore.pragma(name: String): List<String> {
        val read: suspend (Transactor) -> String = { c -> c.usePrepared("PRAGMA $name") { it.step(); it.getText(0) } }
        return listOf(open().useReaderConnection(read), open().useWriterConnection(read))
    }

    @Test
    fun `ENG-016 Empty only before the first commit`() {
        repeat(2) { assertEquals(LoadResult.Empty, process { it.load() }) }
        process { it.commit(commit(1)) }
        assertEquals(LoadResult.Loaded(state(1)), process { it.load() })
    }

    @Test
    fun `ENG-003 state and audit are saved together`() {
        process { store ->
            store.commit(commit(1))
            store.commit(commit(2, audit = 2))
        }
        val (loaded, audit) = process { it.load() to it.audit() }
        assertEquals(LoadResult.Loaded(state(2)), loaded)
        assertEquals(listOf("Tick-1-0", "Tick-2-0", "Tick-2-1"), audit.map { it.substringAfter("inputKind\":\"").substringBefore('"') })
    }

    @Test
    fun `ENG-003 a failed audit keeps the previous state`() {
        process { store ->
            store.commit(commit(1))
            store.sql("CREATE TRIGGER broken BEFORE INSERT ON audit BEGIN SELECT RAISE(ABORT, 'x'); END")
            assertThrows(SQLiteException::class.java) { runBlocking { store.commit(commit(2)) } }
            assertEquals(LoadResult.Loaded(state(1)), store.load())
        }
        assertEquals(LoadResult.Loaded(state(1)), process { it.load() })
    }

    @Test
    fun `ENG-016 a corrupted database stays Unreadable`() {
        process { it.commit(commit(1)) }
        val garbage = ByteArray(8_192) { 0x5A }
        file.writeBytes(garbage)

        val first = process { it.load() } as LoadResult.Unreadable
        assertArrayEquals(garbage, File(directory, "quarantine/${first.diagnosticRef}/state.db").readBytes())
        repeat(2) { assertEquals(first, process { it.load() }) }

        process { it.commit(commit(2)) }
        assertEquals(LoadResult.Loaded(state(2)), process { it.load() })
    }

    @Test
    fun `ENG-014 damaged pages are never Empty`() {
        process { store -> store.commit(StateCommit(state(1, devices = 5_000), emptyList())) }
        val bytes = file.readBytes()
        for (i in 4_096 until bytes.size) bytes[i] = 0x5A
        file.writeBytes(bytes)
        repeat(2) { assertTrue(process { it.load() } is LoadResult.Unreadable) }
    }

    @Test
    fun `ENG-014 a newer format is kept`() {
        val newer = String(PersistedStateCodec.encode(state(1)))
            .replaceFirst("opennest-state ${PersistedState.CURRENT_SCHEMA_VERSION} ", "opennest-state 99 ").toByteArray()
        process { it.open().dao().save(newer, emptyList(), 100) }
        val result = process { it.load() } as LoadResult.Unreadable
        assertEquals(99, result.schemaVersion)
        assertTrue(File(directory, "quarantine/${result.diagnosticRef}/state.db").exists())
        assertTrue(process { it.load() } is LoadResult.Unreadable)
    }

    @Test
    fun `ENG-016 a deleted database is a loss`() {
        process { it.commit(commit(1)) }
        assertTrue(file.delete())
        repeat(2) { assertTrue(process { it.load() } is LoadResult.Unreadable) }
    }

    @Test
    fun `ENG-016 a crash before the quarantine is a loss`() {
        process { it.commit(commit(1)) }
        file.writeBytes(ByteArray(8_192) { 0x5A })
        StateMarker(File(directory, "state-existed")).write("unreadable-1") // segnata, ma non ancora spostata
        repeat(2) { assertTrue(process { it.load() } is LoadResult.Unreadable) }
    }

    @Test
    fun `ENG-014 other errors move nothing`() {
        process { it.commit(commit(1)) }
        val saved = file.readBytes()
        assertTrue(file.delete() && file.mkdir()) // il file non si apre
        process { store -> assertThrows(Exception::class.java) { runBlocking { store.load() } } }
        assertFalse(File(directory, "quarantine").exists())
        assertTrue(file.delete())
        file.writeBytes(saved)
        assertEquals(LoadResult.Loaded(state(1)), process { it.load() })
    }

    @Test
    fun `a state over 2 MB is read back`() {
        val large = state(1, devices = 300_000)
        assertTrue(PersistedStateCodec.encode(large).size > 3_000_000)
        process { it.commit(StateCommit(large, emptyList())) }
        assertEquals(LoadResult.Loaded(large), process { it.load() })
    }

    @Test
    fun `every connection flushes to disk`() = process { store ->
        store.load()
        store.commit(commit(1)) // dopo load(): lettura e scrittura usano connessioni diverse
        assertEquals(listOf("truncate", "truncate"), store.pragma("journal_mode"))
        assertEquals(listOf("2", "2"), store.pragma("synchronous")) // FULL
    }

    @Test
    fun `old audit and old quarantines are dropped`() {
        process(keepAudit = 3) { store ->
            for (i in 1L..5) store.commit(commit(i))
            assertEquals(3, store.audit().size)
            assertTrue("Tick-5-0" in store.audit().last())
        }
        val refs = List(5) {
            file.writeBytes(ByteArray(8_192) { 0x5A })
            (process { it.load() } as LoadResult.Unreadable).diagnosticRef
        }
        assertEquals(refs.takeLast(3).toSet(), File(directory, "quarantine").list()!!.toSet())
    }
}
