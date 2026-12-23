package org.opennest.nido.runtime.recovery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.DeviceId
import org.opennest.core.api.LinkCause
import org.opennest.core.api.LinkState
import org.opennest.core.api.LoadState
import org.opennest.core.api.RecoveryGap
import org.opennest.core.api.TerminationCause
import org.opennest.core.engine.AuditIdentity
import org.opennest.core.engine.EngineInput
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.engine.OpenNestEngine
import org.opennest.testfixtures.FixedWallClock
import org.opennest.testfixtures.RecordingDelivery
import org.opennest.testfixtures.Synthetic
import org.opennest.testfixtures.VirtualClock
import org.opennest.testfixtures.VirtualScheduler
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** L'engine vero sopra [RoomStateStore], attraverso la morte del processo. Nomi brevi: vedi [RoomStateStoreTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EngineRestartTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val device = DeviceId("dev1")
    private val clock = VirtualClock()

    private inner class Run(id: String) {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val store = RoomStateStore(context)
        val scheduler = VirtualScheduler(clock)
        val delivery = RecordingDelivery()
        val engine = OpenNestEngine(
            scope, clock, FixedWallClock(), scheduler, store, delivery,
            Synthetic.safetyPolicy, Synthetic.alarmPolicy, AuditIdentity(id, "test"),
        )

        suspend fun until(condition: (EngineSnapshot) -> Boolean): EngineSnapshot =
            withTimeout(10_000) { engine.snapshot.first(condition) }

        /** Senza `close()` dell'engine: solo i file restano. */
        suspend fun kill() {
            scope.cancel()
            store.close()
        }
    }

    private suspend fun Run.openCritical() {
        engine.start(null)
        engine.submit(Synthetic.configure(device))
        engine.submit(EngineInput.ConfigurationCompleted)
        engine.submit(Synthetic.link(device, LinkState.CONNECTED, 1))
        engine.submit(Synthetic.load(device, LoadState.LOAD_DETECTED, 1))
        until { it.sessions.isNotEmpty() }
        clock.setMs(1_000)
        engine.submit(Synthetic.link(device, LinkState.DISCONNECTED, 1, LinkCause.TIMEOUT))
        withTimeout(10_000) { while (!hasCritical()) { clock.advance(1_000); scheduler.fireIfDue(); delay(20) } }
    }

    private fun Run.hasCritical() = engine.snapshot.value.openIncidents.any { it.family == RiskFamily.POSSIBLE_SEPARATION }

    @Test
    fun `ENG-T02 a critical incident survives a crash`() = runBlocking {
        val first = Run("p1")
        first.openCritical()
        first.kill()

        clock.advance(500)
        val second = Run("p2")
        second.engine.start(RecoveryGap(TerminationCause.CRASH, "CRASH"))
        assertTrue(second.engine.snapshot.value.toString(), second.hasCritical())
        assertFalse(second.engine.snapshot.value.stateLost)
        withTimeout(10_000) { while (second.delivery.executed.none { it.continuous }) delay(20) }
        second.kill()
    }

    @Test
    fun `H-30 a corrupted database opens a presumed session`() = runBlocking {
        val first = Run("p1")
        first.openCritical()
        first.kill()
        File(context.noBackupFilesDir, "engine-state/state.db").writeBytes(ByteArray(8_192) { 0x5A })

        val second = Run("p2")
        second.engine.start(RecoveryGap(TerminationCause.UNKNOWN, null))
        assertTrue(second.engine.snapshot.value.stateLost)
        second.engine.submit(Synthetic.configure(device))
        assertEquals(setOf(device), second.until { it.sessions.isNotEmpty() }.sessions.keys)
        second.kill()
    }
}
