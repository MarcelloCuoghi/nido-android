package org.opennest.nido.runtime.service

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeadlineUrgency
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.api.elapsedSince
import org.opennest.core.engine.AlertDelivery
import org.opennest.core.engine.DeadlineScheduler
import org.opennest.core.engine.DeliveryUpdate
import org.opennest.core.engine.MonotonicClock
import org.opennest.core.engine.WallClock

/** Avanza anche con il telefono in sospensione (RFC-005 §8.1). */
class AndroidMonotonicClock(private val boot: BootSessionId) : MonotonicClock {
    override fun now(): MonotonicInstant = MonotonicInstant(boot, SystemClock.elapsedRealtime())
}

object AndroidWallClock : WallClock {
    override fun nowMs(): Long = System.currentTimeMillis()
}

/**
 * Scadenze con un timer del processo, solo per M1: **si ferma con la CPU in sospensione**, quindi a schermo spento una
 * scadenza può arrivare molto tardi (H-20). `WakeDeadlineScheduler`, con wake lock e allarmi esatti, arriva in M4 (§8.1).
 */
class ProcessDeadlineScheduler(private val scope: CoroutineScope, private val clock: MonotonicClock) : DeadlineScheduler {
    private var pending: Job? = null

    @Synchronized
    override fun scheduleAt(at: MonotonicInstant, urgency: DeadlineUrgency, onDeadline: () -> Unit) {
        pending?.cancel()
        pending = scope.launch {
            while (true) {
                val remaining = at.elapsedSince(clock.now()) ?: 0L // boot diverso: scaduta (RFC-003 §2)
                if (remaining <= 0L) break
                delay(remaining)
            }
            onDeadline()
        }
    }

    @Synchronized
    override fun cancel() {
        pending?.cancel()
        pending = null
    }
}

/**
 * Nessuna consegna prima di M4: ogni richiesta è `BLOCKED`, mai accettata per finta. Il Core dichiara così il percorso
 * d'avviso compromesso (AND-007).
 */
object MissingAlertDelivery : AlertDelivery {
    override val updates: Flow<DeliveryUpdate> = MutableSharedFlow()

    override suspend fun execute(intent: AlarmIntent): DeliveryOutcome =
        DeliveryOutcome(DeliveryStatus.BLOCKED, "delivery-not-implemented")
}
