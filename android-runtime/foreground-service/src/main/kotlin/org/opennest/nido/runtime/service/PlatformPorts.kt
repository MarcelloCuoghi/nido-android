package org.opennest.nido.runtime.service

import android.os.SystemClock
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.engine.MonotonicClock
import org.opennest.core.engine.WallClock

/** Avanza anche con il telefono in sospensione (RFC-005 §8.1). */
class AndroidMonotonicClock(private val boot: BootSessionId) : MonotonicClock {
    override fun now(): MonotonicInstant = MonotonicInstant(boot, SystemClock.elapsedRealtime())
}

object AndroidWallClock : WallClock {
    override fun nowMs(): Long = System.currentTimeMillis()
}
