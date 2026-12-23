package org.opennest.nido.tools.probe

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.app.Service
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.nido.runtime.companion.Presence
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 36])
class ProbeTest {
    private val app = ApplicationProvider.getApplicationContext<ProbeApplication>()

    private fun kinds() = app.events.last(20).drop(1).map { it.substringBefore(' ') }

    @Test
    fun `appearing starts the service and disappearing does not stop it`() {
        shadowOf(app).grantPermissions(BLUETOOTH_CONNECT)
        app.presenceListener.onPresence(7, Presence.GONE)
        assertNull(shadowOf(app).nextStartedService)
        app.presenceListener.onPresence(7, Presence.NEARBY)
        assertNotNull(shadowOf(app).nextStartedService)
        app.presenceListener.onPresence(7, Presence.GONE)
        assertNull(shadowOf(app).nextStoppedService)
        assertEquals(listOf("PROCESS_START", "GONE", "NEARBY", "GONE"), app.events.last(9))
    }

    @Test
    fun `the service keeps beating until it stops`() {
        val service = Robolectric.buildService(ProbeService::class.java).create().startCommand(0, 1)
        ShadowLooper.idleMainLooper(2 * ProbeService.BEAT_MS, TimeUnit.MILLISECONDS)
        service.destroy()
        ShadowLooper.idleMainLooper(ProbeService.BEAT_MS, TimeUnit.MILLISECONDS)
        assertEquals(listOf("SERVICE_FOREGROUND", "ALIVE", "ALIVE", "ALIVE", "SERVICE_STOPPED"), kinds())
    }

    @Test
    fun `only the continuous service comes back after the system kills it`() {
        val presence = Robolectric.buildService(ProbeService::class.java).create()
        assertEquals(Service.START_NOT_STICKY, presence.get().onStartCommand(Intent(), 0, 1))
        presence.destroy()
        val recreated = Robolectric.buildService(ProbeService::class.java).create()
        assertEquals(Service.START_STICKY, recreated.get().onStartCommand(null, 0, 1))
        recreated.destroy()
        assertEquals(listOf("SERVICE_FOREGROUND", "SERVICE_STOPPED", "SERVICE_RECREATED", "LINK_WAITING_ABSENT", "SERVICE_STOPPED"), kinds())
    }

    @Test
    fun `the adb command starts the continuous service`() {
        shadowOf(app).grantPermissions(BLUETOOTH_CONNECT)
        Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(MainActivity.EXTRA_DO, "continuous")).setup().destroy()
        val started = shadowOf(app).nextStartedService
        val service = Robolectric.buildService(ProbeService::class.java).create()
        service.get().onStartCommand(started, 0, 1)
        // Un evento di presenza durante il continuo non lo declassa e non apre un secondo collegamento.
        assertEquals(Service.START_STICKY, service.get().onStartCommand(Intent(), 0, 2))
        service.destroy()
        assertEquals(1, kinds().count { it == "LINK_WAITING_ABSENT" })
    }

    @Test
    fun `the log has both clocks and no association number`() {
        val file = File(app.cacheDir, "e.csv")
        EventLog(file, { 5 }, { 1_000 }).add("NEARBY")
        assertEquals("5;1000;NEARBY\n", file.readText())
        app.presenceListener.onPresence(987_654, Presence.NEARBY)
        assertTrue("987654" !in File(app.filesDir, "events.csv").readText())
    }

    @Test
    fun `the screen opens and shows the history`() {
        Robolectric.buildActivity(MainActivity::class.java).setup().destroy()
        app.events.add("AFTER")
        assertEquals("AFTER", app.events.last(1).single())
    }
}
