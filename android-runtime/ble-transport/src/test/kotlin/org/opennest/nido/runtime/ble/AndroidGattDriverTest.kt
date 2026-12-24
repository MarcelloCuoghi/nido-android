package org.opennest.nido.runtime.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.DeviceId
import org.opennest.core.api.GattFailure
import org.opennest.core.api.GattServiceInfo
import org.opennest.core.api.WriteMode
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID

/** Traduzione da e verso le API di Android. Con le ombre di Robolectric: non dice nulla di una radio vera. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36])
class AndroidGattDriverTest {
    private val events = Recorder()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Indirizzo inventato. */
    private val device: BluetoothDevice =
        context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("C0:00:00:00:00:01")
    private val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
    private val state = characteristic(1, BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY)
    private val command = characteristic(2, BluetoothGattCharacteristic.PROPERTY_WRITE)
    private val indicated = characteristic(3, BluetoothGattCharacteristic.PROPERTY_INDICATE)
    private lateinit var client: GattClient
    private lateinit var gatt: BluetoothGatt
    private val callback: BluetoothGattCallback get() = shadowOf(gatt).gattCallback

    private fun characteristic(n: Int, properties: Int) =
        BluetoothGattCharacteristic(uuid(n), properties, BluetoothGattCharacteristic.PERMISSION_READ).also {
            it.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_WRITE))
            service.addCharacteristic(it)
        }

    private fun ref(n: Int) = CharacteristicRef(SERVICE.toString().uppercase(), uuid(n).toString().uppercase())

    @Before
    fun open() {
        client = driver { device }.open(DeviceId("d"), true, events)
        gatt = shadowOf(device).bluetoothGatts.single()
        shadowOf(gatt).addDiscoverableService(service)
        gatt.connect()
        assertNull(client.discoverServices())
        events.log.clear()
    }

    private fun driver(deviceOf: (DeviceId) -> BluetoothDevice?) =
        AndroidGattDriver(context, deviceOf)

    @Test
    fun `connection states and raw codes pass unchanged`() {
        callback.onConnectionStateChange(gatt, 0, BluetoothProfile.STATE_CONNECTED)
        callback.onConnectionStateChange(gatt, 0, BluetoothProfile.STATE_DISCONNECTING)
        callback.onConnectionStateChange(gatt, 8, BluetoothProfile.STATE_DISCONNECTED)
        callback.onServiceChanged(gatt)
        callback.onReadRemoteRssi(gatt, -60, 133)
        assertEquals(listOf("connection true 0", "connection false 8", "changed", "rssi 133"), events.log)
    }

    @Test
    fun `services are listed`() {
        callback.onServicesDiscovered(gatt, 0)
        assertEquals(listOf(GattServiceInfo(SERVICE.toString(), listOf(1, 2, 3).map { uuid(it).toString() })), events.services)
    }

    /** Il riferimento torna come è stato chiesto, anche con una grafia diversa: altrimenti la sessione lo ignorerebbe. */
    @Test
    fun `callbacks carry the reference used by the caller`() {
        client.read(ref(1))
        client.write(ref(2), byteArrayOf(5), WriteMode.WITH_RESPONSE)
        events.log.clear()
        deliver(state, byteArrayOf(7), read = true)
        deliver(state, byteArrayOf(8), read = false)
        callback.onCharacteristicWrite(gatt, command, 3)
        callback.onDescriptorWrite(gatt, state.getDescriptor(CCCD), 0)
        assertEquals(
            listOf("read ${ref(1)} [7] 0", "notification ${ref(1)} [8]", "write ${ref(2)} 3", "subscription ${ref(1)} 0"),
            events.log,
        )
    }

    @Suppress("DEPRECATION")
    private fun deliver(characteristic: BluetoothGattCharacteristic, value: ByteArray, read: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (read) callback.onCharacteristicRead(gatt, characteristic, value, 0)
            else callback.onCharacteristicChanged(gatt, characteristic, value)
        } else {
            characteristic.value = value
            if (read) callback.onCharacteristicRead(gatt, characteristic, 0)
            else callback.onCharacteristicChanged(gatt, characteristic)
        }
        value[0] = 0 // l'evento porta una copia
    }

    @Test
    fun `an operation the peripheral does not offer is refused`() {
        assertEquals(GattFailure.NOT_FOUND, client.read(ref(9)))
        assertEquals(GattFailure.NOT_FOUND, client.read(CharacteristicRef("non un uuid", "a")))
        assertEquals(GattFailure.NOT_PERMITTED, client.read(ref(2)))
        assertEquals(GattFailure.NOT_PERMITTED, client.write(ref(1), byteArrayOf(1), WriteMode.WITH_RESPONSE))
        assertEquals(GattFailure.NOT_PERMITTED, client.write(ref(2), byteArrayOf(1), WriteMode.WITHOUT_RESPONSE))
        assertEquals(GattFailure.NOT_PERMITTED, client.setNotifications(ref(2), true))
        assertTrue(events.log.isEmpty())
    }

    @Test
    fun `notifications and indications write the matching descriptor value`() {
        shadowOf(gatt).allowCharacteristicNotification(state)
        shadowOf(gatt).allowCharacteristicNotification(indicated)
        assertNull(client.setNotifications(ref(1), true))
        assertEquals(listOf<Byte>(1, 0), shadowOf(gatt).latestWrittenBytes.toList())
        assertNull(client.setNotifications(ref(3), true))
        assertEquals(listOf<Byte>(2, 0), shadowOf(gatt).latestWrittenBytes.toList())
        assertNull(client.setNotifications(ref(1), false))
        assertEquals(listOf<Byte>(0, 0), shadowOf(gatt).latestWrittenBytes.toList())
    }

    @Test
    fun `closing releases the radio and a missing association does not start`() {
        client.close()
        client.close()
        assertTrue(shadowOf(gatt).isClosed)
        assertTrue(runCatching { driver { null }.open(DeviceId("d"), true, events) }.exceptionOrNull() is IllegalStateException)
    }

    private class Recorder : GattEvents {
        val log = mutableListOf<String>()
        var services = emptyList<GattServiceInfo>()

        override fun onConnection(connected: Boolean, status: Int) {
            log += "connection $connected $status"
        }

        override fun onServices(services: List<GattServiceInfo>, status: Int) {
            this.services = services
        }

        override fun onRead(ref: CharacteristicRef, value: ByteArray, status: Int) {
            log += "read $ref ${value.toList()} $status"
        }

        override fun onWrite(ref: CharacteristicRef, status: Int) {
            log += "write $ref $status"
        }

        override fun onSubscription(ref: CharacteristicRef, status: Int) {
            log += "subscription $ref $status"
        }

        override fun onRssi(status: Int) {
            log += "rssi $status"
        }

        override fun onNotification(ref: CharacteristicRef, value: ByteArray) {
            log += "notification $ref ${value.toList()}"
        }

        override fun onServicesChanged() {
            log += "changed"
        }
    }

    private companion object {
        val SERVICE: UUID = uuid(0xA)
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** UUID inventati. */
        fun uuid(n: Int): UUID = UUID.fromString("0000abc%x-1111-2222-3333-444455556666".format(n))
    }
}
