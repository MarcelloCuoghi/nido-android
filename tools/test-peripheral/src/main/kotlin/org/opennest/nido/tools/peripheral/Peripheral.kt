package org.opennest.nido.tools.peripheral

enum class Failure { BLUETOOTH_OFF, UNSUPPORTED, PERMISSION, RADIO }

sealed interface PeripheralState {
    data object Off : PeripheralState
    data object Starting : PeripheralState
    data object On : PeripheralState
    data class Failed(val failure: Failure, val code: Int = 0) : PeripheralState
}

/** [start] risponde una volta, anche più tardi; [stop] si può chiamare sempre e chiude anche i collegamenti aperti. */
interface Radio {
    fun start(onResult: (PeripheralState.Failed?) -> Unit)
    fun stop()
}

/** Esegue [action] dopo il ritardo; la funzione restituita lo annulla. */
fun interface Timer {
    fun after(delayMs: Long, action: () -> Unit): () -> Unit
}

/** Accende e spegne la trasmissione. Si usa da un solo thread. */
class Peripheral(private val radio: Radio, private val timer: Timer, private val onState: (PeripheralState) -> Unit) {
    private var attempt = 0
    private var cancelOff: () -> Unit = {}

    var state: PeripheralState = PeripheralState.Off
        private set(value) {
            field = value
            onState(value)
        }

    /** Con [offAfterMs] si spegne da sola, contando da quando trasmette davvero. */
    fun turnOn(offAfterMs: Long? = null) {
        release()
        val current = attempt
        state = PeripheralState.Starting
        radio.start { failed ->
            if (current != attempt) return@start // risposta di un avvio già annullato
            if (failed != null) {
                fail(failed)
            } else {
                state = PeripheralState.On
                if (offAfterMs != null) cancelOff = timer.after(offAfterMs, ::turnOff)
            }
        }
    }

    fun turnOff() {
        release()
        state = PeripheralState.Off
    }

    /** Il Bluetooth spento ferma la trasmissione senza alcun callback. */
    fun bluetoothTurnedOff() {
        if (state == PeripheralState.On || state == PeripheralState.Starting) fail(PeripheralState.Failed(Failure.BLUETOOTH_OFF))
    }

    fun fail(failed: PeripheralState.Failed) {
        release()
        state = failed
    }

    private fun release() {
        attempt++
        cancelOff()
        cancelOff = {}
        radio.stop()
    }
}
