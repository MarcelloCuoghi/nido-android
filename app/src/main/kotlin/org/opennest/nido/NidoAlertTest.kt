package org.opennest.nido

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.opennest.core.api.DeliveryChannel
import org.opennest.nido.runtime.coordinator.RuntimeBlocker

/** Riga della configurazione: il test non è un'impostazione da aprire, ma una prova da fare. */
@Composable
internal fun AlertTestPanel(state: NidoUiState, open: () -> Unit) = Panel {
    Label(R.string.test_section)
    val pending = RuntimeBlocker.ALERT_TEST_NOT_PASSED in state.health.blockers
    ItemRow(stringResource(R.string.test_row), stringResource(alertTestText(state))) {
        if (state.isRead) SmallButton(if (pending) R.string.action_test else R.string.action_test_again, open)
    }
}

internal fun alertTestText(state: NidoUiState): Int = when {
    !state.isRead -> R.string.setup_unread
    RuntimeBlocker.ALERT_TEST_NOT_PASSED in state.health.blockers -> R.string.row_alert_untested
    else -> R.string.row_alert_tested
}

@Composable
internal fun AlertTestScreen(state: NidoUiState, actions: NidoActions, close: () -> Unit) = Scrolling {
    Label(R.string.test_section)
    when (val test = state.alertTest) {
        AlertTestState.Idle -> {
            Title(R.string.test_title)
            Intro(state, actions)
        }
        AlertTestState.Armed -> {
            Title(R.string.test_armed_title)
            Text(stringResource(R.string.test_armed_text), style = MaterialTheme.typography.bodyLarge)
            OutlineButton(R.string.action_cancel, NidoColors.Ink, onClick = actions.cancelAlertTest)
        }
        AlertTestState.Running -> Title(R.string.test_running)
        is AlertTestState.Asking -> Questions(actions)
        is AlertTestState.Invalid -> {
            Title(R.string.test_invalid_title)
            Text(stringResource(textOf(test.reason)), style = MaterialTheme.typography.bodyLarge)
            Intro(state, actions)
        }
        is AlertTestState.Done -> {
            Title(if (test.report.passed) R.string.test_passed_title else R.string.test_failed_title)
            Report(test.report)
            Intro(state, actions)
        }
    }
    if (state.alertTest != AlertTestState.Armed) OutlineButton(R.string.action_close, NidoColors.Ink, onClick = close)
}

@Composable
private fun Intro(state: NidoUiState, actions: NidoActions) {
    Text(stringResource(R.string.test_text), style = MaterialTheme.typography.bodyLarge)
    val obstacle = testObstacle(state.health, state.engine)
    if (obstacle == null) {
        PrimaryButton(R.string.action_test_start, onClick = actions.startAlertTest)
        return
    }
    Panel(color = NidoColors.Amber) {
        Text(stringResource(textOf(obstacle)), style = MaterialTheme.typography.titleMedium)
        blockerOf(obstacle, state)?.let { blocker -> SmallButton(R.string.action_fix) { actions.resolve(blocker) } }
    }
}

/** Una domanda per canale: chi ha solo visto la notifica non deve poter confermare anche il suono. */
@Composable
private fun Questions(actions: NidoActions) {
    var sound by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var vibration by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var notification by rememberSaveable { mutableStateOf<Boolean?>(null) }
    Title(R.string.test_ask_title)
    Question(R.string.test_ask_sound, sound) { sound = it }
    Question(R.string.test_ask_vibration, vibration) { vibration = it }
    Question(R.string.test_ask_notification, notification) { notification = it }
    val answers = mapOf(
        DeliveryChannel.LOCAL_AUDIO to sound, DeliveryChannel.VIBRATION to vibration, DeliveryChannel.SYSTEM_NOTIFICATION to notification,
    )
    if (answers.values.all { it != null }) {
        PrimaryButton(R.string.action_test_answer) { actions.answerAlertTest(answers.filterValues { it == true }.keys) }
    }
}

@Composable
private fun Question(text: Int, answer: Boolean?, onAnswer: (Boolean) -> Unit) = Panel {
    Text(stringResource(text), style = MaterialTheme.typography.titleMedium)
    Row(Modifier.selectableGroup(), Arrangement.spacedBy(10.dp)) {
        Choice(R.string.answer_yes, answer == true, Modifier.weight(1f)) { onAnswer(true) }
        Choice(R.string.answer_no, answer == false, Modifier.weight(1f)) { onAnswer(false) }
    }
}

@Composable
private fun Report(report: AlertTestReport) = Panel {
    if (report.passed) Text(stringResource(R.string.test_passed_text), style = MaterialTheme.typography.bodyLarge)
    if (report.alarmMissed) Text(stringResource(R.string.test_alarm_missed), style = MaterialTheme.typography.bodyLarge)
    if (report.openedTooSoon) Text(stringResource(R.string.test_opened_too_soon), style = MaterialTheme.typography.bodyLarge)
    if (report.serviceRefused) Text(stringResource(R.string.test_service_refused), style = MaterialTheme.typography.bodyLarge)
    AlertTest.CHANNELS.forEach { channel ->
        val problem = when (channel) {
            in report.refused -> R.string.test_refused
            in report.notPerceived -> R.string.test_not_perceived
            else -> null
        }
        problem?.let {
            HorizontalDivider(color = NidoColors.Line)
            InfoRow(stringResource(nameOf(channel)), stringResource(it))
        }
    }
}

private fun nameOf(channel: DeliveryChannel): Int = when (channel) {
    DeliveryChannel.LOCAL_AUDIO -> R.string.channel_sound
    DeliveryChannel.VIBRATION -> R.string.channel_vibration
    else -> R.string.channel_notification
}

private fun textOf(obstacle: TestObstacle): Int = when (obstacle) {
    TestObstacle.NOT_READY -> R.string.incident_unknown
    TestObstacle.MONITORING -> R.string.test_needs_no_monitoring
    TestObstacle.BLUETOOTH_PERMISSION -> R.string.blocker_bluetooth_permission
    TestObstacle.NOTIFICATIONS -> R.string.test_needs_notifications
    TestObstacle.EXACT_ALARM -> R.string.test_needs_exact_alarm
    TestObstacle.VOLUME -> R.string.blocker_volume
}

private fun blockerOf(obstacle: TestObstacle, state: NidoUiState): RuntimeBlocker? = when (obstacle) {
    TestObstacle.NOT_READY, TestObstacle.MONITORING -> null
    TestObstacle.BLUETOOTH_PERMISSION -> RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING
    TestObstacle.NOTIFICATIONS ->
        listOf(RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING, RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED).first { it in state.health.blockers }
    TestObstacle.EXACT_ALARM -> RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING
    TestObstacle.VOLUME -> RuntimeBlocker.ALARM_VOLUME_MUTED
}

private fun textOf(reason: InvalidTest): Int = when (reason) {
    InvalidTest.NOT_ALLOWED -> R.string.test_invalid_not_allowed
    InvalidTest.ALARM_REFUSED -> R.string.test_needs_exact_alarm
    InvalidTest.SCREEN_ON -> R.string.test_invalid_screen
    InvalidTest.APP_VISIBLE -> R.string.test_invalid_app
    InvalidTest.SERVICE_RUNNING -> R.string.test_invalid_service
}
