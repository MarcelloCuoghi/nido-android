package org.opennest.nido.runtime.recovery

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36])
class AlertTestRecordTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun passed() = AlertTestRecord(context).passed

    @Test
    fun `only a passed test survives the process`() {
        assertFalse(passed())
        val record = AlertTestRecord(context)
        record.save(true)
        assertTrue(record.passed)
        assertTrue(passed())
        record.save(false)
        assertFalse(record.passed)
        assertFalse(passed())
    }

    /** La scrittura fallisce, per esempio a memoria piena. */
    @Test
    fun `an old pass never comes back`() {
        val record = AlertTestRecord(context)
        record.save(true)
        File(context.noBackupFilesDir, "alert-test.tmp").mkdirs()
        record.save(false)
        assertFalse(passed())
    }

    @Test
    fun `the pending alarm survives the process`() {
        val record = AlertTestRecord(context)
        assertNull(record.dueAt)
        record.saveDueAt(30_000)
        assertEquals(30_000L, AlertTestRecord(context).dueAt)
        record.saveDueAt(null)
        assertNull(AlertTestRecord(context).dueAt)
    }

    @Test
    fun `AND-T21 an update of Android, of the app or of the target voids it`() {
        AlertTestRecord(context).save(true)
        val android = Build.FINGERPRINT
        ReflectionHelpers.setStaticField(Build::class.java, "FINGERPRINT", "other")
        assertFalse(passed())
        ReflectionHelpers.setStaticField(Build::class.java, "FINGERPRINT", android)
        assertTrue(passed())

        val target = context.applicationInfo.targetSdkVersion
        context.applicationInfo.targetSdkVersion = target + 1
        assertFalse(passed())
        context.applicationInfo.targetSdkVersion = target
        assertTrue(passed())

        shadowOf(context.packageManager).getInternalMutablePackageInfo(context.packageName).lastUpdateTime += 1
        assertFalse(passed())
    }
}
