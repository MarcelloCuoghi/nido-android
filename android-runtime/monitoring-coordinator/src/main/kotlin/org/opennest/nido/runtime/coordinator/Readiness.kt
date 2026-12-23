package org.opennest.nido.runtime.coordinator

import org.opennest.core.api.DeviceId
import org.opennest.core.api.DeviceProfile
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.api.PlatformCondition
import org.opennest.core.api.ReasonCode
import org.opennest.core.api.SafetyStatus
import org.opennest.core.api.isOperational
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.nido.runtime.recovery.DeviceRecord

/** Prontezza (RFC-005 §6). **L'ordine conta:** dal caso peggiore al migliore (§6.1). */
enum class ProtectionReadiness {
    NOT_CONFIGURED, SETUP_REQUIRED, UNAVAILABLE, DEGRADED,

    /** Tutti i controlli superati con un adattatore sotto L3: mai verde (AND-022). */
    EXPERIMENTAL_ACTIVE,
    MONITORING_READY,
    MONITORING_ACTIVE,
}

/** I blocchi di RFC-005 §6; la tabella normativa di §6.1 è in [limit] e [condition]. */
enum class RuntimeBlocker {
    BLUETOOTH_OFF,
    BLUETOOTH_PERMISSION_MISSING,

    /** Conta solo durante l'associazione. */
    LOCATION_SERVICES_OFF,
    NOTIFICATION_PERMISSION_MISSING,
    CRITICAL_CHANNEL_BLOCKED,
    SECONDARY_CHANNEL_BLOCKED,
    EXACT_ALARM_PERMISSION_MISSING,
    BACKGROUND_RESTRICTED,
    BATTERY_OPTIMIZATION_ACTIVE,
    UNUSED_APP_RESTRICTIONS_ACTIVE,
    ALERT_TEST_NOT_PASSED,
    ALARM_VOLUME_MUTED,
    PHONE_BATTERY_LOW,
    DEVICE_NOT_ASSOCIATED,
    SENSOR_STATE_STALE,
    FIRMWARE_UNSUPPORTED,
    FULL_SCREEN_INTENT_UNAVAILABLE,
    TRAVEL_CONTEXT_UNAVAILABLE,
    APP_PROCESS_NOT_RUNNING_UNOBSERVABLE,
}

data class RuntimeHealthSnapshot(
    /** Caso peggiore tra i dispositivi abilitati. */
    val readiness: ProtectionReadiness,
    val deviceReadiness: Map<DeviceId, ProtectionReadiness>,
    val blockers: Set<RuntimeBlocker>,
    val monitoredDeviceIds: Set<DeviceId>,
    val lastSensorObservationAt: MonotonicInstant?,
    val lastRecoveryAt: MonotonicInstant?,
)

private const val TARGET_WITH_AUDIO_HARDENING = 37

/** Prontezza massima con il blocco attivo; `null` = informativo. [targetSdk] conta solo per l'allarme esatto (§9.3). */
internal fun RuntimeBlocker.limit(targetSdk: Int): ProtectionReadiness? = when (this) {
    RuntimeBlocker.BLUETOOTH_OFF,
    RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING,
    RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING,
    RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED,
    RuntimeBlocker.BACKGROUND_RESTRICTED,
    RuntimeBlocker.FIRMWARE_UNSUPPORTED,
    -> ProtectionReadiness.UNAVAILABLE

    RuntimeBlocker.LOCATION_SERVICES_OFF, RuntimeBlocker.DEVICE_NOT_ASSOCIATED -> ProtectionReadiness.SETUP_REQUIRED

    RuntimeBlocker.SECONDARY_CHANNEL_BLOCKED,
    RuntimeBlocker.BATTERY_OPTIMIZATION_ACTIVE,
    RuntimeBlocker.UNUSED_APP_RESTRICTIONS_ACTIVE,
    RuntimeBlocker.ALERT_TEST_NOT_PASSED,
    RuntimeBlocker.ALARM_VOLUME_MUTED,
    RuntimeBlocker.PHONE_BATTERY_LOW,
    RuntimeBlocker.SENSOR_STATE_STALE,
    -> ProtectionReadiness.DEGRADED

    RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING ->
        if (targetSdk >= TARGET_WITH_AUDIO_HARDENING) ProtectionReadiness.UNAVAILABLE else ProtectionReadiness.DEGRADED

    RuntimeBlocker.FULL_SCREEN_INTENT_UNAVAILABLE,
    RuntimeBlocker.TRAVEL_CONTEXT_UNAVAILABLE,
    RuntimeBlocker.APP_PROCESS_NOT_RUNNING_UNOBSERVABLE,
    -> null
}

/** Condizione comunicata al Core (§6.1, RFC-002 §6). */
internal fun RuntimeBlocker.condition(targetSdk: Int): PlatformCondition? = when (this) {
    RuntimeBlocker.BLUETOOTH_OFF -> PlatformCondition.RADIO_OFF
    RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING -> PlatformCondition.TRANSPORT_PERMISSION_MISSING
    RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING -> PlatformCondition.ALERT_PERMISSION_MISSING
    RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED -> PlatformCondition.ALERT_CHANNEL_BLOCKED
    RuntimeBlocker.BACKGROUND_RESTRICTED -> PlatformCondition.BACKGROUND_EXECUTION_RESTRICTED
    RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING ->
        PlatformCondition.ALERT_CHANNEL_BLOCKED.takeIf { targetSdk >= TARGET_WITH_AUDIO_HARDENING }
    else -> null
}

/** Insieme completo delle condizioni, mai una differenza. */
internal fun conditionsOf(blockers: Set<RuntimeBlocker>, targetSdk: Int): Set<PlatformCondition> =
    blockers.mapNotNullTo(mutableSetOf()) { it.condition(targetSdk) }

/** Che cosa il runtime sa della propria configurazione. */
internal enum class ConfigStatus {
    /** Non ancora letta, o lettura fallita: i dispositivi potrebbero esistere. */
    NOT_LOADED,
    LOADED,

    /** Persa: serve una nuova configurazione da parte dell'utente. */
    LOST,
}

internal data class RuntimeState(
    val config: ConfigStatus = ConfigStatus.NOT_LOADED,
    val devices: Map<DeviceId, DeviceRecord> = emptyMap(),
    val lastSensorObservationAt: MonotonicInstant? = null,
    val lastRecoveryAt: MonotonicInstant? = null,
)

private val STALE_REASONS = setOf(ReasonCode.OBSERVATION_STALE, ReasonCode.SENSOR_STATE_UNKNOWN)

/** Con questi motivi il Core non apre sessioni: il dispositivo non è monitorato, qualunque cosa dica la configurazione. */
private val NOT_MONITORED_REASONS = setOf(ReasonCode.MONITORING_DISABLED, ReasonCode.PROFILE_RESEARCH_ONLY)

/** Blocchi del solo dispositivo (§6.1, «per dispositivo»). */
internal fun deviceBlockers(record: DeviceRecord, profile: DeviceProfile?, engine: EngineSnapshot): Set<RuntimeBlocker> = buildSet {
    // Senza conferma, o con un profilo che l'app non ha più, il dispositivo va configurato di nuovo (AND-024).
    if (!record.associationConfirmed || profile == null) add(RuntimeBlocker.DEVICE_NOT_ASSOCIATED)
    else if (!record.firmwareSupported) add(RuntimeBlocker.FIRMWARE_UNSUPPORTED)
    val reasons = engine.assessments[record.deviceId]?.reasons.orEmpty()
    if (record.deviceId in engine.sessions && reasons.any { it in STALE_REASONS }) add(RuntimeBlocker.SENSOR_STATE_STALE)
}

/**
 * Limiti che non hanno un [RuntimeBlocker]: lo stato dell'engine. Un engine fermo o che non valuta il dispositivo non è
 * mai pronto, e in sessione solo una valutazione `MONITORING` lo è.
 */
private fun engineLimit(record: DeviceRecord, engine: EngineSnapshot): ProtectionReadiness? {
    val assessment = engine.assessments[record.deviceId]
    val inSession = record.deviceId in engine.sessions
    return when {
        engine.phase != EnginePhase.RUNNING || assessment == null -> ProtectionReadiness.UNAVAILABLE
        assessment.reasons.any { it in NOT_MONITORED_REASONS } -> ProtectionReadiness.UNAVAILABLE
        engine.persistenceDegraded || engine.stateLost -> ProtectionReadiness.DEGRADED
        inSession && assessment.status != SafetyStatus.MONITORING -> ProtectionReadiness.DEGRADED
        else -> null
    }
}

private fun deviceReadiness(
    record: DeviceRecord,
    profile: DeviceProfile?,
    engine: EngineSnapshot,
    blockers: Set<RuntimeBlocker>,
    targetSdk: Int,
): ProtectionReadiness {
    val limits = blockers.mapNotNull { it.limit(targetSdk) }
    // Associato ma non abilitato: manca un passo dell'utente, e non è mai «pronto».
    if (!record.monitoringEnabled) return (limits + ProtectionReadiness.SETUP_REQUIRED).min()
    (limits + listOfNotNull(engineLimit(record, engine))).minOrNull()?.let { return it }
    return when {
        profile?.maturity?.isOperational() != true -> ProtectionReadiness.EXPERIMENTAL_ACTIVE
        record.deviceId in engine.sessions -> ProtectionReadiness.MONITORING_ACTIVE
        else -> ProtectionReadiness.MONITORING_READY
    }
}

internal fun healthOf(
    state: RuntimeState,
    engine: EngineSnapshot,
    platform: Set<RuntimeBlocker>,
    targetSdk: Int,
    profileOf: (DeviceRecord) -> DeviceProfile?,
): RuntimeHealthSnapshot {
    val own = state.devices.mapValues { (_, d) -> deviceBlockers(d, profileOf(d), engine) }
    val perDevice = state.devices.mapValues { (id, d) ->
        deviceReadiness(d, profileOf(d), engine, platform + own.getValue(id), targetSdk)
    }
    val enabled = state.devices.values.filter { it.monitoringEnabled }.map { it.deviceId }.toSet()
    val readiness = when {
        state.config == ConfigStatus.NOT_LOADED -> ProtectionReadiness.UNAVAILABLE
        enabled.isNotEmpty() -> enabled.minOf(perDevice::getValue)
        state.config == ConfigStatus.LOST || state.devices.isNotEmpty() -> ProtectionReadiness.SETUP_REQUIRED
        else -> ProtectionReadiness.NOT_CONFIGURED
    }
    return RuntimeHealthSnapshot(
        readiness = readiness,
        deviceReadiness = perDevice,
        blockers = platform + own.values.flatten(),
        monitoredDeviceIds = enabled,
        lastSensorObservationAt = state.lastSensorObservationAt,
        lastRecoveryAt = state.lastRecoveryAt,
    )
}
