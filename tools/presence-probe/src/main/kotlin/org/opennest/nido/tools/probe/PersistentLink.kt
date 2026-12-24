package org.opennest.nido.tools.probe

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.companion.CompanionDeviceManager
import android.content.Context

/**
 * Richiesta di connessione persistente (AND-019), come la terrebbe Nido con la strategia B. Senza una periferica associata
 * cerca un indirizzo inventato: è il caso più frequente nella giornata, il telefono lontano dal seggiolino.
 */
@SuppressLint("MissingPermission") // gestito con SecurityException
class PersistentLink(private val context: Context, private val log: (String) -> Unit) {
    private var gatt: BluetoothGatt? = null

    fun open() {
        close()
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return log("BLUETOOTH_UNAVAILABLE")
        val associated = context.getSystemService(CompanionDeviceManager::class.java)?.myAssociations.orEmpty()
            .firstNotNullOfOrNull { it.deviceMacAddress }?.toString()?.uppercase()
        try {
            val device = adapter.getRemoteLeDevice(associated ?: ABSENT_ADDRESS, BluetoothDevice.ADDRESS_TYPE_RANDOM)
            @Suppress("DEPRECATION") // la variante nuova richiede Android 37
            gatt = device.connectGatt(context, true, callback, BluetoothDevice.TRANSPORT_LE)
            log(if (gatt == null) "LINK_REFUSED" else if (associated == null) "LINK_WAITING_ABSENT" else "LINK_WAITING")
        } catch (_: SecurityException) {
            log("PERMISSION_MISSING")
        }
    }

    fun close() {
        try {
            gatt?.close()
        } catch (_: SecurityException) {
            // Permesso revocato: il collegamento non esiste più.
        }
        gatt = null
    }

    private val callback = object : BluetoothGattCallback() {
        /** Con `autoConnect` il sistema continua a cercare dopo una caduta: non si riapre nulla. */
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) =
            log(if (newState == BluetoothProfile.STATE_CONNECTED) "LINK_CONNECTED $status" else "LINK_LOST $status")
    }

    private companion object {
        /** Indirizzo casuale statico inventato, non assegnato a nessun prodotto. */
        const val ABSENT_ADDRESS = "C0:00:00:00:00:01"
    }
}
