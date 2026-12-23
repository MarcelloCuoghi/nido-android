package org.opennest.nido

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.DeviceId
import org.opennest.core.api.ReasonCode
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot

internal class NidoActions(
    val askPermissions: () -> Unit = {},
    val associate: () -> Unit = {},
    val enable: (DeviceId) -> Unit = {},
    val disable: (DeviceId, reviewed: Boolean) -> Unit = { _, _ -> },
    val setLoad: (DeviceId, Boolean) -> Unit = { _, _ -> },
    val setInRange: (DeviceId, Boolean) -> Unit = { _, _ -> },
)

private val PERMISSION_BLOCKERS =
    setOf(RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING, RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING)

/** Rischio, sensore e stato del monitoraggio restano separati, con il rischio in alto (RFC-005 §6.1, §12). Nessun verde. */
@Composable
internal fun NidoScreen(
    health: RuntimeHealthSnapshot,
    engine: EngineSnapshot,
    confirmed: Set<DeviceId>,
    notice: Notice?,
    actions: NidoActions,
) = MaterialTheme {
    Surface {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Fuori dallo scorrimento: sempre visibile (RFC-005 §12).
            Text(stringResource(R.string.banner), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.banner_simulation))
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { Content(health, engine, confirmed, notice, actions) }
        }
    }
}

@Composable
private fun Content(
    health: RuntimeHealthSnapshot,
    engine: EngineSnapshot,
    confirmed: Set<DeviceId>,
    notice: Notice?,
    actions: NidoActions,
) {
    Section(R.string.section_incident) { incidentTexts(engine).forEach { Text(stringResource(it)) } }
    Section(R.string.section_health) {
        Text(stringResource(textOf(health.readiness)))
        health.blockers.sorted().forEach { Text("• " + stringResource(textOf(it))) }
        if (health.blockers.any { it in PERMISSION_BLOCKERS }) {
            Button(actions.askPermissions) { Text(stringResource(R.string.action_permissions)) }
        }
    }
    health.deviceReadiness.keys.sortedBy { it.value }.forEach { id ->
        Section(R.string.section_sensor) {
            Text(stringResource(sensorText(engine, id)))
            if (id in confirmed) MonitoringButton(id in health.monitoredDeviceIds, id, actions)
            else Text(stringResource(R.string.confirm_hint))
            if (notice == Notice.REVIEW_BEFORE_DISABLE && id in health.monitoredDeviceIds) {
                Text(stringResource(R.string.disable_review))
                OutlinedButton({ actions.disable(id, true) }) { Text(stringResource(R.string.action_disable_confirm)) }
            }
            OutlinedButton({ actions.setLoad(id, true) }) { Text(stringResource(R.string.action_load)) }
            OutlinedButton({ actions.setLoad(id, false) }) { Text(stringResource(R.string.action_unload)) }
            OutlinedButton({ actions.setInRange(id, false) }) { Text(stringResource(R.string.action_away)) }
            OutlinedButton({ actions.setInRange(id, true) }) { Text(stringResource(R.string.action_back)) }
        }
    }
    when (notice) {
        Notice.ENABLE_REJECTED -> Text(stringResource(R.string.enable_rejected))
        Notice.COMMAND_FAILED -> Text(stringResource(R.string.command_failed))
        Notice.REVIEW_BEFORE_DISABLE, null -> Unit
    }
    Button(actions.associate) { Text(stringResource(R.string.action_associate)) }
}

@Composable
private fun MonitoringButton(enabled: Boolean, id: DeviceId, actions: NidoActions) {
    if (enabled) Button({ actions.disable(id, false) }) { Text(stringResource(R.string.action_disable)) }
    else Button({ actions.enable(id) }) { Text(stringResource(R.string.action_enable)) }
}

@Composable
private fun Section(title: Int, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

/** Prima che l'engine sia pronto l'assenza di incidenti non significa «nessun rischio» (RFC-007 §6). */
internal fun incidentTexts(engine: EngineSnapshot): List<Int> = when {
    engine.openIncidents.isNotEmpty() -> engine.openIncidents.map { textOf(it.family) }.distinct()
    engine.phase != EnginePhase.RUNNING || engine.stateLost -> listOf(R.string.incident_unknown)
    else -> listOf(R.string.incident_none)
}

/** Solo ciò che il Core considera corrente: mai l'ultimo valore ricevuto. */
internal fun sensorText(engine: EngineSnapshot, id: DeviceId): Int {
    val reasons = engine.assessments[id]?.reasons.orEmpty()
    return when {
        ReasonCode.OCCUPANCY_OBSERVED in reasons -> R.string.sensor_occupied
        ReasonCode.EMPTY_SEAT_OBSERVED in reasons -> R.string.sensor_empty
        else -> R.string.sensor_unknown
    }
}

private fun textOf(family: RiskFamily): Int = when (family) {
    RiskFamily.CONFIRMED_SEPARATION, RiskFamily.POSSIBLE_SEPARATION -> R.string.incident_separation
    RiskFamily.HARDWARE_ALARM -> R.string.incident_hardware
    RiskFamily.MONITORING_DEGRADED -> R.string.incident_degraded
    RiskFamily.DEVICE_BATTERY_LOW -> R.string.incident_battery
    RiskFamily.ALERT_PATH_COMPROMISED -> R.string.incident_path
}

private fun textOf(readiness: ProtectionReadiness): Int = when (readiness) {
    ProtectionReadiness.NOT_CONFIGURED -> R.string.readiness_not_configured
    ProtectionReadiness.SETUP_REQUIRED -> R.string.readiness_setup
    ProtectionReadiness.UNAVAILABLE -> R.string.readiness_unavailable
    ProtectionReadiness.DEGRADED -> R.string.readiness_degraded
    ProtectionReadiness.EXPERIMENTAL_ACTIVE -> R.string.readiness_experimental
    ProtectionReadiness.MONITORING_READY -> R.string.readiness_ready
    ProtectionReadiness.MONITORING_ACTIVE -> R.string.readiness_active
}

private fun textOf(blocker: RuntimeBlocker): Int = when (blocker) {
    RuntimeBlocker.BLUETOOTH_OFF -> R.string.blocker_bluetooth_off
    RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING -> R.string.blocker_bluetooth_permission
    RuntimeBlocker.LOCATION_SERVICES_OFF -> R.string.blocker_location
    RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING -> R.string.blocker_notifications
    RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED -> R.string.blocker_critical_channel
    RuntimeBlocker.SECONDARY_CHANNEL_BLOCKED -> R.string.blocker_secondary_channel
    RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING -> R.string.blocker_exact_alarm
    RuntimeBlocker.BACKGROUND_RESTRICTED -> R.string.blocker_background
    RuntimeBlocker.BATTERY_OPTIMIZATION_ACTIVE -> R.string.blocker_battery_optimization
    RuntimeBlocker.UNUSED_APP_RESTRICTIONS_ACTIVE -> R.string.blocker_unused_app
    RuntimeBlocker.ALERT_TEST_NOT_PASSED -> R.string.blocker_alert_test
    RuntimeBlocker.ALARM_VOLUME_MUTED -> R.string.blocker_volume
    RuntimeBlocker.PHONE_BATTERY_LOW -> R.string.blocker_phone_battery
    RuntimeBlocker.DEVICE_NOT_ASSOCIATED -> R.string.blocker_not_associated
    RuntimeBlocker.SENSOR_STATE_STALE -> R.string.blocker_stale
    RuntimeBlocker.FIRMWARE_UNSUPPORTED -> R.string.blocker_firmware
    RuntimeBlocker.FULL_SCREEN_INTENT_UNAVAILABLE -> R.string.blocker_full_screen
    RuntimeBlocker.TRAVEL_CONTEXT_UNAVAILABLE -> R.string.blocker_travel
    RuntimeBlocker.APP_PROCESS_NOT_RUNNING_UNOBSERVABLE -> R.string.blocker_process
}
