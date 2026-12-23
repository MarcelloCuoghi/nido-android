package org.opennest.nido

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.ApplicationInfo
import android.content.res.XmlResourceParser
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.DeviceId
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.time.Duration

/** Nomi brevi: su Windows SQLite si ferma a 260 caratteri di percorso. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NidoAppTest {
    private val app: NidoApplication = ApplicationProvider.getApplicationContext()
    private val runtime get() = app.runtime

    private fun <T> waitFor(block: suspend () -> T): T = runBlocking { withTimeout(15_000) { block() } }

    private fun health(condition: (RuntimeHealthSnapshot) -> Boolean) = waitFor { runtime.health.first(condition) }

    /** Telefono pronto, dispositivo simulato associato, confermato e abilitato. */
    private fun monitoredDevice(): DeviceId {
        shadowOf(app as Application).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setState(BluetoothAdapter.STATE_ON)
        waitFor { runtime.onAppVisible().join() }
        runtime.associate()
        val id = health { it.deviceReadiness.isNotEmpty() }.deviceReadiness.keys.single()
        health { it.lastSensorObservationAt != null }
        runtime.setLoad(id, true)
        runtime.setLoad(id, false)
        waitFor { runtime.confirmed.first { id in it } }
        waitFor { runtime.enable(id).join() }
        assertEquals(null, runtime.notice.value)
        return id
    }

    @Test
    fun `sim run`() {
        ShadowLog.clear()
        val id = monitoredDevice()
        assertEquals("org.opennest.nido.runtime.service.MonitoringService", shadowOf(app as Application).nextStartedService?.component?.className)
        runtime.setLoad(id, true)
        waitFor { runtime.engine.first { id in it.sessions } }
        val health = health { it.readiness == ProtectionReadiness.DEGRADED }
        assertEquals(setOf(id), health.monitoredDeviceIds)

        runtime.setInRange(id, false)
        waitFor { runtime.engine.first { s -> !s.assessments.getValue(id).primaryCanReduceRisk && s.sessions.isNotEmpty() } }
        Thread.sleep(100)
        shadowClock(Duration.ofSeconds(4))
        waitFor { runtime.engine.first { s -> s.openIncidents.any { it.family == RiskFamily.POSSIBLE_SEPARATION } } }
        // Senza consegna reale il percorso d'avviso è dichiarato compromesso, mai accettato per finta.
        waitFor { runtime.engine.first { s -> s.openIncidents.any { it.family == RiskFamily.ALERT_PATH_COMPROMISED } } }

        waitFor { runtime.disable(id, reviewed = false).join() }
        assertEquals(Notice.REVIEW_BEFORE_DISABLE, runtime.notice.value)
        waitFor { runtime.disable(id, reviewed = true).join() }
        health { it.monitoredDeviceIds.isEmpty() }
        assertNoPersonalData()
    }

    private fun shadowClock(by: Duration) {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(by)
        assertTrue(SystemClock.elapsedRealtime() > 0)
    }

    /** AND-T40, per la parte che esiste in M1: log e file dell'app. L'esportazione diagnostica non c'è ancora. */
    private fun assertNoPersonalData() {
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        val logged = ShadowLog.getLogsForTag("Nido").joinToString("\n") { it.msg }
        assertTrue("nessun log da controllare", logged.isNotBlank())
        val files = app.noBackupFilesDir.walk().filter(File::isFile).joinToString("\n") { it.readBytes().toString(Charsets.ISO_8859_1) }
        assertTrue(files.isNotBlank())
        for (text in listOf(logged, files)) {
            assertTrue("indirizzo MAC", !Regex("(?i)\\b([0-9a-f]{2}:){5}[0-9a-f]{2}\\b").containsMatchIn(text))
            assertTrue("coordinate", !Regex("(?i)latitude|longitude").containsMatchIn(text))
            adapter.name?.takeIf { it.isNotBlank() }?.let { assertTrue("nome Bluetooth", it !in text) }
        }
    }

    @Test
    fun `AND-T39 files`() {
        monitoredDevice()
        val outside = File(app.dataDir.path).walk().filter { it.isFile && !it.startsWith(app.noBackupFilesDir) }
            .filter { it.extension == "db" || "state" in it.name || "run" in it.name }.toList()
        assertEquals(emptyList<File>(), outside)
        assertTrue(File(app.noBackupFilesDir, "engine-state/state.db").exists())
        assertTrue(File(app.noBackupFilesDir, "runtime-config/config.db").exists())
    }

    @Test
    fun `AND-T39 rules`() {
        assertEquals(0, app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        val excluded = mutableMapOf<String, MutableSet<String>>()
        val parser = app.resources.getXml(R.xml.data_extraction_rules)
        var section = ""
        while (parser.next() != XmlResourceParser.END_DOCUMENT) {
            if (parser.eventType != XmlResourceParser.START_TAG) continue
            when (parser.name) {
                "data-extraction-rules" -> Unit
                "exclude" -> {
                    assertEquals(".", parser.getAttributeValue(null, "path"))
                    excluded.getValue(section) += parser.getAttributeValue(null, "domain")
                }
                else -> { section = parser.name; excluded[section] = mutableSetOf() }
            }
        }
        val all = setOf("root", "file", "database", "sharedpref", "external").let { it + (it - "external").map { d -> "device_$d" } }
        assertEquals(setOf("cloud-backup", "device-transfer", "cross-platform-transfer").associateWith { all }, excluded.toMap())
    }

    @Test
    fun `AND-022 texts`() {
        val forbidden = Regex("(?i)sicur|garanti|certificat|omologat|protett|sempre|affidabil")
        val texts = R.string::class.java.fields.associate { it.name to app.getString(it.getInt(null)) }
        assertEquals(emptyMap<String, String>(), texts.filterKeys { own(it) }.filterValues { forbidden.containsMatchIn(it) })
        assertTrue(texts.filterValues { "protezione" in it }.values.all { "non usare come protezione" in it })
    }

    /** Solo i testi di Nido: le librerie ne aggiungono altri. */
    private fun own(name: String) = listOf("app_", "banner", "section", "incident", "sensor", "readiness", "blocker", "action", "confirm", "disable", "enable", "command", "nido_").any(name::startsWith)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NidoScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun `AND-022 banner`() {
        compose.onNodeWithText(compose.activity.getString(R.string.action_associate)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.banner)).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.banner_simulation)).assertIsDisplayed()
    }
}
