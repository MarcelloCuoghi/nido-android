package org.opennest.nido.runtime.service

import android.os.SystemClock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.engine.AlertDelivery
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
 * Nessuna consegna prima di M4: ogni richiesta è `BLOCKED`, mai accettata per finta. Il Core dichiara così il percorso
 * d'avviso compromesso (AND-007).
 */
object MissingAlertDelivery : AlertDelivery {
    override val updates: Flow<DeliveryUpdate> = MutableSharedFlow()

    override suspend fun execute(intent: AlarmIntent): DeliveryOutcome =
        DeliveryOutcome(DeliveryStatus.BLOCKED, "delivery-not-implemented")
}
