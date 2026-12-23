package org.opennest.nido.runtime.coordinator

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.nido.runtime.coordinator.RuntimeBlocker.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

/** Telefono simulato da Robolectric: i valori veri di ogni modello si misurano in M5. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36])
class AndroidPlatformStatusTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val bluetooth = shadowOf(app.getSystemService(BluetoothManager::class.java).adapter)

    @Before
    fun readyPhone() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        bluetooth.setState(BluetoothAdapter.STATE_ON)
        listOf(NotificationChannelIds.CRITICAL, NotificationChannelIds.SESSION, NotificationChannelIds.WARNING)
            .forEach { channel(it, NotificationManager.IMPORTANCE_HIGH) }
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, true)
        app.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, 5, 0)
    }

    private fun channel(id: String, importance: Int) =
        notifications.createNotificationChannel(NotificationChannel(id, id, importance))

    private fun blockers(tested: Boolean = true) = AndroidPlatformStatus(app, alertTestPassed = { tested }).blockers.value

    /** Esclusi quelli che Robolectric non lascia impostare allo stesso modo su ogni versione. */
    private val uncontrolled = setOf(UNUSED_APP_RESTRICTIONS_ACTIVE, FULL_SCREEN_INTENT_UNAVAILABLE)

    @Test
    fun `a ready phone has only the known gaps`() {
        assertEquals(setOf(TRAVEL_CONTEXT_UNAVAILABLE), blockers() - uncontrolled)
        assertTrue(ALERT_TEST_NOT_PASSED in blockers(tested = false))
    }

    @Test
    fun `each check has its blocker`() {
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(notifications).setNotificationsEnabled(false)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        shadowOf(app.getSystemService(ActivityManager::class.java)).setBackgroundRestricted(true)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIgnoringBatteryOptimizations(app.packageName, false)
        app.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, 0, 0)
        val expected = setOf(
            BLUETOOTH_PERMISSION_MISSING, NOTIFICATION_PERMISSION_MISSING, EXACT_ALARM_PERMISSION_MISSING,
            BACKGROUND_RESTRICTED, BATTERY_OPTIMIZATION_ACTIVE, ALARM_VOLUME_MUTED, TRAVEL_CONTEXT_UNAVAILABLE,
        )
        assertEquals(expected, blockers() - uncontrolled)
    }

    @Test
    fun `a missing or silenced channel is blocked`() {
        notifications.deleteNotificationChannel(NotificationChannelIds.CRITICAL)
        channel(NotificationChannelIds.WARNING, NotificationManager.IMPORTANCE_NONE)
        assertTrue(blockers().containsAll(setOf(CRITICAL_CHANNEL_BLOCKED, SECONDARY_CHANNEL_BLOCKED)))
    }

    @Test
    fun `AND-018 the radio counts as off while it is turning off`() {
        val status = AndroidPlatformStatus(app)
        assertFalse(BLUETOOTH_OFF in status.blockers.value)
        bluetooth.setState(BluetoothAdapter.STATE_TURNING_OFF)
        app.sendBroadcast(Intent(BluetoothAdapter.ACTION_STATE_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(BLUETOOTH_OFF in status.blockers.value)
    }
}
