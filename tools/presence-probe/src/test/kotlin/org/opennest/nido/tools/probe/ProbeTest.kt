package org.opennest.nido.tools.probe

import android.Manifest.permission.BLUETOOTH_CONNECT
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
        assertEquals(listOf("SERVICE_FOREGROUND", "ALIVE", "ALIVE", "SERVICE_STOPPED"), app.events.last(9).drop(1))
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
