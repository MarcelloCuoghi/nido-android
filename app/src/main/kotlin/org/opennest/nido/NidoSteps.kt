package org.opennest.nido

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.opennest.core.api.DeviceId
import org.opennest.nido.runtime.coordinator.RuntimeBlocker

private val REQUIRED = listOf(RuntimeBlocker.BLUETOOTH_OFF, RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING, RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING)
private val ADVISED = listOf(RuntimeBlocker.ALARM_VOLUME_MUTED, RuntimeBlocker.BATTERY_OPTIMIZATION_ACTIVE, RuntimeBlocker.UNUSED_APP_RESTRICTIONS_ACTIVE)

/** Compaiono solo quando servono. */
private val OCCASIONAL = listOf(
    RuntimeBlocker.LOCATION_SERVICES_OFF, RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED,
    RuntimeBlocker.SECONDARY_CHANNEL_BLOCKED, RuntimeBlocker.BACKGROUND_RESTRICTED,
)

@Composable
internal fun SetupScreen(state: NidoUiState, actions: NidoActions, open: (Step, DeviceId?) -> Unit) = Scrolling {
    Title(R.string.setup_title)
    state.notice?.let { NoticePanel(it) }
    Panel {
        Label(R.string.setup_required)
        (REQUIRED + OCCASIONAL.filter { it in state.health.blockers }).forEach { CheckRow(state, it, actions) }
    }
    Panel {
        Label(R.string.setup_devices)
        state.devices.forEachIndexed { index, id -> DeviceRow(state, id, index + 1, actions, open) }
        if (state.devices.isEmpty()) PrimaryButton(R.string.action_associate, onClick = actions.associate)
    }
    Panel {
        Label(R.string.setup_advised)
        ADVISED.forEach { CheckRow(state, it, actions) }
    }
    AlertTestPanel(state) { open(Step.ALERT_TEST, null) }
}

@Composable
private fun NoticePanel(notice: Notice) = Panel(color = NidoColors.Amber) {
    Text(
        stringResource(
            when (notice) {
                Notice.ENABLE_REJECTED -> R.string.enable_rejected
                Notice.REVIEW_BEFORE_DISABLE -> R.string.disable_review
                Notice.COMMAND_FAILED -> R.string.command_failed
            },
        ),
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun CheckRow(state: NidoUiState, blocker: RuntimeBlocker, actions: NidoActions) {
    val name = stringResource(setupText(blocker))
    ItemRow(name, stringResource(detailOf(blocker))) {
        when {
            !state.isRead -> Text(stringResource(R.string.setup_unread), color = NidoColors.Muted, style = MaterialTheme.typography.bodyMedium)
            blocker in state.health.blockers -> SmallButton(R.string.action_fix) { actions.resolve(blocker) }
            else -> Text(stringResource(R.string.setup_done), color = NidoColors.Muted, style = MaterialTheme.typography.titleSmall)
        }
    }
}

@Composable
private fun DeviceRow(state: NidoUiState, id: DeviceId, number: Int, actions: NidoActions, open: (Step, DeviceId?) -> Unit) {
    val monitored = id in state.health.monitoredDeviceIds
    val confirmed = id in state.confirmed
    val detail = when {
        monitored -> R.string.device_enabled
        confirmed -> R.string.device_confirmed
        else -> R.string.device_to_confirm
    }
    ItemRow(stringResource(R.string.device_name, number), stringResource(detail)) {
        when {
            monitored -> SmallButton(R.string.action_disable) { open(Step.DISABLE, id) }
            confirmed -> SmallButton(R.string.action_enable) { actions.enable(id) }
            else -> SmallButton(R.string.action_confirm) { open(Step.ASSOCIATE, id) }
        }
    }
}

@Composable
internal fun DiagnosticsScreen(state: NidoUiState, open: (Step, DeviceId?) -> Unit) = Scrolling {
    Title(R.string.tab_diagnostics)
    Panel {
        val count = state.health.blockers.size
        Text(
            if (state.isRead) pluralStringResource(R.plurals.limits, count, count) else stringResource(R.string.setup_unread),
            color = NidoColors.Muted, style = MaterialTheme.typography.titleSmall,
        )
        state.health.blockers.sorted().forEach { ItemRow(stringResource(textOf(it)), stringResource(detailOf(it))) }
    }
    Panel {
        Label(R.string.technical)
        InfoRow(stringResource(R.string.technical_adapter), stringResource(R.string.technical_adapter_simulated))
        InfoRow(stringResource(R.string.technical_activation), stringResource(R.string.technical_activation_missing))
        InfoRow(stringResource(R.string.technical_app), stringResource(R.string.app_version))
        InfoRow(stringResource(R.string.technical_android), Build.VERSION.RELEASE)
    }
    state.devices.forEachIndexed { index, id ->
        OutlineButton(R.string.action_simulator, NidoColors.Ink, index + 1) { open(Step.SIMULATOR, id) }
    }
}

/** Il peso si posa e poi si toglie: prova che il cuscino è questo. Nella simulazione lo fanno i pulsanti. */
@Composable
internal fun AssociateScreen(state: NidoUiState, id: DeviceId, actions: NidoActions, close: () -> Unit) = Scrolling {
    val done = id in state.confirmed
    val loaded = state.simulated[id]?.loaded == true
    Label(R.string.associate_label)
    Title(
        when {
            done -> R.string.associate_done
            loaded -> R.string.associate_unload
            else -> R.string.associate_load
        },
    )
    Panel(color = NidoColors.Petrol) {
        Seat(if (loaded) SeatSign.OCCUPIED else SeatSign.EMPTY, 168.dp, Color.White, Modifier.align(Alignment.CenterHorizontally))
    }
    Text(stringResource(R.string.associate_text), style = MaterialTheme.typography.bodyLarge)
    if (done) {
        PrimaryButton(R.string.action_close, onClick = close)
    } else {
        PrimaryButton(if (loaded) R.string.action_unload else R.string.action_load) { actions.setLoad(id, !loaded) }
        OutlineButton(R.string.action_later, NidoColors.Ink, onClick = close)
    }
}

/** Secondo passo dell'attestazione (ALM-015). Si chiude da sola solo quando il Core non ha più incidenti del dispositivo. */
@Composable
internal fun AttestScreen(state: NidoUiState, id: DeviceId, actions: NidoActions, close: () -> Unit) = Scrolling {
    val open = state.engine.openIncidents.any { it.deviceId == id }
    LaunchedEffect(open) { if (!open) close() }
    Label(R.string.attest_label)
    Title(R.string.attest_title)
    Text(stringResource(R.string.attest_text), style = MaterialTheme.typography.bodyLarge)
    Panel {
        Label(R.string.attest_after)
        listOf(R.string.attest_after_risk, R.string.attest_after_session, R.string.attest_after_sensor).forEach {
            HorizontalDivider(color = NidoColors.Line)
            Text(stringResource(it), style = MaterialTheme.typography.bodyLarge)
        }
    }
    PrimaryButton(R.string.action_attest_confirm) { actions.confirmPhysicalCheck(id) }
    OutlineButton(R.string.action_not_yet, NidoColors.Ink, onClick = close)
}

/** Due passi se c'è una sessione o un rischio aperto (RFC-005 §11). */
@Composable
internal fun DisableScreen(state: NidoUiState, id: DeviceId, actions: NidoActions, close: () -> Unit) = Scrolling {
    val monitored = id in state.health.monitoredDeviceIds
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(monitored) { if (!monitored) close() }
    Title(R.string.disable_title)
    Text(stringResource(R.string.disable_text), style = MaterialTheme.typography.bodyLarge)
    if (asked) state.notice?.let { NoticePanel(it) }
    if (asked && state.notice == Notice.REVIEW_BEFORE_DISABLE) {
        PrimaryButton(R.string.action_disable_confirm) { actions.disable(id, true) }
    } else {
        PrimaryButton(R.string.action_disable) {
            asked = true
            actions.disable(id, false)
        }
    }
    OutlineButton(R.string.action_cancel, NidoColors.Ink, onClick = close)
}

@Composable
internal fun SimulatorScreen(state: NidoUiState, id: DeviceId, actions: NidoActions, close: () -> Unit) = Scrolling {
    val simulated = state.simulated[id] ?: SimulatedState()
    Title(R.string.simulator_title)
    Text(stringResource(R.string.simulator_text), color = NidoColors.Muted, style = MaterialTheme.typography.bodyLarge)
    Panel {
        Label(R.string.simulator_load)
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(10.dp)) {
            Choice(R.string.simulator_loaded, simulated.loaded == true, Modifier.weight(1f), SeatSign.OCCUPIED) { actions.setLoad(id, true) }
            Choice(R.string.simulator_unloaded, simulated.loaded == false, Modifier.weight(1f), SeatSign.EMPTY) { actions.setLoad(id, false) }
        }
    }
    Panel {
        Label(R.string.simulator_distance)
        Row(Modifier.selectableGroup(), Arrangement.spacedBy(10.dp)) {
            Choice(R.string.simulator_near, simulated.inRange, Modifier.weight(1f)) { actions.setInRange(id, true) }
            Choice(R.string.simulator_far, !simulated.inRange, Modifier.weight(1f)) { actions.setInRange(id, false) }
        }
    }
    PrimaryButton(R.string.action_close, onClick = close)
}

// --- Pulsanti e righe ---

@Composable
internal fun Choice(text: Int, selected: Boolean, modifier: Modifier, sign: SeatSign? = null, onClick: () -> Unit) {
    val content = if (selected) Color.White else NidoColors.Petrol
    Surface(
        modifier.selectable(selected, role = Role.RadioButton, onClick = onClick),
        RoundedCornerShape(16.dp), if (selected) NidoColors.Petrol else Color.White, content, border = BorderStroke(2.dp, NidoColors.Petrol),
    ) {
        Column(Modifier.heightIn(min = 56.dp).padding(10.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            sign?.let { Seat(it, 56.dp, content) }
            Text(stringResource(text), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
internal fun ItemRow(name: String, detail: String, trailing: @Composable () -> Unit = {}) {
    HorizontalDivider(color = NidoColors.Line)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium)
            Text(detail, color = NidoColors.Muted, style = MaterialTheme.typography.bodySmall)
        }
        trailing()
    }
}

private val buttonShape = RoundedCornerShape(14.dp)

@Composable
internal fun PrimaryButton(text: Int, onClick: () -> Unit) = FilledButton(text, NidoColors.Ink, Color.White, onClick)

@Composable
internal fun FilledButton(text: Int, color: Color, content: Color, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = buttonShape,
    colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = content),
) { Text(stringResource(text), textAlign = TextAlign.Center) }

@Composable
internal fun OutlineButton(text: Int, color: Color, vararg args: Any, onClick: () -> Unit) = OutlinedButton(
    onClick, Modifier.fillMaxWidth().heightIn(min = 54.dp), shape = buttonShape, border = BorderStroke(2.dp, color),
    colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
) { Text(stringResource(text, *args), textAlign = TextAlign.Center) }

@Composable
internal fun SmallButton(text: Int, onClick: () -> Unit) = Button(
    onClick, Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp),
) { Text(stringResource(text), style = MaterialTheme.typography.titleSmall) }

// --- Testi dei blocchi ---

private fun setupText(blocker: RuntimeBlocker): Int = when (blocker) {
    RuntimeBlocker.BLUETOOTH_OFF -> R.string.setup_bluetooth
    RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING -> R.string.setup_bluetooth_permission
    RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING -> R.string.setup_notifications
    RuntimeBlocker.ALARM_VOLUME_MUTED -> R.string.setup_volume
    RuntimeBlocker.BATTERY_OPTIMIZATION_ACTIVE -> R.string.setup_battery
    RuntimeBlocker.UNUSED_APP_RESTRICTIONS_ACTIVE -> R.string.setup_unused
    else -> textOf(blocker)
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

private fun detailOf(blocker: RuntimeBlocker): Int = when (blocker) {
    RuntimeBlocker.BLUETOOTH_OFF -> R.string.detail_bluetooth
    RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING -> R.string.detail_bluetooth_permission
    RuntimeBlocker.LOCATION_SERVICES_OFF -> R.string.detail_location
    RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING -> R.string.detail_notifications
    RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED, RuntimeBlocker.SECONDARY_CHANNEL_BLOCKED -> R.string.detail_channel
    RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING -> R.string.detail_exact_alarm
    RuntimeBlocker.BACKGROUND_RESTRICTED -> R.string.detail_background
    RuntimeBlocker.BATTERY_OPTIMIZATION_ACTIVE -> R.string.detail_battery_optimization
    RuntimeBlocker.UNUSED_APP_RESTRICTIONS_ACTIVE -> R.string.detail_unused_app
    RuntimeBlocker.ALERT_TEST_NOT_PASSED -> R.string.detail_alert_test
    RuntimeBlocker.FULL_SCREEN_INTENT_UNAVAILABLE -> R.string.detail_not_yet
    RuntimeBlocker.ALARM_VOLUME_MUTED -> R.string.detail_volume
    RuntimeBlocker.PHONE_BATTERY_LOW -> R.string.detail_phone_battery
    RuntimeBlocker.DEVICE_NOT_ASSOCIATED -> R.string.detail_not_associated
    RuntimeBlocker.SENSOR_STATE_STALE -> R.string.detail_stale
    RuntimeBlocker.FIRMWARE_UNSUPPORTED -> R.string.detail_firmware
    RuntimeBlocker.TRAVEL_CONTEXT_UNAVAILABLE -> R.string.detail_travel
    RuntimeBlocker.APP_PROCESS_NOT_RUNNING_UNOBSERVABLE -> R.string.detail_process
}
