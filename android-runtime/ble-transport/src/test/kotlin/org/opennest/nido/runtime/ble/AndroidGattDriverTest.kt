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
import org.robolectric.shadow.api.Shadow
import java.util.UUID

/** Traduzione da e verso le API di Android. Con le ombre di Robolectric: non dice nulla di una radio vera. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36], shadows = [RecordingGatt::class, RecordingDevice::class])
class AndroidGattDriverTest {
    private val events = Recorder()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** Indirizzo inventato. */
    private val device: BluetoothDevice =
        context.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice("C0:00:00:00:00:01")
    private val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
    private val state = characteristic(1, BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY)
    private val command = characteristic(2, BluetoothGattCharacteristic.PROPERTY_WRITE)
    @Suppress("unused")
    private val indicated = characteristic(3, BluetoothGattCharacteristic.PROPERTY_INDICATE)
    @Suppress("unused")
    private val fast = characteristic(4, BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE)
    @Suppress("unused")
    private val both = characteristic(5, BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_NOTIFY)
    private lateinit var client: GattClient
    private lateinit var gatt: BluetoothGatt
    private val callback: BluetoothGattCallback get() = shadowOf(gatt).gattCallback

    private fun characteristic(n: Int, properties: Int) =
        BluetoothGattCharacteristic(uuid(n), properties, BluetoothGattCharacteristic.PERMISSION_READ).also {
            it.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_WRITE))
            service.addCharacteristic(it)
        }

    private fun ref(n: Int) = CharacteristicRef(SERVICE.toString(), uuid(n).toString())

    @Before
    fun open() {
        client = driver { device }.open(DeviceId("d"), true, events)
        gatt = shadowOf(device).bluetoothGatts.single()
        shadowOf(gatt).addDiscoverableService(service)
        gatt.connect()
        assertNull(client.discoverServices())
        events.log.clear()
        recording().calls.clear()
    }

    private fun recording(): RecordingGatt = Shadow.extract(gatt)

    private fun recordingDevice(): RecordingDevice = Shadow.extract(device)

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
        assertEquals(listOf(GattServiceInfo(SERVICE.toString(), listOf(1, 2, 3, 4, 5).map { uuid(it).toString() })), events.services)
    }

    @Test
    fun `the request is persistent only when asked and always low energy`() {
        driver { device }.open(DeviceId("d"), false, events)
        assertEquals(listOf(true to BluetoothDevice.TRANSPORT_LE, false to BluetoothDevice.TRANSPORT_LE), recordingDevice().requests)
    }

    @Test
    fun `reads and writes reach the radio with their value and type`() {
        assertNull(client.read(ref(1)))
        assertNull(client.write(ref(2), byteArrayOf(5), WriteMode.WITH_RESPONSE))
        assertNull(client.write(ref(4), byteArrayOf(6), WriteMode.WITHOUT_RESPONSE))
        assertNull(client.readRssi())
        assertEquals(listOf("read 1", "write 2 [5] type 2", "write 4 [6] type 1", "rssi"), recording().calls)
        // Il campo che il sistema rilegge se ripete la scrittura dopo l'autenticazione.
        assertEquals(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT, command.writeType)
        recording().accept = false
        assertEquals(GattFailure.OTHER, client.read(ref(1)))
        assertEquals(
            if (Build.VERSION.SDK_INT >= 33) GattFailure.BUSY else GattFailure.OTHER,
            client.write(ref(2), byteArrayOf(5), WriteMode.WITH_RESPONSE),
        )
    }

    /** Prima di API 33 valore scritto e valore ricevuto condividono un campo. */
    @Test
    fun `a characteristic that also notifies is not written before API 33`() {
        val expected = if (Build.VERSION.SDK_INT >= 33) null else GattFailure.OTHER
        assertEquals(expected, client.write(ref(5), byteArrayOf(1), WriteMode.WITH_RESPONSE))
    }

    @Test
    fun `an ambiguous reference is refused`() {
        characteristic(1, BluetoothGattCharacteristic.PROPERTY_READ)
        assertEquals(GattFailure.OTHER, client.read(ref(1)))
    }

    @Test
    fun `a connection that arrives after closing is closed again`() {
        client.close()
        recording().calls.clear()
        callback.onConnectionStateChange(gatt, 0, BluetoothProfile.STATE_CONNECTED)
        assertEquals(listOf("disconnect", "close"), recording().calls)
        assertTrue(events.log.isEmpty())
    }

    @Test
    fun `callbacks carry the canonical reference`() {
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
        assertNull(client.setNotifications(ref(1), true))
        assertNull(client.setNotifications(ref(3), true))
        assertNull(client.setNotifications(ref(1), false))
        assertEquals(
            listOf("local 1 true", "cccd 1 [1, 0]", "local 3 true", "cccd 3 [2, 0]", "local 1 false", "cccd 1 [0, 0]"),
            recording().calls,
        )
    }

    @Test
    fun `closing releases the radio and a missing association does not start`() {
        client.close()
        client.close()
        assertEquals(listOf("disconnect", "close"), recording().calls.take(2))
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
