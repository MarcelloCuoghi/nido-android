package org.opennest.nido.runtime.recovery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.api.DeviceId
import org.opennest.core.api.ProfileId
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Nomi brevi: vedi [RoomStateStoreTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36])
class RoomConfigStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val directory = File(context.noBackupFilesDir, "runtime-config")
    private val device = DeviceRecord(DeviceId("dev1"), ProfileId("p/1"), false, true, true)

    /** Ogni chiamata è un nuovo processo sugli stessi file. */
    private fun <T> process(block: suspend (RoomConfigStore) -> T): T = runBlocking {
        val store = RoomConfigStore(context)
        try {
            block(store)
        } finally {
            store.close()
        }
    }

    @Test
    fun `first start is empty`() = assertEquals(ConfigResult.Loaded(emptyList()), process { it.load() })

    @Test
    fun `devices survive`() {
        val enabled = device.copy(monitoringEnabled = true)
        process { it.save(device); it.save(enabled) }
        assertEquals(ConfigResult.Loaded(listOf(enabled)), process { it.load() })
    }

    @Test
    fun `ids only grow`() {
        val ids = process { s -> runBlocking { List(20) { async(Dispatchers.Default) { s.nextConnectionId(device.deviceId) } }.awaitAll() } }
        assertEquals((1L..20L).toList(), ids.sorted())
        process { it.save(device) } // salvare il dispositivo non azzera il contatore
        assertEquals(21L, process { it.nextConnectionId(device.deviceId) })
        assertEquals(1L, process { it.nextConnectionId(DeviceId("dev2")) })
    }

    @Test
    fun `a corrupt file is lost`() {
        process { it.save(device) }
        File(directory, "config.db").writeBytes(ByteArray(8_192) { 0x5A })
        val lost = process { it.load() }
        assertTrue(lost.toString(), lost is ConfigResult.Lost)
        assertEquals("la perdita resta dichiarata", lost, process { it.load() })
        process { it.save(device) }
        assertEquals(ConfigResult.Loaded(listOf(device)), process { it.load() })
    }

    @Test
    fun `a missing file is lost`() {
        process { it.save(device) }
        assertTrue(File(directory, "config.db").delete())
        assertTrue(process { it.load() } is ConfigResult.Lost)
    }
}
