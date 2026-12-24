package org.opennest.nido

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.opennest.core.alarm.AlarmIncident
import org.opennest.core.alarm.IncidentLifecycle
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.AlarmLevel
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IncidentId
import org.opennest.core.api.ReasonCode
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot

internal class NidoActions(
    val resolve: (RuntimeBlocker) -> Unit = {},
    val associate: () -> Unit = {},
    val enable: (DeviceId) -> Unit = {},
    val disable: (DeviceId, reviewed: Boolean) -> Unit = { _, _ -> },
    val acknowledge: (IncidentId) -> Unit = {},
    val confirmPhysicalCheck: (DeviceId) -> Unit = {},
    val clearNotice: () -> Unit = {},
    val startAlertTest: () -> Unit = {},
    val cancelAlertTest: () -> Unit = {},
    val answerAlertTest: (perceived: Set<DeliveryChannel>) -> Unit = {},
    val setLoad: (DeviceId, Boolean) -> Unit = { _, _ -> },
    val setInRange: (DeviceId, Boolean) -> Unit = { _, _ -> },
)

internal data class NidoUiState(
    val health: RuntimeHealthSnapshot,
    val engine: EngineSnapshot,
    val confirmed: Set<DeviceId> = emptySet(),
    val notice: Notice? = null,
    val simulated: Map<DeviceId, SimulatedState> = emptyMap(),
    val alertTest: AlertTestState = AlertTestState.Idle,
) {
    val devices: List<DeviceId> get() = health.deviceReadiness.keys.sortedBy { it.value }

    /** Prima della prima lettura del telefono nessun controllo vale come superato. */
    val isRead: Boolean get() = health.lastRecoveryAt != null
}

private enum class Tab(val title: Int, val icon: Int) {
    STATUS(R.string.tab_status, R.drawable.ic_status),
    SETUP(R.string.tab_setup, R.drawable.ic_setup),
    DIAGNOSTICS(R.string.tab_diagnostics, R.drawable.ic_diagnostics),
}

/** Schermata sopra le sezioni, per un dispositivo; [ALERT_TEST] riguarda il telefono. */
internal enum class Step { ASSOCIATE, ATTEST, DISABLE, SIMULATOR, ALERT_TEST }

/** Rischio, sensore e stato del monitoraggio restano separati (RFC-005 §12). Nessun verde (AND-022). */
@Composable
internal fun NidoScreen(state: NidoUiState, actions: NidoActions) = NidoTheme {
    var tab by rememberSaveable { mutableStateOf(Tab.STATUS) }
    var step by rememberSaveable { mutableStateOf<Step?>(null) }
    var stepDevice by rememberSaveable { mutableStateOf<String?>(null) }
    val open = { next: Step, id: DeviceId? -> step = next; stepDevice = id?.value }
    val close = { step = null; stepDevice = null; actions.clearNotice() }

    // Un nuovo rischio critico riporta in vista lo stato, qualunque schermata sia aperta.
    val critical = state.engine.openIncidents.filter(::isActiveCritical).map { it.id.value }
    LaunchedEffect(critical) {
        if (critical.isNotEmpty()) {
            tab = Tab.STATUS
            if (step != Step.ATTEST) step = null
        }
    }
    // Dopo il test l'app può ripartire da zero: le domande non devono andare perse.
    val asking = state.alertTest is AlertTestState.Asking
    LaunchedEffect(asking) { if (asking && critical.isEmpty()) step = Step.ALERT_TEST }
    val device = state.devices.firstOrNull { it.value == stepDevice }

    Surface(color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize()) {
            ExperimentalStrip()
            val current = step
            if (current == Step.ALERT_TEST) {
                BackHandler(onBack = close)
                Column(Modifier.weight(1f)) { AlertTestScreen(state, actions, close) }
            } else if (current != null && device != null) {
                BackHandler(onBack = close)
                Column(Modifier.weight(1f)) {
                    when (current) {
                        Step.ASSOCIATE -> AssociateScreen(state, device, actions, close)
                        Step.ATTEST -> AttestScreen(state, device, actions, close)
                        Step.DISABLE -> DisableScreen(state, device, actions, close)
                        Step.SIMULATOR -> SimulatorScreen(state, device, actions, close)
                        Step.ALERT_TEST -> Unit // qui sopra
                    }
                }
            } else {
                Column(Modifier.weight(1f)) {
                    when (tab) {
                        Tab.STATUS -> StatusScreen(state, actions, open) { tab = it }
                        Tab.SETUP -> SetupScreen(state, actions, open)
                        Tab.DIAGNOSTICS -> DiagnosticsScreen(state, open)
                    }
                }
                NavigationBar(containerColor = Color.White) {
                    Tab.entries.forEach {
                        NavigationBarItem(
                            selected = tab == it,
                            onClick = { tab = it },
                            icon = { Icon(painterResource(it.icon), contentDescription = null) },
                            label = { Text(stringResource(it.title)) },
                        )
                    }
                }
            }
        }
    }
}

/** Fuori dallo scorrimento e in ogni schermata: sempre visibile (RFC-005 §12). */
@Composable
private fun ExperimentalStrip() = Column(
    Modifier
        .fillMaxWidth()
        .background(NidoColors.Ink)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
        .padding(horizontal = 20.dp, vertical = 12.dp),
) {
    Text(stringResource(R.string.banner), color = Color.White, style = MaterialTheme.typography.labelLarge)
    Text(stringResource(R.string.banner_simulation), color = Color(0xFFC3CFD8), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun StatusScreen(state: NidoUiState, actions: NidoActions, open: (Step, DeviceId?) -> Unit, go: (Tab) -> Unit) {
    val now = rememberNow()
    val incidents = state.engine.openIncidents
    val critical = incidents.firstOrNull(::isActiveCritical)
    if (critical != null) {
        CriticalScreen(critical, incidents.any { it.family == RiskFamily.ALERT_PATH_COMPROMISED }, now.wallClockMs, actions, open)
        return
    }
    Scrolling {
        if (incidents.isEmpty()) {
            Panel {
                Label(R.string.section_incident)
                Text(stringResource(noIncidentText(state.engine)), style = MaterialTheme.typography.titleLarge)
            }
        } else {
            incidents.forEach { WarningPanel(it, open) }
        }
        if (state.isRead && state.devices.isEmpty()) {
            Welcome { go(Tab.SETUP) }
        }
        state.devices.forEachIndexed { index, id -> SensorPanel(state, id, index + 1, now.elapsedMs) }
        HealthPanel(state) { go(Tab.DIAGNOSTICS) }
    }
}

@Composable
private fun Welcome(onStart: () -> Unit) = Panel {
    Seat(SeatSign.EMPTY, 96.dp, NidoColors.Petrol)
    Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium)
    Text(stringResource(R.string.welcome_text), style = MaterialTheme.typography.bodyLarge)
    Text(stringResource(R.string.welcome_trial), style = MaterialTheme.typography.bodyMedium, color = NidoColors.Muted)
    PrimaryButton(R.string.action_start, onClick = onStart)
}

@Composable
private fun CriticalScreen(incident: AlarmIncident, pathBlocked: Boolean, nowMs: Long, actions: NidoActions, open: (Step, DeviceId?) -> Unit) = Column(
    Modifier
        .fillMaxSize()
        .background(NidoColors.Red)
        .verticalScroll(rememberScrollState())
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(20.dp)
        .semantics { liveRegion = LiveRegionMode.Assertive },
    verticalArrangement = Arrangement.spacedBy(16.dp),
) {
    val minutes = ((nowMs - incident.openedWallClockMs) / 60_000).coerceAtLeast(0).toInt()
    Text(
        if (minutes == 0) stringResource(R.string.critical_now) else pluralStringResource(R.plurals.critical_since, minutes, minutes),
        color = Color.White, style = MaterialTheme.typography.titleSmall,
    )
    Seat(SeatSign.UNKNOWN, 104.dp, Color.White)
    Title(R.string.critical_title, Color.White, large = true)
    Text(stringResource(textOf(incident.family)), color = Color.White, style = MaterialTheme.typography.bodyLarge)
    if (incident.acknowledgement == null) {
        Surface(color = NidoColors.RedDeep, contentColor = Color.White, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(stringResource(if (pathBlocked) R.string.critical_sound_blocked else R.string.critical_sound), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.critical_sound_detail), style = MaterialTheme.typography.bodyMedium)
            }
        }
        FilledButton(R.string.action_acknowledge, Color.White, NidoColors.RedDeep) { actions.acknowledge(incident.id) }
    } else {
        Text(stringResource(R.string.critical_acknowledged), color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
    incident.deviceId?.let { id -> OutlineButton(R.string.action_attest, Color.White) { open(Step.ATTEST, id) } }
    Text(stringResource(R.string.critical_stays_open), color = Color.White, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun WarningPanel(incident: AlarmIncident, open: (Step, DeviceId?) -> Unit) =
    Panel(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, NidoColors.Amber) {
        Label(R.string.section_incident, NidoColors.Ink)
        val pending = incident.lifecycle == IncidentLifecycle.RESOLUTION_PENDING
        Text(
            stringResource(if (pending) R.string.incident_pending else textOf(incident.family)),
            style = MaterialTheme.typography.headlineMedium.takeIf { incident.deviceId != null } ?: MaterialTheme.typography.titleLarge,
        )
        incident.deviceId?.let { id -> PrimaryButton(R.string.action_attest) { open(Step.ATTEST, id) } }
    }

@Composable
private fun SensorPanel(state: NidoUiState, id: DeviceId, number: Int, nowMs: Long) {
    val sign = seatSign(state.engine, id)
    val current = sign != SeatSign.UNKNOWN
    Panel(color = if (current) NidoColors.Petrol else Color.White) {
        val soft = if (current) NidoColors.PetrolPale else NidoColors.Muted
        Label(R.string.section_sensor, soft)
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
            Seat(sign, if (current) 104.dp else 76.dp, if (current) Color.White else NidoColors.Muted)
            Text(
                stringResource(sensorText(sign)),
                style = if (current) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
            )
        }
        val detail = when {
            id !in state.health.monitoredDeviceIds -> stringResource(R.string.sensor_disabled)
            !current -> stringResource(R.string.sensor_unknown_detail)
            else -> age(state, nowMs)?.let { pluralStringResource(R.plurals.sensor_age, it, it) }
        }
        Text(listOfNotNull(stringResource(R.string.device_name, number), detail).joinToString(". "), color = soft, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun HealthPanel(state: NidoUiState, onDetails: () -> Unit) = Panel {
    Label(R.string.section_health)
    Text(stringResource(textOf(state.health.readiness)), style = MaterialTheme.typography.titleLarge)
    state.health.monitoredDeviceIds.sortedBy { it.value }.forEach { id ->
        InfoRow(stringResource(R.string.row_link), stringResource(linkText(state.engine, id)))
    }
    InfoRow(stringResource(R.string.row_alert), stringResource(alertTestText(state)))
    val count = state.health.blockers.size
    if (count > 0) {
        HorizontalDivider(color = NidoColors.Line)
        TextButton(onDetails) {
            Text(pluralStringResource(R.plurals.see_limits, count, count), color = NidoColors.Petrol, style = MaterialTheme.typography.labelLarge)
        }
    }
}

// --- Elementi comuni ---

@Composable
internal fun Scrolling(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier
        .fillMaxSize()
        .verticalScroll(rememberScrollState())
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        .padding(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp),
    content = content,
)

@Composable
internal fun Panel(modifier: Modifier = Modifier, color: Color = Color.White, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(22.dp), color, if (color == NidoColors.Petrol) Color.White else NidoColors.Ink) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }

@Composable
internal fun Label(text: Int, color: Color = NidoColors.Muted) =
    Text(stringResource(text), color = color, style = MaterialTheme.typography.titleSmall)

@Composable
internal fun Title(text: Int, color: Color = NidoColors.Ink, large: Boolean = false) = Text(
    stringResource(text), Modifier.semantics { heading() }, color,
    style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineMedium,
)

@Composable
internal fun InfoRow(name: String, value: String) {
    HorizontalDivider(color = NidoColors.Line)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
        Text(name, Modifier.weight(1f), NidoColors.Muted, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = MaterialTheme.typography.titleSmall.fontWeight))
    }
}

private class Now(val elapsedMs: Long, val wallClockMs: Long)

/** Solo per mostrare i tempi: nessuna decisione dipende da qui. */
@Composable
private fun rememberNow(): Now {
    var elapsed by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            elapsed = SystemClock.elapsedRealtime()
        }
    }
    return Now(elapsed, System.currentTimeMillis())
}

private fun age(state: NidoUiState, nowMs: Long): Int? =
    state.health.lastSensorObservationAt?.let { ((nowMs - it.elapsedMs) / 1_000).coerceAtLeast(0).toInt() }

// --- Dallo stato ai testi ---

internal fun isActiveCritical(incident: AlarmIncident): Boolean =
    incident.lifecycle == IncidentLifecycle.ACTIVE && (incident.level == AlarmLevel.CRITICAL || incident.level == AlarmLevel.EMERGENCY)

/** Prima che l'engine sia pronto l'assenza di incidenti non significa «nessun rischio» (RFC-007 §6). */
internal fun noIncidentText(engine: EngineSnapshot): Int =
    if (engine.phase != EnginePhase.RUNNING || engine.stateLost) R.string.incident_unknown else R.string.incident_none

/** Solo ciò che il Core considera corrente: mai l'ultimo valore ricevuto. */
internal fun seatSign(engine: EngineSnapshot, id: DeviceId): SeatSign {
    val reasons = engine.assessments[id]?.reasons.orEmpty()
    return when {
        ReasonCode.OCCUPANCY_OBSERVED in reasons -> SeatSign.OCCUPIED
        ReasonCode.EMPTY_SEAT_OBSERVED in reasons -> SeatSign.EMPTY
        else -> SeatSign.UNKNOWN
    }
}

private val LINK_LOST = setOf(
    ReasonCode.LINK_INTERRUPTED, ReasonCode.LINK_LOST_WITH_POSITIVE_HISTORY, ReasonCode.LINK_LOST_IN_TRANSIT,
    ReasonCode.RADIO_OFF, ReasonCode.PERMISSION_MISSING,
)

private fun linkText(engine: EngineSnapshot, id: DeviceId): Int = when {
    engine.assessments[id]?.reasons.orEmpty().any { it in LINK_LOST } -> R.string.link_lost
    seatSign(engine, id) != SeatSign.UNKNOWN -> R.string.link_active
    else -> R.string.link_unknown
}

private fun sensorText(sign: SeatSign): Int = when (sign) {
    SeatSign.OCCUPIED -> R.string.sensor_occupied
    SeatSign.EMPTY -> R.string.sensor_empty
    SeatSign.UNKNOWN -> R.string.sensor_unknown
}

private fun textOf(family: RiskFamily): Int = when (family) {
    RiskFamily.CONFIRMED_SEPARATION, RiskFamily.POSSIBLE_SEPARATION -> R.string.incident_separation
    RiskFamily.HARDWARE_ALARM -> R.string.incident_hardware
    RiskFamily.MONITORING_DEGRADED -> R.string.incident_degraded
    RiskFamily.DEVICE_BATTERY_LOW -> R.string.incident_battery
    RiskFamily.ALERT_PATH_COMPROMISED -> R.string.incident_path
}

internal fun textOf(readiness: ProtectionReadiness): Int = when (readiness) {
    ProtectionReadiness.NOT_CONFIGURED -> R.string.readiness_not_configured
    ProtectionReadiness.SETUP_REQUIRED -> R.string.readiness_setup
    ProtectionReadiness.UNAVAILABLE -> R.string.readiness_unavailable
    ProtectionReadiness.DEGRADED -> R.string.readiness_degraded
    ProtectionReadiness.EXPERIMENTAL_ACTIVE -> R.string.readiness_experimental
    ProtectionReadiness.MONITORING_READY -> R.string.readiness_ready
    ProtectionReadiness.MONITORING_ACTIVE -> R.string.readiness_active
}
