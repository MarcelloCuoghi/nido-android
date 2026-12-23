package org.opennest.nido

import org.opennest.adapters.simulator.SimulatorProfiles
import org.opennest.adapters.simulator.SimulatorVariant
import org.opennest.core.alarm.AlarmPolicyConfig
import org.opennest.core.alarm.EscalationStep
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.AlarmLevel
import org.opennest.core.api.AlertIntensity
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.StateOnConnect
import org.opennest.core.api.UpdateMode
import org.opennest.core.safety.ProfilePolicy
import org.opennest.core.safety.SafetyPolicy

/** Profilo e soglie **solo per simulazione** (RFC-003 §4.3, RFC-004 §8), mai per l'uso con un dispositivo reale. */
internal object SimulationPolicy {
    val pad: DeviceProfile =
        SimulatorProfiles.pad(SimulatorVariant("change-read", UpdateMode.ON_CHANGE, StateOnConnect.READ_AVAILABLE))

    val safety = SafetyPolicy(
        version = "simulation-1",
        recoveryGraceMs = 10_000,
        localLossEscalationMs = 60_000,
        vehicleStopToleranceMs = 30_000,
        coTravelMinMs = 60_000,
        motionMaxAgeMs = 30_000,
        byProfile = mapOf(
            pad.profileId to ProfilePolicy(
                maxObservationAgeMs = emptyMap(), // `ON_CHANGE`: nessuna età massima
                linkLossGraceMs = 3_000,
                syncTimeoutMs = 5_000,
                sessionEndConfirmMs = 2_000,
            ),
        ),
    )

    private val visual = setOf(DeliveryChannel.SYSTEM_NOTIFICATION, DeliveryChannel.IN_APP)
    private val sensory = setOf(DeliveryChannel.LOCAL_AUDIO, DeliveryChannel.VIBRATION)
    private val path = setOf(RiskFamily.ALERT_PATH_COMPROMISED)

    val alarm = AlarmPolicyConfig(
        version = "simulation-1",
        steps = listOf(
            EscalationStep("critical-0-visual", AlarmLevel.CRITICAL, null, 0, visual, AlertIntensity.NORMAL, false),
            EscalationStep("critical-0-audible", AlarmLevel.CRITICAL, null, 0, sensory, AlertIntensity.NORMAL, true),
            EscalationStep("emergency-0", AlarmLevel.EMERGENCY, null, 0, sensory, AlertIntensity.MAX, true),
            EscalationStep("warning-0", AlarmLevel.WARNING, RiskFamily.entries.toSet() - path, 0, visual, AlertIntensity.NORMAL, false),
            EscalationStep("path-0", AlarmLevel.WARNING, path, 0, visual + DeliveryChannel.VIBRATION, AlertIntensity.NORMAL, false),
        ),
        ackHoldMs = 60_000,
        emergencyAfterMs = 60_000,
        outboxRetentionMs = 3_600_000,
        localAlertRetryMs = 5_000,
    )
}
