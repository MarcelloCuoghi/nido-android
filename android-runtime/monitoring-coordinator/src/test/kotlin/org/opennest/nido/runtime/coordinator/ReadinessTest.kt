package org.opennest.nido.runtime.coordinator

import org.junit.Assert.assertEquals
import org.junit.Test
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeviceId
import org.opennest.core.api.LocalAlarmView
import org.opennest.core.api.MaturityLevel
import org.opennest.core.api.MonitoringClass
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.api.PlatformCondition
import org.opennest.core.api.ReasonCode
import org.opennest.core.api.SafetyAssessment
import org.opennest.core.api.SafetyStatus
import org.opennest.core.api.SessionId
import org.opennest.core.api.SessionOrigin
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.core.safety.MonitoringSession
import org.opennest.nido.runtime.coordinator.ProtectionReadiness.DEGRADED
import org.opennest.nido.runtime.coordinator.ProtectionReadiness.EXPERIMENTAL_ACTIVE
import org.opennest.nido.runtime.coordinator.ProtectionReadiness.MONITORING_ACTIVE
import org.opennest.nido.runtime.coordinator.ProtectionReadiness.MONITORING_READY
import org.opennest.nido.runtime.coordinator.ProtectionReadiness.SETUP_REQUIRED
import org.opennest.nido.runtime.coordinator.ProtectionReadiness.UNAVAILABLE
import org.opennest.nido.runtime.recovery.DeviceRecord
import org.opennest.testfixtures.Synthetic

/** Tabella normativa di RFC-005 §6.1. */
class ReadinessTest {
    private val a = DeviceId("a")
    private val b = DeviceId("b")
    private val now = MonotonicInstant(BootSessionId("boot"), 0)
    private val validated = Synthetic.padProfile.copy(maturity = MaturityLevel.L3_SYSTEM_VALIDATED)

    private fun record(id: DeviceId, enabled: Boolean = true, confirmed: Boolean = true) =
        DeviceRecord(id, validated.profileId, enabled, confirmed, firmwareSupported = true)

    private fun engine(
        status: SafetyStatus = SafetyStatus.NOT_MONITORING,
        reason: ReasonCode = ReasonCode.NO_ACTIVE_SESSION,
        inSession: Set<DeviceId> = emptySet(),
    ) = EngineSnapshot.STARTING.copy(
        phase = EnginePhase.RUNNING,
        assessments = listOf(a, b).associateWith {
            SafetyAssessment(
                it, 1, status, reason, setOf(reason), LocalAlarmView.NOT_CURRENT, null, false, emptySet(), null,
                MonitoringClass.OCCUPANCY, validated.maturity, now,
            )
        },
        sessions = inSession.associateWith { MonitoringSession(SessionId("${it.value}:s1"), SessionOrigin.EVIDENCE, now, null, null) },
    )

    private fun health(
        engine: EngineSnapshot = engine(),
        platform: Set<RuntimeBlocker> = emptySet(),
        devices: List<DeviceRecord> = listOf(record(a)),
        maturity: MaturityLevel = MaturityLevel.L3_SYSTEM_VALIDATED,
        targetSdk: Int = 36,
    ) = healthOf(
        RuntimeState(ConfigStatus.LOADED, devices.associateBy { it.deviceId }), engine, platform, targetSdk,
    ) { validated.copy(maturity = maturity) }

    @Test
    fun `every phone blocker has its limit`() {
        val expected = RuntimeBlocker.entries.associateWith {
            when (it) {
                RuntimeBlocker.LOCATION_SERVICES_OFF, RuntimeBlocker.DEVICE_NOT_ASSOCIATED -> SETUP_REQUIRED
                RuntimeBlocker.BLUETOOTH_OFF, RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING,
                RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING, RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED,
                RuntimeBlocker.BACKGROUND_RESTRICTED, RuntimeBlocker.FIRMWARE_UNSUPPORTED,
                -> UNAVAILABLE
                RuntimeBlocker.FULL_SCREEN_INTENT_UNAVAILABLE, RuntimeBlocker.TRAVEL_CONTEXT_UNAVAILABLE,
                RuntimeBlocker.APP_PROCESS_NOT_RUNNING_UNOBSERVABLE,
                -> MONITORING_READY
                else -> DEGRADED
            }
        }
        assertEquals(expected, RuntimeBlocker.entries.associateWith { health(platform = setOf(it)).readiness })
    }

    @Test
    fun `the exact alarm permission depends on the target`() {
        val missing = setOf(RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING)
        assertEquals(DEGRADED, health(platform = missing, targetSdk = 36).readiness)
        assertEquals(UNAVAILABLE, health(platform = missing, targetSdk = 37).readiness)
        assertEquals(emptySet<PlatformCondition>(), conditionsOf(missing, 36))
        assertEquals(setOf(PlatformCondition.ALERT_CHANNEL_BLOCKED), conditionsOf(missing, 37))
    }

    @Test
    fun `every condition known to the core has a source`() {
        assertEquals(PlatformCondition.entries.toSet(), conditionsOf(RuntimeBlocker.entries.toSet(), 36))
    }

    @Test
    fun `AND-022 only a validated adapter can be ready or active`() {
        val session = engine(SafetyStatus.MONITORING, ReasonCode.OCCUPANCY_OBSERVED, setOf(a))
        for (maturity in MaturityLevel.entries) {
            val validated = maturity == MaturityLevel.L3_SYSTEM_VALIDATED || maturity == MaturityLevel.L4_RELEASE_APPROVED
            assertEquals(if (validated) MONITORING_READY else EXPERIMENTAL_ACTIVE, health(maturity = maturity).readiness)
            assertEquals(if (validated) MONITORING_ACTIVE else EXPERIMENTAL_ACTIVE, health(session, maturity = maturity).readiness)
        }
    }

    @Test
    fun `the engine must be evaluating the device`() {
        assertEquals(UNAVAILABLE, health(EngineSnapshot.STARTING).readiness)
        assertEquals(UNAVAILABLE, health(engine().copy(phase = EnginePhase.CLOSED)).readiness)
        assertEquals(UNAVAILABLE, health(engine().copy(assessments = emptyMap())).readiness)
        assertEquals(UNAVAILABLE, health(engine(reason = ReasonCode.PROFILE_RESEARCH_ONLY)).readiness)
        assertEquals(DEGRADED, health(engine().copy(persistenceDegraded = true)).readiness)
        assertEquals(DEGRADED, health(engine().copy(stateLost = true)).readiness)
        assertEquals(DEGRADED, health(engine(SafetyStatus.DANGER, ReasonCode.LINK_LOST_WITH_POSITIVE_HISTORY, setOf(a))).readiness)
    }

    @Test
    fun `the aggregate is the worst enabled device`() {
        val session = engine(SafetyStatus.MONITORING, ReasonCode.OCCUPANCY_OBSERVED, setOf(a))
        assertEquals(MONITORING_READY, health(session, devices = listOf(record(a), record(b))).readiness)
        val unconfirmed = record(b, enabled = false, confirmed = false)
        val mixed = health(session, devices = listOf(record(a), unconfirmed))
        assertEquals(MONITORING_ACTIVE, mixed.readiness)
        assertEquals(SETUP_REQUIRED, mixed.deviceReadiness[b])
        assertEquals(SETUP_REQUIRED, health(devices = listOf(record(a, enabled = false))).readiness)
    }
}
