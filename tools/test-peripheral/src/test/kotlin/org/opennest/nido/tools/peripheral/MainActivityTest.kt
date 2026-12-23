package org.opennest.nido.tools.peripheral

import android.Manifest.permission.BLUETOOTH_ADVERTISE
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.app.Application
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_DENIED
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 36])
class MainActivityTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val command = Intent(app, MainActivity::class.java).putExtra(MainActivity.EXTRA_ON, true)

    private fun launch(intent: Intent) = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()

    @Test
    fun `opening the app does not transmit`() {
        val activity = launch(Intent(app, MainActivity::class.java))
        assertEquals(app.getString(R.string.state_off), activity.status.text)
        assertEquals(app.getString(R.string.turn_on), activity.toggle.text)
    }

    @Test
    fun `with Bluetooth off it says so`() {
        shadowOf(app).grantPermissions(BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT)
        shadowOf(app.getSystemService(BluetoothManager::class.java).adapter).setEnabled(false)
        assertEquals(app.getString(R.string.failed_bluetooth_off), launch(command).status.text)
    }

    @Test
    @Config(sdk = [36])
    fun `a denied permission is explained`() {
        val activity = launch(command)
        val request = shadowOf(activity).lastRequestedPermission
        assertArrayEquals(arrayOf(BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT), request.requestedPermissions)
        activity.onRequestPermissionsResult(request.requestCode, request.requestedPermissions, intArrayOf(PERMISSION_DENIED, PERMISSION_DENIED))
        assertEquals(app.getString(R.string.failed_permission), activity.status.text)
    }
}
