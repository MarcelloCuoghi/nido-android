package org.opennest.nido

import android.app.Application
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.alarm.Acknowledgement
import org.opennest.core.alarm.AlarmIncident
import org.opennest.core.alarm.IncidentLifecycle
import org.opennest.core.alarm.RiskFamily
import org.opennest.core.api.AlarmLevel
import org.opennest.core.api.BootSessionId
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IncidentId
import org.opennest.core.api.MonotonicInstant
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeBlocker
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val device = DeviceId("dev1")
private val at = MonotonicInstant(BootSessionId("boot"), 0)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NidoScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val calls = mutableListOf<String>()
    private var state by mutableStateOf(ui())

    private fun health(read: Boolean = true, blockers: Set<RuntimeBlocker> = emptySet()) = RuntimeHealthSnapshot(
        ProtectionReadiness.DEGRADED, mapOf(device to ProtectionReadiness.DEGRADED), blockers, setOf(device), null, at.takeIf { read },
    )

    private fun ui(vararg incidents: AlarmIncident) =
        NidoUiState(health(), EngineSnapshot.STARTING.copy(phase = EnginePhase.RUNNING, openIncidents = incidents.toList()), setOf(device))

    private fun incident(lifecycle: IncidentLifecycle = IncidentLifecycle.ACTIVE, ack: Boolean = false) = AlarmIncident(
        IncidentId("i1"), device, null, RiskFamily.POSSIBLE_SEPARATION, AlarmLevel.CRITICAL, lifecycle, at, System.currentTimeMillis(),
        mapOf(AlarmLevel.CRITICAL to at), at, if (ack) Acknowledgement(at, 0) else null, 1, emptySet(), 0, emptyMap(), emptyMap(),
        emptySet(), null, null, emptySet(), emptySet(), 1, 1, "simulation-1",
    )

    @Before
    fun show() {
        val actions = NidoActions(
            acknowledge = { calls += "ack ${it.value}" },
            confirmPhysicalCheck = { calls += "attest ${it.value}" },
            disable = { _, reviewed -> calls += "disable $reviewed" },
            startAlertTest = { calls += "test" },
            answerAlertTest = { calls += "heard ${it.map(DeliveryChannel::name).sorted()}" },
            resolve = { calls += "resolve $it" },
        )
        compose.runOnUiThread { compose.activity.setContent { NidoScreen(state, actions) } }
    }

    private fun text(id: Int, vararg args: Any) = app.getString(id, *args)
    private fun shown(id: Int) = compose.onNodeWithText(text(id)).assertExists()
    private fun missing(id: Int) = compose.onAllNodesWithText(text(id)).assertCountEquals(0)
    private fun click(id: Int) = compose.onNodeWithText(text(id)).performScrollTo().performClick()
    private fun tab(id: Int) = compose.onNodeWithText(text(id)).performClick()

    private fun banner() = compose.onNodeWithText(text(R.string.banner)).assertIsDisplayed()

    @Test
    fun `AND-022 the banner is on every screen`() {
        banner()
        for (tab in listOf(R.string.tab_setup, R.string.tab_diagnostics)) {
            tab(tab)
            banner()
        }
        compose.onNodeWithText(text(R.string.action_simulator, 1)).performScrollTo().performClick()
        banner()
        state = ui(incident())
        shown(R.string.critical_title)
        banner()
        click(R.string.action_attest)
        banner()
    }

    @Test
    fun `a critical risk takes over whatever is open`() {
        tab(R.string.tab_diagnostics)
        compose.onNodeWithText(text(R.string.action_simulator, 1)).performScrollTo().performClick()
        shown(R.string.simulator_text)
        state = ui(incident())
        shown(R.string.critical_title)
        shown(R.string.critical_sound)
    }

    @Test
    fun `acknowledging is not attesting`() {
        state = ui(incident())
        click(R.string.action_acknowledge)
        assertEquals(listOf("ack i1"), calls)
        state = ui(incident(ack = true))
        shown(R.string.critical_title)
        shown(R.string.critical_acknowledged)
        missing(R.string.action_acknowledge)
        missing(R.string.critical_sound) // la presa visione ferma il suono
    }

    @Test
    fun `attesting takes two steps and closes only when the risk is gone`() {
        state = ui(incident())
        click(R.string.action_attest)
        assertEquals(emptyList<String>(), calls)
        click(R.string.action_attest_confirm)
        assertEquals(listOf("attest dev1"), calls)
        shown(R.string.attest_title)
        state = ui()
        missing(R.string.attest_title)
        shown(R.string.incident_none)
    }

    @Test
    fun `reconnection leaves the risk on screen`() {
        state = ui(incident(IncidentLifecycle.RESOLUTION_PENDING))
        shown(R.string.incident_pending)
        shown(R.string.action_attest)
        missing(R.string.incident_none)
    }

    @Test
    fun `an unknown seat is never shown as empty`() {
        shown(R.string.sensor_unknown)
        missing(R.string.sensor_empty)
    }

    @Test
    fun `nothing is done before it is read`() {
        tab(R.string.tab_setup)
        compose.onAllNodesWithText(text(R.string.setup_done)).assertCountEquals(6)
        state = state.copy(health = health(read = false))
        missing(R.string.setup_done)
        state = state.copy(engine = EngineSnapshot.STARTING)
        tab(R.string.tab_status)
        shown(R.string.incident_unknown)
        missing(R.string.incident_none)
    }

    @Test
    fun `AND-T21 the test starts only without monitoring`() {
        state = state.copy(health = health(blockers = setOf(RuntimeBlocker.ALERT_TEST_NOT_PASSED)))
        shown(R.string.row_alert_untested)
        tab(R.string.tab_setup)
        click(R.string.action_test)
        shown(R.string.test_needs_no_monitoring)
        missing(R.string.action_test_start)
        val free = health().copy(monitoredDeviceIds = emptySet())
        state = state.copy(health = free.copy(blockers = setOf(RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING)))
        click(R.string.action_fix)
        state = state.copy(health = free)
        click(R.string.action_test_start)
        assertEquals(listOf("resolve EXACT_ALARM_PERMISSION_MISSING", "test"), calls)
        state = state.copy(alertTest = AlertTestState.Done(AlertTestReport(refused = setOf(DeliveryChannel.LOCAL_AUDIO))))
        shown(R.string.test_failed_title)
        shown(R.string.test_refused)
        missing(R.string.test_passed_title)
        click(R.string.action_close)
        tab(R.string.tab_status)
        shown(R.string.row_alert_tested)
    }

    /** Le domande si aprono da sole, ma mai sopra un rischio critico. Senza le tre risposte non si conferma. */
    @Test
    fun `AND-T21 one question for each channel`() {
        state = state.copy(alertTest = AlertTestState.Asking(emptySet()))
        shown(R.string.test_ask_title)
        fun answer(id: Int, question: Int) = compose.onAllNodesWithText(text(id))[question].performScrollTo().performClick()
        answer(R.string.answer_yes, 0)
        answer(R.string.answer_no, 1)
        missing(R.string.action_test_answer)
        answer(R.string.answer_yes, 2)
        click(R.string.action_test_answer)
        assertEquals(listOf("heard [LOCAL_AUDIO, SYSTEM_NOTIFICATION]"), calls)
        state = ui(incident()).copy(alertTest = AlertTestState.Asking(emptySet()))
        shown(R.string.critical_title)
        missing(R.string.test_ask_title)
    }

    @Test
    fun `disabling with an open risk needs a review`() {
        tab(R.string.tab_setup)
        click(R.string.action_disable)
        click(R.string.action_disable)
        state = state.copy(notice = Notice.REVIEW_BEFORE_DISABLE)
        click(R.string.action_disable_confirm)
        assertEquals(listOf("disable false", "disable true"), calls)
    }
}
