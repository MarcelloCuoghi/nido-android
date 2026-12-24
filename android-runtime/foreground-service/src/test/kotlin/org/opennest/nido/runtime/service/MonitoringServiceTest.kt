package org.opennest.nido.runtime.service

import android.Manifest
import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeviceId
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.api.SessionId
import org.opennest.core.api.SessionOrigin
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.safety.MonitoringSession
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private val device = DeviceId("dev1")
private val now = MonotonicInstant(BootSessionId("boot"), 0)

private fun health(readiness: ProtectionReadiness, monitored: Boolean = true, recovered: Boolean = true) = RuntimeHealthSnapshot(
    readiness, emptyMap(), emptySet(), if (monitored) setOf(device) else emptySet(), null, now.takeIf { recovered },
)

private val running = EngineSnapshot.STARTING.copy(phase = EnginePhase.RUNNING)

class HostApplication : Application(), MonitoringHostProvider, MonitoringHost {
    override val monitoringHost: MonitoringHost get() = this
    override val health = MutableStateFlow(health(ProtectionReadiness.DEGRADED))
    override val engine = MutableStateFlow(running)
    val starts = mutableListOf<Pair<Boolean, String?>>()

    override val alertTestRunning = MutableStateFlow(false)
    val wakeAlarms = mutableListOf<WakeAlarm>()

    override fun onWakeAlarm(alarm: WakeAlarm, done: () -> Unit) {
        wakeAlarms += alarm
        done()
    }

    override fun onServiceStart(denied: Boolean, reason: String?) {
        starts += denied to reason
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36], application = HostApplication::class)
class MonitoringServiceTest {
    private val app: HostApplication = ApplicationProvider.getApplicationContext()
    private val controller = Robolectric.buildService(MonitoringService::class.java)
    private val service get() = controller.get()

    @Before
    fun permission() {
        createNotificationChannels(app)
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun text(): String = shadowOf(app.getSystemService(NotificationManager::class.java))
        .getNotification(MonitoringService.NOTIFICATION_ID).extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    @Test
    fun `it runs in foreground as a connected device`() {
        assertEquals(Service.START_STICKY, controller.create().get().onStartCommand(null, 0, 1))
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE, service.foregroundServiceType)
        assertEquals(listOf<Pair<Boolean, String?>>(false to null), app.starts)
        idle()
        app.health.value = health(ProtectionReadiness.UNAVAILABLE)
        idle()
        assertEquals(app.getString(R.string.nido_notification_unavailable), text())
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `AND-T15 a refused foreground start is reported and not retried`() {
        for (error in listOf(ForegroundServiceStartNotAllowedException("background"), SecurityException("permission"))) {
            app.starts.clear()
            val refused = Robolectric.buildService(MonitoringService::class.java).create().get()
            shadowOf(refused).setThrowInStartForeground(error)
            assertEquals(Service.START_NOT_STICKY, refused.onStartCommand(null, 0, 1))
            assertTrue(shadowOf(refused).isStoppedBySelf)
            assertEquals(listOf<Pair<Boolean, String?>>(true to error.javaClass.simpleName), app.starts)
        }
    }

    @Test
    fun `AND-T15 a refused start from the app is reported`() {
        val refusing = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName =
                throw ForegroundServiceStartNotAllowedException("background")
        }
        MonitoringService.startIfNeeded(refusing, app)
        assertEquals(listOf<Pair<Boolean, String?>>(true to "ForegroundServiceStartNotAllowedException"), app.starts)
    }

    @Test
    fun `it starts only with a monitored device and the permission`() {
        fun started(context: Context = app) = MonitoringService.startIfNeeded(context, app).let { shadowOf(app).nextStartedService }
        assertEquals(MonitoringService::class.java.name, started()?.component?.className)
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        assertNull(started())
        assertEquals(listOf<Pair<Boolean, String?>>(true to "BLUETOOTH_CONNECT"), app.starts)
        app.health.value = health(ProtectionReadiness.SETUP_REQUIRED, monitored = false)
        assertNull(started())
        assertEquals(1, app.starts.size)
    }

    @Test
    fun `it stops only when nothing is left to follow`() {
        controller.create().get().onStartCommand(null, 0, 1)
        idle()
        app.health.value = health(ProtectionReadiness.SETUP_REQUIRED, monitored = false)
        idle()
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `the alert test keeps it only while it runs`() {
        app.health.value = health(ProtectionReadiness.SETUP_REQUIRED, monitored = false)
        app.alertTestRunning.value = true
        MonitoringService.startForAlertTest(app, app)
        assertEquals(MonitoringService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        controller.create().get().onStartCommand(null, 0, 1)
        idle()
        assertTrue(MonitoringService.isRunning)
        assertEquals(app.getString(R.string.nido_notification_test), text())
        assertFalse(shadowOf(service).isStoppedBySelf)
        app.alertTestRunning.value = false
        idle()
        assertTrue(shadowOf(service).isStoppedBySelf)
        controller.destroy()
        assertFalse(MonitoringService.isRunning)
    }

    /** Uno stop deciso per l'avvio precedente non deve fermare quello nuovo. */
    @Test
    fun `a stop applies only to the start it was decided for`() {
        app.health.value = health(ProtectionReadiness.SETUP_REQUIRED, monitored = false)
        controller.create().get().onStartCommand(null, 0, 4)
        idle()
        assertEquals(4, shadowOf(service).stopSelfId)
        service.onStartCommand(null, 0, 5)
        idle()
        assertEquals(5, shadowOf(service).stopSelfId)
        controller.destroy()
    }

    @Test
    fun `an unknown state never stops it`() {
        val none = health(ProtectionReadiness.SETUP_REQUIRED, monitored = false)
        val session = MonitoringSession(SessionId("dev1:s1"), SessionOrigin.EVIDENCE, now, null, null)
        assertTrue(canStop(none, running))
        assertFalse("engine in avvio", canStop(none, EngineSnapshot.STARTING))
        assertFalse("configurazione illeggibile", canStop(none.copy(readiness = ProtectionReadiness.UNAVAILABLE), running))
        assertFalse("ripristino in corso", canStop(none.copy(lastRecoveryAt = null), running))
        assertFalse("sessione aperta", canStop(none, running.copy(sessions = mapOf(device to session))))
        assertFalse("dispositivo abilitato", canStop(health(ProtectionReadiness.DEGRADED), running))
    }
}
