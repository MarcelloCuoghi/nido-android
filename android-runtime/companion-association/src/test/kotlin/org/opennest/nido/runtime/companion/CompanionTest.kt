package org.opennest.nido.runtime.companion

import android.app.Application
import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.DevicePresenceEvent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AssociationInfoBuilder

class PresenceApp : Application(), PresenceListenerProvider {
    val seen = mutableListOf<Pair<Int, Presence>>()
    override val presenceListener = PresenceListener { id, presence -> seen += id to presence }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = PresenceApp::class, sdk = [33, 36])
class CompanionTest {
    private val app = ApplicationProvider.getApplicationContext<PresenceApp>()
    private val service = Robolectric.setupService(CompanionPresenceService::class.java)

    private fun association(id: Int): AssociationInfo = AssociationInfoBuilder.newBuilder()
        .setId(id).setPackageName(app.packageName).setDeviceMacAddress("02:00:00:00:00:01")
        .setDisplayName("test").setLastTimeConnectedMs(0).build()

    private fun setFeature(present: Boolean) = shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP, present)

    @Test
    @Config(sdk = [36])
    @Suppress("DEPRECATION") // il costruttore nuovo richiede Android 37
    fun `each event becomes one presence`() {
        listOf(
            DevicePresenceEvent.EVENT_BLE_APPEARED, DevicePresenceEvent.EVENT_BT_CONNECTED,
            DevicePresenceEvent.EVENT_BT_DISCONNECTED, DevicePresenceEvent.EVENT_BLE_DISAPPEARED,
            DevicePresenceEvent.EVENT_SELF_MANAGED_APPEARED,
        ).forEach { service.onDevicePresenceEvent(DevicePresenceEvent(7, it, null)) }
        assertEquals(listOf(7 to Presence.NEARBY, 7 to Presence.CONNECTED, 7 to Presence.DISCONNECTED, 7 to Presence.GONE), app.seen)
    }

    @Test
    @Suppress("DEPRECATION")
    fun `the old callbacks count only before Android 16`() {
        service.onDeviceAppeared(association(7))
        service.onDeviceDisappeared(association(7))
        val expected = listOf(7 to Presence.NEARBY, 7 to Presence.GONE).takeIf { android.os.Build.VERSION.SDK_INT < 36 }.orEmpty()
        assertEquals(expected, app.seen)
    }

    @Test
    fun `without the system feature there is no presence`() {
        setFeature(false)
        assertNull(companionAssociations(app))
        setFeature(true)
        assertNotNull(companionAssociations(app))
    }

    @Test
    @Config(sdk = [31, 32])
    fun `before Android 13 there is no presence`() {
        setFeature(true)
        assertNull(companionAssociations(app))
    }

    @Test
    fun `a removed association cannot be observed`() {
        setFeature(true)
        val associations = companionAssociations(app)!!
        assertTrue(associations.ids().isEmpty())
        assertFalse(associations.observe(7))
        assertFalse(associations.stopObserving(7))
        assertFalse(associations.forget(7))
    }

    @Test
    fun `association reports consent, result and failure`() {
        setFeature(true)
        val steps = mutableListOf<AssociationStep>()
        companionAssociations(app)!!.associate(BluetoothLeDeviceFilter.Builder().setScanFilter(ScanFilter.Builder().build()).build(), steps::add)
        val callback = shadowOf(app.getSystemService(CompanionDeviceManager::class.java)).lastAssociationCallback
        callback.onAssociationCreated(association(9))
        callback.onFailure("x")
        assertEquals(listOf(AssociationStep.Created(9), AssociationStep.Failed), steps)
    }
}
