package org.opennest.nido.tools.travel

import android.location.Location
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.location.DetectedActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.nido.runtime.travel.Activity
import org.opennest.nido.runtime.travel.TravelInput
import org.opennest.nido.runtime.travel.TravelSource
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36])
class TravelProbeTest {
    private val app = ApplicationProvider.getApplicationContext<TravelApplication>()

    @Test
    fun `activities are translated and tilting says nothing`() {
        assertEquals(Activity.IN_VEHICLE, activityOf(DetectedActivity.IN_VEHICLE, 80))
        assertEquals(Activity.OTHER, activityOf(DetectedActivity.IN_VEHICLE, 40))
        listOf(DetectedActivity.ON_FOOT, DetectedActivity.WALKING, DetectedActivity.RUNNING).forEach { assertEquals(Activity.ON_FOOT, activityOf(it, 80)) }
        assertEquals(Activity.OTHER, activityOf(DetectedActivity.ON_BICYCLE, 90))
        assertNull(activityOf(DetectedActivity.TILTING, 100))
    }

    @Test
    fun `a speed without accuracy is ignored`() {
        val location = Location("gps").apply { speed = 20f; elapsedRealtimeNanos = 7_000_000_000 }
        assertNull(speedOf(location))
        location.speedAccuracyMetersPerSecond = 1f
        assertEquals(7_000L, speedOf(location)?.atMs)
    }

    @Test
    fun `each candidate sees only its own source`() {
        val speed = TravelInput.SpeedRead(1f, 1f, 0)
        val lost = TravelInput.SourceLost(TravelSource.ACTIVITY)
        assertEquals(listOf(Candidate.SPEED, Candidate.BOTH), Candidate.entries.filter { it.uses(speed) })
        assertEquals(listOf(Candidate.ACTIVITY, Candidate.BOTH), Candidate.entries.filter { it.uses(lost) })
    }

    @Test
    fun `a trial compares the candidates and saves only totals`() {
        app.begin()
        app.mark(Truth.VEHICLE)
        repeat(12) {
            ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS)
            app.inputs(TravelInput.SpeedRead(20f, 1f, SystemClock.elapsedRealtime()))
        }
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        app.end()
        val report = app.report()
        assertTrue(report, report.lines().single { it.startsWith("VEHICLE/SPEED") }.contains("riconosciuto=1/1"))
        assertTrue(report, report.lines().single { it.startsWith("VEHICLE/ACTIVITY") }.contains("riconosciuto=0/1"))
        assertEquals(listOf("report.txt"), app.filesDir.listFiles().orEmpty().map(File::getName))
        assertFalse(app.running.value)
    }

    @Test
    fun `the screen explains a missing permission and starts nothing`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        assertTrue(activity.marks.values.none { it.isEnabled })
        activity.toggle.performClick()
        val request = shadowOf(activity).lastRequestedPermission
        assertNotNull(request)
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, IntArray(request.requestedPermissions.size) { -1 })
        assertEquals(app.getString(R.string.permissions_missing), activity.result.text)
        assertNull(shadowOf(app).nextStartedService)
    }
}
