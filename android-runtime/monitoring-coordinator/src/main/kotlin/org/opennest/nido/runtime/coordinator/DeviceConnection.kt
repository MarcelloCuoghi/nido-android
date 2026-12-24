package org.opennest.nido.runtime.coordinator

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import org.opennest.core.api.AdapterEvent
import org.opennest.core.api.ClosureState
import org.opennest.core.api.DeviceAdapter
import org.opennest.core.api.DeviceId
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.Identification
import org.opennest.core.api.LinkCause
import org.opennest.core.api.LinkState
import org.opennest.core.api.LoadState
import org.opennest.core.api.ObservationQuality
import org.opennest.core.api.PlatformEvent
import org.opennest.core.api.SignalValue
import kotlin.random.Random

/**
 * Tiene connesso un dispositivo e rispetta l'ordine di RFC-005 §7.2 a ogni connessione: `CONNECTED`, identificazione,
 * raccolta di `attach`, e alla fine `DISCONNECTED` con lo stesso `connectionId`. Non interpreta le osservazioni.
 */
internal class DeviceConnection(
    private val deviceId: DeviceId,
    private val profile: DeviceProfile,
    private val adapter: DeviceAdapter,
    private val transport: DeviceTransport,
    /** `null` se la radio è utilizzabile, altrimenti il motivo. Cambia **dopo** l'invio delle condizioni al Core (AND-018). */
    private val blockedBy: StateFlow<LinkCause?>,
    private val nextConnectionId: suspend () -> Long,
    private val submitLink: (PlatformEvent.LinkChanged) -> Unit,
    /** Ritorna quando l'engine ha ricevuto l'esito: `attach` si raccoglie solo dopo. */
    private val onFirmware: suspend (supported: Boolean) -> Unit,
    private val onEvent: (AdapterEvent) -> Unit,
    private val diagnostics: RuntimeDiagnostics,
) {
    /** Non termina mai da solo: AND-019. L'annullamento chiude il collegamento con `REQUESTED`. */
    suspend fun run(): Nothing {
        // Un permesso revocato si vede solo all'avvio: la revoca termina il processo (RFC-005 §7.1).
        if (blockedBy.value == LinkCause.PERMISSION_DENIED) {
            newConnectionId()?.let { submit(LinkState.UNAVAILABLE, LinkCause.PERMISSION_DENIED, it) }
        }
        var failures = 0
        while (true) {
            blockedBy.first { it == null }
            failures = if (attempt()) 0 else failures + 1
            delay(retryDelayMs(failures, Random.nextDouble()))
        }
    }

    /** Vero se il collegamento ha prodotto almeno un evento: solo allora il tentativo successivo è immediato. */
    private suspend fun attempt(): Boolean {
        val id = newConnectionId() ?: return false
        var connection: LinkConnection? = null
        var cause = LinkCause.REQUESTED
        var productive = false
        submit(LinkState.CONNECTING, null, id)
        try {
            cause = whileRadioUsable {
                val current = transport.connect(deviceId).also { connection = it }
                submit(LinkState.CONNECTED, null, id)
                serve(current) { productive = true }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive() // l'annullamento di chi chiama resta `REQUESTED`
            cause = when (e) {
                is SecurityException -> LinkCause.PERMISSION_DENIED
                is ConnectFailedException -> e.linkCause
                else -> LinkCause.UNKNOWN
            }
            diagnostics.report(RuntimeDiagnostic.ConnectFailed(typeName(e)))
        } finally {
            submit(LinkState.DISCONNECTED, cause, id)
            connection?.close()
        }
        return productive
    }

    private suspend fun whileRadioUsable(block: suspend () -> LinkCause): LinkCause = coroutineScope {
        val work = async { block() }
        val blocked = async { checkNotNull(blockedBy.first { it != null }) }
        select {
            work.onAwait { it }
            blocked.onAwait { it }
        }.also { coroutineContext.cancelChildren() }
    }

    private suspend fun serve(connection: LinkConnection, onProductive: () -> Unit): LinkCause = coroutineScope {
        val session = launch { identifyAndAttach(connection, onProductive) }
        val cause = select {
            connection.lost.onAwait { cause ->
                // Gli eventi ricevuti prima della caduta contano: un carico rilevato apre la sessione.
                withTimeoutOrNull(DRAIN_MS) { session.join() }
                cause
            }
            // Il flusso è finito: o il collegamento è caduto e la causa sta arrivando, o va chiuso. Senza
            // flusso un sensore `ON_CHANGE` resterebbe «corrente» per sempre.
            session.onJoin { withTimeoutOrNull(LOSS_SIGNAL_MS) { connection.lost.await() } ?: LinkCause.REQUESTED }
        }
        coroutineContext.cancelChildren()
        cause
    }

    private suspend fun identifyAndAttach(connection: LinkConnection, onProductive: () -> Unit) {
        try {
            val supported = identify(connection)
            // A collegamento caduto l'esito negativo non dice nulla del firmware.
            if (!supported && connection.lost.isCompleted) return
            onFirmware(supported)
            if (!supported) {
                diagnostics.report(RuntimeDiagnostic.FirmwareUnsupported(profile.profileId))
                awaitCancellation() // il collegamento resta: `attach` non si raccoglie (RFC-005 §7.2)
            }
            adapter.attach(deviceId, profile, connection.link).collect {
                onProductive()
                onEvent(it)
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            diagnostics.report(RuntimeDiagnostic.AdapterFailed(typeName(e)))
        }
    }

    /**
     * Una lettura fallita e un firmware non supportato danno lo stesso esito, ma solo il secondo sospende il
     * monitoraggio per tutto il collegamento: si ripete. L'attesa copre anche una caduta segnalata in ritardo, che
     * annulla questa funzione.
     */
    private suspend fun identify(connection: LinkConnection): Boolean {
        repeat(IDENTIFY_ATTEMPTS) {
            val result = adapter.identify(connection.link)
            if (result is Identification.Supported) {
                return result.profileId == profile.profileId && result.info.firmware in profile.firmwareVersions.orEmpty()
            }
            delay(LOSS_SIGNAL_MS)
        }
        return false
    }

    private suspend fun newConnectionId(): Long? = try {
        nextConnectionId()
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        diagnostics.report(RuntimeDiagnostic.ConfigWriteFailed(typeName(e)))
        null
    }

    private fun submit(state: LinkState, cause: LinkCause?, connectionId: Long) =
        submitLink(PlatformEvent.LinkChanged(deviceId, state, cause, connectionId))

    /** Parametri tecnici, non soglie di sicurezza. */
    internal companion object {
        const val DRAIN_MS = 500L
        const val LOSS_SIGNAL_MS = 500L
        const val IDENTIFY_ATTEMPTS = 3
        private const val RETRY_MIN_MS = 250L
        private const val RETRY_MAX_MS = 30_000L

        /** [jitter] da 0 a 1 allunga l'attesa fino a un quarto: più dispositivi non riprovano insieme (AND-019). */
        fun retryDelayMs(failures: Int, jitter: Double): Long {
            val base = (RETRY_MIN_MS shl failures.coerceIn(0, 10)).coerceAtMost(RETRY_MAX_MS)
            return base + (base * jitter / 4).toLong()
        }
    }
}

/**
 * Cambio di stato di prova (AND-024): prima il segnale primario positivo, poi quello negativo, entrambi rilevati
 * direttamente. Uno stato sconosciuto non conta.
 */
internal class StateChangeCheck {
    private var positiveSeen = false

    /** Vero quando il cambio è completo. */
    fun accept(event: AdapterEvent, profile: DeviceProfile): Boolean {
        val data = (event as? AdapterEvent.Observation)?.data ?: return false
        if (data.value.signal != profile.primarySignal || data.quality != ObservationQuality.DIRECT) return false
        when (isPositive(data.value)) {
            true -> positiveSeen = true
            false -> return positiveSeen
            null -> Unit
        }
        return false
    }

    private fun isPositive(value: SignalValue): Boolean? = when (value) {
        is SignalValue.SeatLoad -> when (value.state) {
            LoadState.LOAD_DETECTED -> true
            LoadState.NO_LOAD -> false
            LoadState.UNKNOWN -> null
        }
        is SignalValue.Restraint -> when (value.state) {
            ClosureState.CLOSED -> true
            ClosureState.OPEN -> false
            ClosureState.UNKNOWN -> null
        }
        else -> null
    }
}
