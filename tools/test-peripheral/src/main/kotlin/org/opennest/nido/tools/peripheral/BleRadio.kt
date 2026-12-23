package org.opennest.nido.tools.peripheral

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.UUID

/** Servizio inventato per le prove: non corrisponde a nessun prodotto. */
val TEST_SERVICE: UUID = UUID.fromString("520c582f-1633-449b-bc40-aef97d8633b1")

/** La lettura richiede un collegamento cifrato, quindi fa partire l'accoppiamento. */
val PAIRING_CHARACTERISTIC: UUID = UUID.fromString("58790fa3-f217-4846-a020-7acb5d89ab3f")

/**
 * Annuncio BLE con un piccolo server GATT. Un telefono trasmette con un indirizzo che cambia: per ritrovarlo, la presenza
 * CDM ha bisogno dell'accoppiamento (RFC-005 §4.1). Il nome del telefono non si trasmette.
 */
@SuppressLint("MissingPermission") // ogni chiamata passa da un punto che gestisce SecurityException
class BleRadio(private val context: Context) : Radio {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null

    override fun start(onResult: (PeripheralState.Failed?) -> Unit) {
        stop()
        val adapter = manager?.adapter
        if (adapter == null) return onResult(PeripheralState.Failed(Failure.UNSUPPORTED))
        if (!adapter.isEnabled) return onResult(PeripheralState.Failed(Failure.BLUETOOTH_OFF))
        val advertiser = adapter.bluetoothLeAdvertiser ?: return onResult(PeripheralState.Failed(Failure.UNSUPPORTED))
        val opened = Session(advertiser, onResult)
        session = opened
        try {
            opened.open()
        } catch (_: SecurityException) {
            onResult(PeripheralState.Failed(Failure.PERMISSION))
        }
    }

    override fun stop() {
        session?.close()
        session = null
    }

    private inner class Session(
        private val advertiser: BluetoothLeAdvertiser,
        private val onResult: (PeripheralState.Failed?) -> Unit,
    ) {
        private var server: BluetoothGattServer? = null
        private val connected = mutableSetOf<BluetoothDevice>()

        fun open() {
            val opened = manager.openGattServer(context, gatt) ?: return onResult(radioError(0))
            server = opened
            val service = BluetoothGattService(TEST_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    PAIRING_CHARACTERISTIC,
                    BluetoothGattCharacteristic.PROPERTY_READ,
                    BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED,
                ),
            )
            // L'annuncio parte in onServiceAdded: chi si collega trova già il servizio.
            if (!opened.addService(service)) onResult(radioError(0))
        }

        fun close() {
            try {
                advertiser.stopAdvertising(advertising)
                server?.let { s ->
                    connected.forEach(s::cancelConnection)
                    s.close()
                }
            } catch (_: SecurityException) {
                // Permesso revocato: il sistema ha già chiuso tutto.
            } catch (_: IllegalStateException) {
                // Bluetooth spento: non c'è più nulla da fermare.
            }
            connected.clear()
            server = null
        }

        /** I callback arrivano da altri thread; quelli di una sessione chiusa si ignorano. */
        private fun onMain(action: () -> Unit) {
            main.post {
                if (session !== this) return@post
                try {
                    action()
                } catch (_: SecurityException) {
                    onResult(PeripheralState.Failed(Failure.PERMISSION))
                }
            }
        }

        private fun advertise() = advertiser.startAdvertising(
            AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
                .setConnectable(true)
                .setTimeout(0)
                .build(),
            AdvertiseData.Builder().setIncludeDeviceName(false).addServiceUuid(ParcelUuid(TEST_SERVICE)).build(),
            advertising,
        )

        private val advertising = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = onMain { onResult(null) }
            override fun onStartFailure(errorCode: Int) = onMain {
                onResult(if (errorCode == ADVERTISE_FAILED_FEATURE_UNSUPPORTED) PeripheralState.Failed(Failure.UNSUPPORTED) else radioError(errorCode))
            }
        }

        private val gatt = object : BluetoothGattServerCallback() {
            override fun onServiceAdded(status: Int, service: BluetoothGattService) = onMain {
                if (status == BluetoothGatt.GATT_SUCCESS) advertise() else onResult(radioError(status))
            }

            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = onMain {
                if (newState == BluetoothProfile.STATE_CONNECTED) connected += device else connected -= device
            }

            override fun onCharacteristicReadRequest(
                device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic,
            ) = onMain {
                server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, byteArrayOf())
            }
        }
    }

    private fun radioError(code: Int) = PeripheralState.Failed(Failure.RADIO, code)
}
