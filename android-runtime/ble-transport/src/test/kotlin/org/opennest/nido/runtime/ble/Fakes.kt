package org.opennest.nido.runtime.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.opennest.adapters.simulator.SimulatedDevice
import org.opennest.core.api.CharacteristicRef
import org.opennest.core.api.DeviceId
import org.opennest.core.api.GattFailure
import org.opennest.core.api.GattLink
import org.opennest.core.api.GattResult
import org.opennest.core.api.GattServiceInfo
import org.opennest.core.api.WriteMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

val REF = CharacteristicRef("service", "a")
val OTHER_REF = CharacteristicRef("service", "b")

/** Radio che non risponde mai da sola: ogni callback lo invia il test. */
class ManualClient(val autoConnect: Boolean, val events: GattEvents) : GattClient {
    val started = CopyOnWriteArrayList<String>()

    @Volatile
    var refuse: GattFailure? = null

    @Volatile
    var closed = 0

    private fun start(name: String): GattFailure? {
        if (refuse == null) started += name
        return refuse
    }

    override fun discoverServices() = start("discover")
    override fun read(ref: CharacteristicRef) = start("read ${ref.characteristicUuid}")
    override fun write(ref: CharacteristicRef, value: ByteArray, mode: WriteMode) = start("write ${ref.characteristicUuid}")
    override fun setNotifications(ref: CharacteristicRef, enabled: Boolean) = start("notify ${ref.characteristicUuid} $enabled")
    override fun close() {
        closed++
    }

    fun found() = events.onServices(listOf(GattServiceInfo("service", listOf("a", "b"))), STATUS_OK)
}

class ManualDriver : GattDriver {
    val clients = CopyOnWriteArrayList<ManualClient>()
    var onOpen: (ManualClient) -> Unit = {}

    override fun open(deviceId: DeviceId, autoConnect: Boolean, events: GattEvents) =
        ManualClient(autoConnect, events).also {
            clients += it
            onOpen(it)
        }
}

/** Radio che risponde con callback, come Android, a partire da un [SimulatedDevice]. */
class SimulatedRadio(private val scope: CoroutineScope) : GattDriver {
    private class Peer(val device: SimulatedDevice) {
        val inRange = MutableStateFlow(true)

        @Volatile
        var current: Client? = null
    }

    private val peers = ConcurrentHashMap<DeviceId, Peer>()
    val attempts = CopyOnWriteArrayList<Boolean>()
    val subscriptions = AtomicInteger()

    /** Periferica bloccata: collegamento aperto, nessuna risposta e nessuna notifica (AND-T31 c). */
    @Volatile
    var frozen = false

    /** La periferica risponde ma non manda più notifiche (AND-T49 d). */
    @Volatile
    var muted = false

    fun place(id: DeviceId, device: SimulatedDevice) {
        peers[id] = Peer(device)
    }

    fun setInRange(id: DeviceId, inRange: Boolean) {
        val peer = peers.getValue(id)
        peer.inRange.value = inRange
        if (!inRange) peer.current?.drop(0x08)
    }

    override fun open(deviceId: DeviceId, autoConnect: Boolean, events: GattEvents): GattClient {
        attempts += autoConnect
        return Client(peers.getValue(deviceId), events)
    }

    private inner class Client(private val peer: Peer, private val events: GattEvents) : GattClient {
        private val job = Job(scope.coroutineContext[Job])
        private val collectors = ConcurrentHashMap<CharacteristicRef, Job>()

        @Volatile
        private var link: GattLink? = null

        init {
            launch {
                peer.inRange.first { it }
                link = peer.device.connect()
                peer.current = this@Client
                events.onConnection(true, STATUS_OK)
            }
        }

        private fun launch(block: suspend () -> Unit) = (scope + job).launch { block() }

        fun drop(status: Int) {
            peer.device.dropLink()
            events.onConnection(false, status)
        }

        private fun answer(block: suspend (GattLink) -> Unit): GattFailure? {
            if (!frozen) launch { block(checkNotNull(link)) }
            return null
        }

        private fun statusOf(result: GattResult<*>) = if (result is GattResult.Ok) STATUS_OK else 0x85

        override fun discoverServices() = answer { events.onServices(it.services(), STATUS_OK) }

        override fun read(ref: CharacteristicRef) = answer {
            val result = it.read(ref)
            events.onRead(ref, (result as? GattResult.Ok)?.value ?: ByteArray(0), statusOf(result))
        }

        override fun write(ref: CharacteristicRef, value: ByteArray, mode: WriteMode) =
            answer { events.onWrite(ref, statusOf(it.write(ref, value, mode))) }

        override fun setNotifications(ref: CharacteristicRef, enabled: Boolean) = answer { link ->
            collectors.remove(ref)?.cancel()
            if (enabled) {
                subscriptions.incrementAndGet()
                collectors[ref] = launch {
                    link.notifications(ref).collect { if (!frozen && !muted) events.onNotification(ref, it) }
                }
            }
            events.onSubscription(ref, STATUS_OK)
        }

        override fun close() {
            job.cancel()
            if (peer.current === this) peer.device.dropLink()
        }
    }
}
