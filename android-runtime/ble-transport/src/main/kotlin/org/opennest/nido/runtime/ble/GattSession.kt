package org.opennest.nido.runtime.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.GattFailure
import org.opennest.core.api.GattLink
import org.opennest.core.api.GattResult
import org.opennest.core.api.GattServiceInfo
import org.opennest.core.api.LinkCause
import org.opennest.core.api.WriteMode
import org.opennest.nido.runtime.coordinator.ConnectFailedException
import org.opennest.nido.runtime.coordinator.LinkConnection
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostic
import org.opennest.nido.runtime.coordinator.RuntimeDiagnostics
import java.util.concurrent.atomic.AtomicBoolean

/** Notifiche non attivate: il flusso non deve finire come se il collegamento fosse caduto. */
class GattSubscriptionException(reason: GattFailure) : Exception("notifiche non attivate: $reason")

/**
 * Un tentativo di connessione e il collegamento che ne nasce: una sola operazione GATT alla volta, ognuna con un limite di
 * tempo (AND-014). Dopo la fine non torna più attiva e gli eventi in ritardo non hanno effetto.
 *
 * Android non annulla un'operazione avviata. Per questo un'operazione resta in coda anche se chi l'ha chiesta rinuncia,
 * e una scaduta chiude il collegamento: la sua risposta tardiva sembrerebbe quella dell'operazione successiva.
 */
internal class GattSession(
    /** Vive più a lungo della sessione. */
    private val scope: CoroutineScope,
    private val operationTimeoutMs: Long,
    private val diagnostics: RuntimeDiagnostics,
) : GattLink, LinkConnection, GattEvents {
    private enum class Kind { DISCOVER, READ, WRITE, SUBSCRIBE }

    private class Operation(val kind: Kind, val ref: CharacteristicRef?) {
        val done = CompletableDeferred<GattResult<Any>>()
    }

    private val lock = Any()
    private val queue = Mutex()

    // Protetti da [lock].
    private var client: GattClient? = null
    private var ended = false
    private var pending: Operation? = null
    private var services: List<GattServiceInfo>? = null
    private var servicesStale = false
    private val subscriptions = mutableMapOf<CharacteristicRef, Channel<ByteArray>>()

    /** Quelle confermate dalla periferica. */
    private val listening = mutableSetOf<CharacteristicRef>()

    /** Ultima lettura riuscita: la periferica sa rispondere a questa. */
    private var lastRead: CharacteristicRef? = null

    /** Fallisce con [ConnectFailedException] se il tentativo finisce prima. */
    val connected = CompletableDeferred<Unit>()

    override val link: GattLink get() = this
    override val lost = CompletableDeferred<LinkCause>()

    /** Da chiamare una volta, con il risultato di [GattDriver.open]. */
    fun opened(client: GattClient) {
        val alreadyEnded = synchronized(lock) {
            this.client = client
            ended
        }
        if (alreadyEnded) client.close()
    }

    override fun close() = end(LinkCause.REQUESTED)

    fun end(cause: LinkCause, status: Int? = null) {
        val client: GattClient?
        val operation: Operation?
        val queues: List<Channel<ByteArray>>
        synchronized(lock) {
            if (ended) return
            ended = true
            client = this.client // se manca ancora, chiude [opened]
            operation = pending
            pending = null
            queues = subscriptions.values.toList()
            subscriptions.clear()
        }
        lost.complete(cause)
        operation?.done?.complete(LINK_LOST)
        queues.forEach { it.close() }
        connected.completeExceptionally(ConnectFailedException(cause))
        client?.close()
        report(RuntimeDiagnostic.LinkEnded(cause, status))
    }

    /** Un difetto della diagnostica non deve fermare il runtime. */
    private fun report(event: RuntimeDiagnostic) {
        val _ = runCatching { diagnostics.report(event) }
    }

    // --- GattLink ---

    /** Elenco vuoto a collegamento caduto, anche perché la scoperta non è riuscita. */
    override suspend fun services(): List<GattServiceInfo> = enqueue(needsServices = false) { discovered() }.valueOrNull().orEmpty()

    override suspend fun read(ref: CharacteristicRef): GattResult<ByteArray> =
        ref.canonical().let { key -> enqueue { run(Kind.READ, key) { it.read(key) } } }

    override suspend fun write(ref: CharacteristicRef, value: ByteArray, mode: WriteMode): GattResult<Unit> {
        val key = ref.canonical()
        val copy = value.copyOf()
        return enqueue { run(Kind.WRITE, key) { it.write(key, copy, mode) } }
    }

    /** Una sola raccolta per caratteristica alla volta. */
    override fun notifications(ref: CharacteristicRef): Flow<ByteArray> = flow {
        val key = ref.canonical()
        // Registrata prima di attivare il CCCD: la prima notifica può precedere la conferma.
        val values = Channel<ByteArray>(Channel.UNLIMITED)
        synchronized(lock) {
            if (ended) return@flow
            check(key !in subscriptions) { "notifiche già attive" }
            subscriptions[key] = values
        }
        try {
            val result = enqueue { run<Unit>(Kind.SUBSCRIBE, key) { it.setNotifications(key, true) } }
            // A collegamento caduto si consegnano comunque le notifiche già arrivate.
            if (result is GattResult.Failed && result.reason != GattFailure.LINK_LOST && !lost.isCompleted) throw GattSubscriptionException(result.reason)
            if (result is GattResult.Ok) {
                synchronized(lock) { listening += key }
                onTraffic() // da qui la scadenza è quella del silenzio
            }
            for (value in values) emit(value)
        } finally {
            val active = synchronized(lock) {
                listening -= key
                subscriptions.remove(key, values)
            }
            if (active) unsubscribe(key)
        }
    }

    private fun unsubscribe(ref: CharacteristicRef) {
        scope.launch {
            queue.withLock {
                val wantedAgain = synchronized(lock) { ref in subscriptions }
                if (!wantedAgain) run<Unit>(Kind.SUBSCRIBE, ref) { it.setNotifications(ref, false) }
            }
        }
    }

    // --- Vitalità ---

    private val wakes = Channel<Unit>(Channel.CONFLATED)

    /** Inizio dell'ultima prova, o della sorveglianza; `null` se il collegamento non ha una prova. */
    @Volatile
    var probedAt: Long? = null
        private set

    /**
     * Legge [probe] ogni [intervalMs] finché il collegamento è aperto; se fallisce lo chiude con `TIMEOUT` (AND-017).
     * [now] avanza anche con la CPU sospesa, i timer no: per questo [wake] fa ricontrollare subito la scadenza (AND-025).
     */
    fun watch(probe: CharacteristicRef, intervalMs: Long, now: () -> Long, onProbe: (latenessMs: Long) -> Unit) {
        val start = now()
        probedAt = start
        val job = scope.launch {
            var due = start + intervalMs
            while (true) {
                val left = due - now()
                if (left > 0) {
                    withTimeoutOrNull(left) { wakes.receive() }
                    continue
                }
                // L'intervallo si conta dall'inizio della prova: attesa in coda e risposta non lo allungano.
                val started = now()
                due = started + intervalMs
                probedAt = started
                onProbe(-left)
                val result = read(probe)
                if (result is GattResult.Failed) end(LinkCause.TIMEOUT, result.platformStatus)
            }
        }
        lost.invokeOnCompletion { job.cancel() }
    }

    /** Una sottoscrizione è attiva: la periferica ha modo di mandare dati. */
    val isListening: Boolean get() = synchronized(lock) { listening.isNotEmpty() }

    /** Ultimo traffico ricevuto, o inizio della sorveglianza; `null` se il silenzio non si sorveglia. */
    @Volatile
    var heardAt: Long? = null
        private set

    @Volatile
    private var onTraffic: () -> Unit = {}

    /** Prova del silenzio in corso. */
    @Volatile
    private var unanswered = false

    /**
     * Chiude con `TIMEOUT` se per [limitMs] non arriva nulla: né notifiche, di qualunque caratteristica, né risposte riuscite
     * (AND-026). Senza sottoscrizioni attive, per esempio con un firmware non supportato, la periferica non ha modo di
     * mandare dati: prima di chiudere si ripete l'ultima lettura riuscita. [now] e [wake] come in [watch].
     */
    fun watchSilence(limitMs: Long, now: () -> Long, onTraffic: () -> Unit, onSilence: (silentMs: Long) -> Unit) {
        heardAt = now()
        this.onTraffic = {
            heardAt = now()
            onTraffic()
        }
        val job = scope.launch {
            while (true) {
                val silent = now() - checkNotNull(heardAt)
                if (silent < limitMs) {
                    withTimeoutOrNull(limitMs - silent) { wakes.receive() }
                    continue
                }
                val probe = synchronized(lock) { lastRead.takeIf { listening.isEmpty() } }
                if (probe != null) {
                    unanswered = true
                    val alive = read(probe) is GattResult.Ok
                    unanswered = false
                    // Durante una prova fallita possono essere arrivati dei dati.
                    if (alive || now() - checkNotNull(heardAt) < limitMs) continue
                }
                break
            }
            onSilence(now() - checkNotNull(heardAt))
            end(LinkCause.TIMEOUT)
        }
        lost.invokeOnCompletion {
            job.cancel()
            if (unanswered) onSilence(now() - checkNotNull(heardAt)) // ha chiuso il limite dell'operazione
        }
    }

    /** Il processo è sveglio: una prova scaduta parte subito, un silenzio scaduto chiude subito. */
    fun wake() {
        wakes.trySend(Unit)
    }

    // --- Coda ---

    /** L'operazione vive in [scope]: chi rinuncia prima che parta la annulla, dopo non la interrompe. */
    private suspend fun <T : Any> enqueue(
        needsServices: Boolean = true,
        block: suspend () -> GattResult<T>,
    ): GattResult<T> {
        val wanted = AtomicBoolean(true)
        val operation = scope.async(start = CoroutineStart.UNDISPATCHED) {
            queue.withLock {
                val missing = if (needsServices && wanted.get()) discovered() as? GattResult.Failed else null
                missing ?: if (wanted.get()) block() else LINK_LOST
            }
        }
        try {
            return operation.await()
        } finally {
            wanted.set(false)
        }
    }

    /** Alla prima operazione, quindi dopo che l'engine ha accettato `CONNECTED` (RFC-005 §7.2). */
    private suspend fun discovered(): GattResult<List<GattServiceInfo>> {
        synchronized(lock) {
            if (ended) return LINK_LOST
            services?.let { return GattResult.Ok(it) }
        }
        while (true) {
            synchronized(lock) { servicesStale = false }
            val result = run<List<GattServiceInfo>>(Kind.DISCOVER, null) { it.discoverServices() }
            if (result is GattResult.Failed) {
                end(LinkCause.DEVICE_ERROR, result.platformStatus)
                return result
            }
            val current = synchronized(lock) {
                if (!servicesStale) services = (result as GattResult.Ok).value
                !servicesStale
            }
            if (current) return result
        }
    }

    /** Solo dalla coda. */
    private suspend fun <T : Any> run(kind: Kind, ref: CharacteristicRef?, start: (GattClient) -> GattFailure?): GattResult<T> {
        val operation = Operation(kind, ref)
        val client = synchronized(lock) {
            if (ended) return LINK_LOST
            pending = operation
            checkNotNull(client) { "collegamento non aperto" }
        }
        val refused = try {
            start(client)
        } catch (_: SecurityException) {
            GattFailure.NOT_PERMITTED
        } catch (e: Exception) {
            // Per esempio lo stack Bluetooth caduto. Non deve arrivare a [scope], che è quello di tutto il runtime.
            end(LinkCause.TIMEOUT)
            report(RuntimeDiagnostic.GattOperationFailed(e::class.simpleName ?: "Exception"))
            GattFailure.OTHER
        }
        if (refused != null) return if (release(operation)) GattResult.Failed(refused, null) else LINK_LOST
        val result = withTimeoutOrNull(operationTimeoutMs) { operation.done.await() }
        if (result == null) {
            end(LinkCause.TIMEOUT)
            return GattResult.Failed(GattFailure.TIMEOUT, null)
        }
        @Suppress("UNCHECKED_CAST") // ogni callback completa solo operazioni del proprio tipo
        return result as GattResult<T>
    }

    private fun release(operation: Operation): Boolean = synchronized(lock) {
        (pending === operation).also { if (it) pending = null }
    }

    private fun complete(kind: Kind, ref: CharacteristicRef?, status: Int, value: Any) {
        val operation = synchronized(lock) {
            pending?.takeIf { it.kind == kind && it.ref == ref }?.also { pending = null }
        }
        if (operation != null && status == STATUS_OK) {
            if (kind == Kind.READ) synchronized(lock) { lastRead = ref }
            onTraffic()
        }
        operation?.done?.complete(
            if (status == STATUS_OK) GattResult.Ok(value) else GattResult.Failed(gattFailureOf(status), status),
        )
    }

    // --- GattEvents ---

    override fun onConnection(connected: Boolean, status: Int) {
        if (connected && status == STATUS_OK) this.connected.complete(Unit) else end(linkCauseOf(status), status)
    }

    override fun onServices(services: List<GattServiceInfo>, status: Int) = complete(Kind.DISCOVER, null, status, services)

    override fun onRead(ref: CharacteristicRef, value: ByteArray, status: Int) = complete(Kind.READ, ref, status, value)

    override fun onWrite(ref: CharacteristicRef, status: Int) = complete(Kind.WRITE, ref, status, Unit)

    override fun onSubscription(ref: CharacteristicRef, status: Int) = complete(Kind.SUBSCRIBE, ref, status, Unit)

    override fun onNotification(ref: CharacteristicRef, value: ByteArray) {
        onTraffic()
        synchronized(lock) { subscriptions[ref] }?.trySend(value)
        wake()
    }

    /** Le sottoscrizioni possono non valere più: si riparte da una connessione nuova (H-25). */
    override fun onServicesChanged() {
        val inUse = synchronized(lock) {
            servicesStale = true
            services != null
        }
        if (inUse) end(LinkCause.REQUESTED)
    }

    private companion object {
        val LINK_LOST = GattResult.Failed(GattFailure.LINK_LOST, null)

        fun <T> GattResult<T>.valueOrNull(): T? = (this as? GattResult.Ok)?.value
    }
}
