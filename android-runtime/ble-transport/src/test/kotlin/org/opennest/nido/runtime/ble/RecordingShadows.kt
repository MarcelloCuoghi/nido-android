package org.opennest.nido.runtime.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBluetoothDevice
import org.robolectric.shadows.ShadowBluetoothGatt

/** Le ombre di Robolectric non dicono con quali argomenti sono state chiamate, né in che ordine. */
@Implements(BluetoothGatt::class)
class RecordingGatt : ShadowBluetoothGatt() {
    val calls = mutableListOf<String>()
    var accept = true

    private fun BluetoothGattCharacteristic.number() = uuid.toString().substringBefore('-').last()

    private fun record(call: String): Boolean {
        calls += call
        return accept
    }

    private fun code(ok: Boolean) = if (ok) BluetoothStatusCodes.SUCCESS else BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY

    @Implementation
    override fun readCharacteristic(characteristic: BluetoothGattCharacteristic) = record("read ${characteristic.number()}")

    @Implementation
    override fun readRemoteRssi() = record("rssi")

    @Implementation(maxSdk = 32)
    @Suppress("DEPRECATION")
    override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic) =
        record("write ${characteristic.number()} ${characteristic.value.toList()} type ${characteristic.writeType}")

    @Implementation(minSdk = 33)
    override fun writeCharacteristic(characteristic: BluetoothGattCharacteristic, value: ByteArray, writeType: Int) =
        code(record("write ${characteristic.number()} ${value.toList()} type $writeType"))

    @Implementation
    override fun setCharacteristicNotification(characteristic: BluetoothGattCharacteristic, enable: Boolean) =
        record("local ${characteristic.number()} $enable")

    @Implementation(maxSdk = 32)
    @Suppress("DEPRECATION")
    override fun writeDescriptor(descriptor: BluetoothGattDescriptor) =
        record("cccd ${descriptor.characteristic.number()} ${descriptor.value.toList()}")

    @Implementation(minSdk = 33)
    override fun writeDescriptor(descriptor: BluetoothGattDescriptor, value: ByteArray) =
        code(record("cccd ${descriptor.characteristic.number()} ${value.toList()}"))

    @Implementation
    override fun disconnect() {
        calls += "disconnect"
    }

    @Implementation
    override fun close() {
        calls += "close"
    }
}

@Implements(BluetoothDevice::class)
class RecordingDevice : ShadowBluetoothDevice() {
    /** `autoConnect` e trasporto di ogni richiesta. */
    val requests = mutableListOf<Pair<Boolean, Int>>()

    @Implementation
    override fun connectGatt(context: Context?, autoConnect: Boolean, callback: BluetoothGattCallback?, transport: Int): BluetoothGatt {
        requests += autoConnect to transport
        return super.connectGatt(context, autoConnect, callback, transport)
    }
}
