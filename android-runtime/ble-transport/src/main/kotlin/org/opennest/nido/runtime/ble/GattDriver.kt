package org.opennest.nido.runtime.ble

import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.DeviceId
import org.opennest.core.api.GattFailure
import org.opennest.core.api.GattServiceInfo
import org.opennest.core.api.LinkCause
import org.opennest.core.api.WriteMode

/** Radio del telefono, senza regole proprie: coda, tempi e cause stanno in [GattSession]. */
fun interface GattDriver {
    /**
     * Avvia un solo tentativo di connessione. [autoConnect] = richiesta persistente (AND-019). Gli eventi possono
     * arrivare da qualunque thread, anche prima che questa funzione ritorni. Lancia se il tentativo non può partire.
     */
    fun open(deviceId: DeviceId, autoConnect: Boolean, events: GattEvents): GattClient
}

/**
 * Un tentativo di connessione. Ogni operazione restituisce `null` se è partita: allora l'esito arriva in [GattEvents].
 * Altrimenti il motivo del rifiuto, e nessun evento.
 */
interface GattClient {
    fun discoverServices(): GattFailure?

    fun read(ref: CharacteristicRef): GattFailure?

    fun write(ref: CharacteristicRef, value: ByteArray, mode: WriteMode): GattFailure?

    /** Attiva o disattiva le notifiche, compresa la scrittura del CCCD. */
    fun setNotifications(ref: CharacteristicRef, enabled: Boolean): GattFailure?

    fun readRssi(): GattFailure?

    /** Interrompe il tentativo o la connessione e libera la radio. Non lancia e non sospende. */
    fun close()
}

/** `status` è il codice grezzo della piattaforma; 0 = riuscito. I valori ricevuti sono copie. */
interface GattEvents {
    fun onConnection(connected: Boolean, status: Int)

    fun onServices(services: List<GattServiceInfo>, status: Int)

    fun onRead(ref: CharacteristicRef, value: ByteArray, status: Int)

    fun onWrite(ref: CharacteristicRef, status: Int)

    fun onSubscription(ref: CharacteristicRef, status: Int)

    fun onRssi(status: Int)

    fun onNotification(ref: CharacteristicRef, value: ByteArray)

    /** I servizi scoperti non valgono più. */
    fun onServicesChanged()
}

internal const val STATUS_OK = 0

/**
 * Causa di una disconnessione (RFC-005 §7.1). Codici grezzi: in questo callback `8` è il timeout del collegamento, mentre
 * la costante pubblica con lo stesso valore ha un altro significato.
 */
internal fun linkCauseOf(status: Int): LinkCause = when (status) {
    0x08, 147 -> LinkCause.TIMEOUT // 147 = GATT_CONNECTION_TIMEOUT (API 35)
    0x05, 0x06, 0x3D, 137 -> LinkCause.DEVICE_ERROR // autenticazione, chiave mancante, MIC errato, bond perso
    else -> LinkCause.UNKNOWN
}

/** Esito di un'operazione fallita. Qui `8` è `GATT_INSUFFICIENT_AUTHORIZATION`. */
internal fun gattFailureOf(status: Int): GattFailure = when (status) {
    0x02, 0x03, 0x05, 0x08, 0x0F, 137 -> GattFailure.NOT_PERMITTED
    0x0A -> GattFailure.NOT_FOUND
    else -> GattFailure.OTHER
}
