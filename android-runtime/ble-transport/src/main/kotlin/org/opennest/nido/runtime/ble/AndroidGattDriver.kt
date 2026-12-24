package org.opennest.nido.runtime.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.DeviceId
import org.opennest.core.api.GattFailure
import org.opennest.core.api.GattServiceInfo
import org.opennest.core.api.WriteMode
import java.util.UUID

/**
 * [GattDriver] su `BluetoothGatt`. Non riprova e non interpreta nulla.
 *
 * Limiti: un UUID presente più volte è ambiguo e viene rifiutato; prima di API 33 non si scrive su una caratteristica che
 * invia anche notifiche, perché il sistema usa lo stesso campo per il valore ricevuto e per quello da scrivere.
 */
@SuppressLint("MissingPermission") // la `SecurityException` la gestisce chi chiama
class AndroidGattDriver(
    context: Context,
    /** `null` se l'associazione non esiste più. L'indirizzo non va mai registrato (AND-T40). */
    private val deviceOf: (DeviceId) -> BluetoothDevice?,
) : GattDriver {
    private val context = context.applicationContext

    override fun open(deviceId: DeviceId, autoConnect: Boolean, events: GattEvents): GattClient {
        val device = checkNotNull(deviceOf(deviceId)) { "dispositivo non associato" }
        val callback = Callback(events)
        val gatt = checkNotNull(device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)) {
            "connessione rifiutata dal sistema"
        }
        return Client(gatt, callback)
    }

    private class Client(private val gatt: BluetoothGatt, private val callback: Callback) : GattClient {
        override fun discoverServices() = started(gatt.discoverServices())

        override fun readRssi() = started(gatt.readRemoteRssi())

        override fun read(ref: CharacteristicRef): GattFailure? = with(ref) { characteristic ->
            if (!characteristic.has(BluetoothGattCharacteristic.PROPERTY_READ)) return GattFailure.NOT_PERMITTED
            started(gatt.readCharacteristic(characteristic))
        }

        override fun write(ref: CharacteristicRef, value: ByteArray, mode: WriteMode): GattFailure? = with(ref) { characteristic ->
            val (property, type) = when (mode) {
                WriteMode.WITH_RESPONSE ->
                    BluetoothGattCharacteristic.PROPERTY_WRITE to BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                WriteMode.WITHOUT_RESPONSE ->
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE to BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            if (!characteristic.has(property)) return GattFailure.NOT_PERMITTED
            // Anche da API 33: se il sistema ripete la scrittura dopo l'autenticazione usa questo campo, non il parametro.
            characteristic.writeType = type
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return started(gatt.writeCharacteristic(characteristic, value, type))
            }
            if (characteristic.has(NOTIFYING)) return GattFailure.OTHER
            @Suppress("DEPRECATION") // unica forma prima di API 33
            characteristic.run {
                this.value = value
                started(gatt.writeCharacteristic(this))
            }
        }

        override fun setNotifications(ref: CharacteristicRef, enabled: Boolean): GattFailure? = with(ref) { characteristic ->
            val value = when {
                !enabled -> BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                characteristic.has(BluetoothGattCharacteristic.PROPERTY_NOTIFY) -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                characteristic.has(BluetoothGattCharacteristic.PROPERTY_INDICATE) -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                else -> return GattFailure.NOT_PERMITTED
            }
            val descriptor = characteristic.getDescriptor(CCCD) ?: return GattFailure.NOT_FOUND
            if (!gatt.setCharacteristicNotification(characteristic, enabled)) return GattFailure.OTHER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return started(gatt.writeDescriptor(descriptor, value))
            @Suppress("DEPRECATION") // unica forma prima di API 33
            descriptor.run {
                this.value = value
                started(gatt.writeDescriptor(this))
            }
        }

        /** Con il permesso revocato o lo stack caduto non c'è più nulla da chiudere. `close` si tenta comunque. */
        override fun close() {
            callback.closed = true
            gatt.release()
        }

        private inline fun with(ref: CharacteristicRef, block: (BluetoothGattCharacteristic) -> GattFailure?): GattFailure? {
            val found = gatt.services.filter { it.uuid.toString() == ref.serviceUuid }
                .flatMap { it.characteristics }.filter { it.uuid.toString() == ref.characteristicUuid }
            return when (found.size) {
                0 -> GattFailure.NOT_FOUND
                1 -> block(found.single())
                else -> GattFailure.OTHER
            }
        }

        private fun BluetoothGattCharacteristic.has(property: Int) = properties and property != 0

        /** `false` non dice il motivo. */
        private fun started(ok: Boolean): GattFailure? = if (ok) null else GattFailure.OTHER

        private fun started(code: Int): GattFailure? = when (code) {
            BluetoothStatusCodes.SUCCESS -> null
            BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> GattFailure.BUSY
            BluetoothStatusCodes.ERROR_GATT_WRITE_NOT_ALLOWED,
            BluetoothStatusCodes.ERROR_MISSING_BLUETOOTH_CONNECT_PERMISSION,
            -> GattFailure.NOT_PERMITTED
            else -> GattFailure.OTHER
        }
    }

    private class Callback(private val events: GattEvents) : BluetoothGattCallback() {
        @Volatile
        var closed = false

        private fun refOf(characteristic: BluetoothGattCharacteristic) =
            CharacteristicRef(characteristic.service.uuid.toString(), characteristic.uuid.toString())

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            // Nelle versioni meno recenti di Android una chiusura arrivata durante la registrazione del client non ha effetto, e il tentativo
            // prosegue: senza questa seconda chiusura resterebbe una connessione che nessuno possiede. Se il dispositivo è
            // fuori portata la richiesta resta comunque aperta finché non torna.
            if (closed) return gatt.release()
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> events.onConnection(true, status)
                BluetoothProfile.STATE_DISCONNECTED -> events.onConnection(false, status)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = events.onServices(
            gatt.services.map { s -> GattServiceInfo(s.uuid.toString(), s.characteristics.map { it.uuid.toString() }) },
            status,
        )

        override fun onServiceChanged(gatt: BluetoothGatt) = events.onServicesChanged()

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) = events.onRssi(status)

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            events.onWrite(refOf(characteristic), status)

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid == CCCD) events.onSubscription(refOf(descriptor.characteristic), status)
        }

        // Da API 33 il sistema chiama solo le forme con il valore, prima solo le altre.

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) = events.onRead(refOf(characteristic), value.copyOf(), status)

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) =
            events.onNotification(refOf(characteristic), value.copyOf())

        @Deprecated("Prima di API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) =
            events.onRead(refOf(characteristic), characteristic.value?.copyOf() ?: ByteArray(0), status)

        @Deprecated("Prima di API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) =
            events.onNotification(refOf(characteristic), characteristic.value?.copyOf() ?: ByteArray(0))
    }

    private companion object {
        /** Client Characteristic Configuration, assegnato dal Bluetooth SIG. */
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val NOTIFYING = BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE

        fun BluetoothGatt.release() {
            runCatching { disconnect() }
            runCatching { close() }
        }
    }
}
