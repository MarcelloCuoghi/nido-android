package org.opennest.nido.runtime.recovery

import android.app.ApplicationExitInfo
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.api.RecoveryGap
import org.opennest.core.api.TerminationCause
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36])
class ProcessStartTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val old = RunRecord(bootCount = 7, bootId = "b7", pid = 100, appUpdatedAt = 1)
    private val now = old.copy(pid = 200)

    private fun termination(
        current: RunRecord = now,
        exits: List<ExitRecord> = emptyList(),
        forceStopped: Boolean? = null,
        last: LastRun = LastRun.Known(old),
    ) = previousTermination(last, current, exits, forceStopped)

    private fun causeOf(reason: Int) = termination(exits = listOf(ExitRecord(100, reason)))!!.cause

    private fun setBootCount(value: Int) = Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, value)

    @Test
    fun `the boot identity is stable within a boot and changes with it`() {
        setBootCount(7)
        val history = ProcessHistory(context)
        val first = history.begin()
        assertNull(first.previous)
        val second = history.begin()
        assertEquals(first.boot, second.boot)
        assertEquals(TerminationCause.UNKNOWN, second.previous?.cause)

        setBootCount(8)
        val afterReboot = history.begin()
        assertNotEquals(first.boot, afterReboot.boot)
        assertEquals(RecoveryGap(TerminationCause.DEVICE_REBOOT, null), afterReboot.previous)
    }

    @Test
    fun `without BOOT_COUNT every process has a new identity`() {
        setBootCount(-1)
        val history = ProcessHistory(context)
        assertNotEquals(history.begin().boot, history.begin().boot)
    }

    @Test
    fun `an unreadable record gives a new identity and is not a first run`() {
        setBootCount(7)
        val history = ProcessHistory(context)
        val first = history.begin()
        File(context.noBackupFilesDir, "last-run").writeText("7\n")
        val second = history.begin()
        assertNotEquals(first.boot, second.boot)
        assertEquals(TerminationCause.UNKNOWN, second.previous?.cause)
    }

    @Test
    fun `exit reasons follow the table of RFC-005 par 10`() {
        val expected = mapOf(
            ApplicationExitInfo.REASON_USER_REQUESTED to TerminationCause.USER_REQUESTED,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE to TerminationCause.PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_CRASH to TerminationCause.CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE to TerminationCause.CRASH,
            ApplicationExitInfo.REASON_ANR to TerminationCause.ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY to TerminationCause.LOW_MEMORY,
            ApplicationExitInfo.REASON_SIGNALED to TerminationCause.SYSTEM_KILLED,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to TerminationCause.SYSTEM_KILLED,
            ApplicationExitInfo.REASON_UNKNOWN to TerminationCause.UNKNOWN,
        )
        assertEquals(expected, expected.mapValues { causeOf(it.key) })
    }

    @Test
    fun `reboot and update prevail, and only the exit of the previous process counts`() {
        val crash = listOf(ExitRecord(100, ApplicationExitInfo.REASON_CRASH))
        assertEquals(TerminationCause.DEVICE_REBOOT, termination(now.copy(bootCount = 8), crash)?.cause)
        assertEquals(TerminationCause.APP_UPDATED, termination(now.copy(appUpdatedAt = 2), crash)?.cause)
        assertEquals(TerminationCause.UNKNOWN, termination(exits = listOf(ExitRecord(99, ApplicationExitInfo.REASON_CRASH)))?.cause)
        assertNull(termination(last = LastRun.None))
    }

    @Test
    fun `a forced stop is told apart where Android allows it`() {
        val exits = listOf(ExitRecord(100, ApplicationExitInfo.REASON_USER_REQUESTED))
        assertEquals("USER_REQUESTED;forceStopped=true", termination(exits = exits, forceStopped = true)?.detail)
        assertEquals("USER_REQUESTED", termination(exits = exits)?.detail)
    }
}
