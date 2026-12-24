package org.opennest.nido.runtime.delivery

import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.AlarmLevel
import org.opennest.core.api.IncidentId
import org.opennest.core.api.IntentKind
import org.opennest.core.api.MonitoringClass
import org.opennest.core.api.ReasonCode

/** Incidente finto del test d'avviso (RFC-005 §9.5): il Core non lo conosce e non può crearne uno con questo nome. */
val ALERT_TEST_INCIDENT: IncidentId = IncidentId("nido-alert-test")

internal data class AlertText(val title: Int, val body: Int)

/** Il monitoraggio non funziona come dovrebbe: una batteria scarica, che il Core aggiunge a ogni motivo, non deve nasconderlo. */
private val DEGRADING = setOf(
    ReasonCode.SENSOR_STATE_UNKNOWN, ReasonCode.OBSERVATION_STALE, ReasonCode.DEVICE_FAULT,
    ReasonCode.NEGATIVE_EVIDENCE_UNVERIFIED, ReasonCode.FIRMWARE_UNSUPPORTED, ReasonCode.PROFILE_RESEARCH_ONLY,
)

private val SEPARATION = setOf(ReasonCode.LINK_LOST_WITH_POSITIVE_HISTORY, ReasonCode.SEPARATION_CONFIRMED)

/** Testi per motivo e per classe (RFC-004 §4, §11). Senza classe nota si resta neutri: la clip non prova la presenza. */
internal fun textOf(intent: AlarmIntent, monitoringClass: MonitoringClass?): AlertText {
    fun byClass(pad: Int, clip: Int, other: Int) = when (monitoringClass) {
        MonitoringClass.OCCUPANCY -> pad
        MonitoringClass.RESTRAINT -> clip
        MonitoringClass.RESEARCH_ONLY, null -> other
    }
    val reasons = intent.reasons
    return when {
        intent.incidentId == ALERT_TEST_INCIDENT -> AlertText(R.string.nido_alert_title_test, R.string.nido_alert_test)
        intent.kind == IntentKind.SESSION_CONFIRMATION -> AlertText(
            R.string.nido_alert_title_session,
            byClass(R.string.nido_alert_session_pad, R.string.nido_alert_session_clip, R.string.nido_alert_session),
        )
        intent.deviceId == null -> AlertText(R.string.nido_alert_title_path, R.string.nido_alert_path)
        intent.level.isCritical -> AlertText(
            R.string.nido_alert_title_critical,
            when {
                reasons.any { it in SEPARATION } ->
                    byClass(R.string.nido_alert_lost_pad, R.string.nido_alert_lost_clip, R.string.nido_alert_lost)
                ReasonCode.HARDWARE_ALARM in reasons -> R.string.nido_alert_hardware
                else -> R.string.nido_alert_pending // il motivo è cessato, l'incidente no
            },
        )
        else -> AlertText(
            R.string.nido_alert_title_warning,
            when {
                ReasonCode.LINK_LOST_IN_TRANSIT in reasons ->
                    byClass(R.string.nido_alert_transit_pad, R.string.nido_alert_transit_clip, R.string.nido_alert_degraded)
                ReasonCode.RADIO_OFF in reasons -> R.string.nido_alert_radio_off
                ReasonCode.PERMISSION_MISSING in reasons -> R.string.nido_alert_permission
                ReasonCode.BATTERY_LOW in reasons ->
                    if (reasons.any { it in DEGRADING }) R.string.nido_alert_degraded_battery else R.string.nido_alert_battery
                else -> R.string.nido_alert_degraded
            },
        )
    }
}

internal val AlarmLevel.isCritical: Boolean get() = this == AlarmLevel.CRITICAL || this == AlarmLevel.EMERGENCY
