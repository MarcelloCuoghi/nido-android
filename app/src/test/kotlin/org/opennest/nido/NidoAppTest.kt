package org.opennest.nido

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.pm.ApplicationInfo
import android.content.res.XmlResourceParser
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeviceId
import org.opennest.core.engine.EnginePhase
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.opennest.nido.runtime.service.MonitoringService
import org.opennest.nido.runtime.service.WakeAlarm
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowPowerManager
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

    /** Il sistema tiene sveglia la CPU solo durante `onReceive`: il lock serve prima di ritornare. */
    @Test
    fun `alarm wake`() {
        ShadowPowerManager.clearWakeLocks()
        val done = CompletableDeferred<Unit>()
        app.monitoringHost.onWakeAlarm(WakeAlarm.DEADLINE) { done.complete(Unit) }
        assertTrue(ShadowPowerManager.getLatestWakeLock().isHeld)
        waitFor { withTimeout(6_000) { done.await() } } // prima del limite di 8 s: il ripristino è finito davvero
        assertEquals(EnginePhase.RUNNING, waitFor { runtime.engine.first { it.phase != EnginePhase.STARTING } }.phase)
    }

    private fun readyForAlertTest() {
        shadowOf(app as Application).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.POST_NOTIFICATIONS,
        )
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setState(BluetoothAdapter.STATE_ON)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        app.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
        shadowOf(app.getSystemService(PowerManager::class.java)).turnScreenOn(false)
        waitFor { runtime.onAppVisible().join() }
    }

    private fun armAlertTest() {
        runtime.appVisible.value = true
        waitFor { runtime.startAlertTest().join() }
        assertEquals(AlertTestState.Armed, runtime.alertTest.value)
        runtime.appVisible.value = false
        waitUntil { runtime.testRecord.dueAt != null }
    }

    /** I controlli letti da Android: senza, una prova diversa da un allarme vero potrebbe risultare superata. */
    @Test
    fun `alert test checks`() {
        readyForAlertTest()
        fun outcome(): AlertTestState {
            armAlertTest()
            app.monitoringHost.onWakeAlarm(WakeAlarm.ALERT_TEST) {}
            return waitFor { runtime.alertTest.first { it != AlertTestState.Armed } }
        }
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.turnScreenOn(true)
        assertEquals(AlertTestState.Invalid(InvalidTest.SCREEN_ON), outcome())
        power.turnScreenOn(false)

        val service = Robolectric.buildService(MonitoringService::class.java).create()
        assertEquals(AlertTestState.Invalid(InvalidTest.SERVICE_RUNNING), outcome())
        service.destroy()

        val volume = app.getSystemService(AudioManager::class.java)
        armAlertTest()
        volume.setStreamVolume(AudioManager.STREAM_ALARM, 0, 0)
        app.monitoringHost.onWakeAlarm(WakeAlarm.ALERT_TEST) {}
        waitFor { runtime.alertTest.first { it == AlertTestState.Invalid(InvalidTest.NOT_ALLOWED) } }
        volume.setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)

        assertEquals(AlertTestState.Running, outcome())
        waitUntil { shadowOf(app as Application).nextStartedService != null }
        app.monitoringHost.onServiceStart(denied = true, reason = "test")
        waitFor { runtime.alertTest.first { it == AlertTestState.Done(AlertTestReport(serviceRefused = true)) } }
    }

    /** Il processo è terminato durante l'attesa: quello nuovo annulla l'allarme appena l'app si apre. */
    @Test
    fun `alert test after a restart`() {
        readyForAlertTest()
        armAlertTest()
        val restarted = NidoRuntime(app)
        waitFor { restarted.health.first { it.lastRecoveryAt != null } }
        assertTrue(restarted.testRecord.dueAt != null)
        restarted.appVisible.value = true
        waitUntil { restarted.testRecord.dueAt == null }
        assertEquals(AlertTestState.Idle, restarted.alertTest.value)
    }

    /** AND-T21: dall'allarme al servizio e all'esito. Poi l'abilitazione ferma una prova in corso. */
    @Test
    fun `alert test`() {
        readyForAlertTest()
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        val service = "org.opennest.nido.runtime.service.MonitoringService"
        fun shown() = notifications.getNotification("incident:nido-alert-test", 2) != null
        fun ring() {
            armAlertTest()
            app.monitoringHost.onWakeAlarm(WakeAlarm.ALERT_TEST) {}
            waitUntil { shadowOf(app as Application).nextStartedService?.component?.className == service }
            app.monitoringHost.onServiceStart(denied = false, reason = null)
            waitUntil(::shown)
            Thread.sleep(5_200) // durata minima
        }
        waitFor { runtime.onAppVisible().join() }
        health { RuntimeBlocker.ALERT_TEST_NOT_PASSED in it.blockers }
        runtime.testRecord.save(true)
        waitFor { runtime.onAppVisible().join() }
        health { RuntimeBlocker.ALERT_TEST_NOT_PASSED !in it.blockers }
        ring()
        health { RuntimeBlocker.ALERT_TEST_NOT_PASSED in it.blockers }
        runtime.appVisible.value = true
        waitFor { runtime.alertTest.first { it is AlertTestState.Asking } }
        waitUntil { !shown() }
        assertTrue("non passa dall'engine", runtime.engine.value.openIncidents.none { it.id.value == "nido-alert-test" })
        val refused = (runtime.alertTest.value as AlertTestState.Asking).refused
        waitFor { runtime.answerAlertTest(AlertTest.CHANNELS).join() }
        // In Robolectric la riproduzione non avanza: il suono risulta interrotto dopo l'avvio.
        assertEquals(setOf(DeliveryChannel.LOCAL_AUDIO), refused)
        assertEquals(AlertTestState.Done(AlertTestReport(refused = refused)), runtime.alertTest.value)
        assertFalse(runtime.testRecord.passed)

        ring()
        monitoredDevice()
        assertEquals(AlertTestState.Idle, runtime.alertTest.value)
        waitUntil { !shown() }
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
        val risk = runtime.engine.value.openIncidents.single { it.family == RiskFamily.POSSIBLE_SEPARATION }
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        waitUntil { notifications.getNotification("incident:${risk.id.value}", 2) != null }
        waitFor { runtime.acknowledge(risk.id).join() }
        val seen = waitFor { runtime.engine.first { s -> s.openIncidents.any { it.id == risk.id && it.acknowledgement != null } } }
        assertTrue("la presa visione non chiude il rischio", seen.openIncidents.any { it.id == risk.id })
        waitFor { runtime.confirmPhysicalCheck(id).join() }
        waitFor { runtime.engine.first { s -> s.openIncidents.none { it.deviceId == id } && id !in s.sessions } }
        assertEquals(SeatSign.UNKNOWN, seatSign(runtime.engine.value, id))

        runtime.setInRange(id, true)
        runtime.setLoad(id, true)
        waitFor { runtime.engine.first { id in it.sessions } }
        waitFor { runtime.disable(id, reviewed = false).join() }
        assertEquals(Notice.REVIEW_BEFORE_DISABLE, runtime.notice.value)
        waitFor { runtime.disable(id, reviewed = true).join() }
        health { it.monitoredDeviceIds.isEmpty() }
        assertNoPersonalData()
    }

    private fun waitUntil(condition: () -> Boolean) = waitFor { while (!condition()) delay(20) }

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
        val texts = listOf("src/main/res", "../android-runtime/foreground-service/src/main/res").flatMap { res ->
            Regex("<(?:string|item)[^>]*>([^<]*)<").findAll(File(res, "values/strings.xml").readText()).map { it.groupValues[1] }
        }
        assertTrue("testi non trovati", texts.size > 100)
        assertEquals(emptyList<String>(), texts.filter(forbidden::containsMatchIn))
        assertTrue(texts.filter { "protezione" in it }.all { "non usare come protezione" in it })
    }
}
