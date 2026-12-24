package org.opennest.nido.runtime.delivery

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Looper
import android.os.VibratorManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.AlarmLevel
import org.opennest.core.api.AlertIntensity
import org.opennest.core.api.DeliveryChannel
import org.opennest.core.api.DeliveryChannel.IN_APP
import org.opennest.core.api.DeliveryChannel.LOCAL_AUDIO
import org.opennest.core.api.DeliveryChannel.SYSTEM_NOTIFICATION
import org.opennest.core.api.DeliveryChannel.VIBRATION
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IncidentId
import org.opennest.core.api.IntentKind
import org.opennest.core.api.MonitoringClass
import org.opennest.core.api.ReasonCode
import org.opennest.core.api.SessionId
import org.opennest.core.engine.DeliveryUpdate
import org.opennest.nido.runtime.coordinator.NotificationChannelIds
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowSystemVibrator
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

private val device = DeviceId("dev1")

private class FakeTone : AlarmTone {
    var gain: Float? = null
    var starts = 0
    var head = 0
    var broken = false
    var gainBroken = false

    override fun start(gain: Float) {
        check(!broken) { "rotto" }
        starts++
        this.gain = gain
    }

    override fun setGain(gain: Float) {
        check(!gainBroken) { "rotto" }
        this.gain = gain
    }

    override fun position(): Int = head

    override fun stop() {
        gain = null
    }
}

@Implements(className = "android.os.SystemVibrator", isInAndroidSdk = false)
class FailingVibrator : ShadowSystemVibrator() {
    override fun recordVibratePattern(pattern: LongArray, repeat: Int) {
        check(!broken) { "rotto" }
        super.recordVibratePattern(pattern, repeat)
    }

    companion object {
        var broken = false
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 36], application = Application::class)
class PlatformAlarmDeliveryTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val audio = shadowOf(app.getSystemService(AudioManager::class.java))
    private val vibrator = shadowOf(app.getSystemService(VibratorManager::class.java).defaultVibrator)
    private val dispatcher = UnconfinedTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val tone = FakeTone()
    private val updates = mutableListOf<DeliveryUpdate>()
    private var awake = 0
    private var monitoringClass: MonitoringClass? = MonitoringClass.OCCUPANCY
    private val delivery =
        PlatformAlarmDelivery(app, scope, android.R.drawable.ic_dialog_alert, tone, { monitoringClass }, { awake++ }, dispatcher)

    @Before
    fun setUp() {
        for (id in listOf(NotificationChannelIds.CRITICAL, NotificationChannelIds.WARNING, NotificationChannelIds.SESSION)) channel(id)
        vibrator.setHasVibrator(true)
        scope.launch { delivery.updates.collect { updates += it } }
    }

    @After
    fun tearDown() = scope.cancel()

    private fun channel(id: String, importance: Int = NotificationManager.IMPORTANCE_HIGH) =
        manager.createNotificationChannel(NotificationChannel(id, id, importance))

    private fun intent(
        channel: DeliveryChannel,
        kind: IntentKind = IntentKind.ALERT,
        incident: String = "i1",
        seq: Long = 1,
        level: AlarmLevel = AlarmLevel.CRITICAL,
        intensity: AlertIntensity = AlertIntensity.NORMAL,
        continuous: Boolean = level == AlarmLevel.CRITICAL,
        reasons: Set<ReasonCode> = setOf(ReasonCode.LINK_LOST_WITH_POSITIVE_HISTORY),
        deviceId: DeviceId? = device,
    ) = AlarmIntent(
        "$incident/$seq/$channel", kind, IncidentId(incident), SessionId("s1"), deviceId, level, channel, intensity, continuous,
        0, seq, null, reasons,
    )

    private fun send(intent: AlarmIntent): DeliveryOutcome = runBlocking { delivery.execute(intent) }

    private fun shown(incident: String = "i1"): Notification? = shadowOf(manager).getNotification("incident:$incident", 2)

    private fun Notification.text() = extras.getCharSequence(Notification.EXTRA_TEXT).toString()

    // --- Audio ---

    @Test
    fun `the alarm sound runs until the stop of its incident`() {
        assertEquals(ACCEPTED, send(intent(LOCAL_AUDIO)))
        assertEquals(gainOf(AlertIntensity.NORMAL), tone.gain)
        assertEquals(AudioAttributes.USAGE_ALARM, audio.lastAudioFocusRequest.audioFocusRequest.audioAttributes.usage)
        assertEquals(ACCEPTED, send(intent(LOCAL_AUDIO, IntentKind.ALERT_STOP, seq = 2)))
        assertNull(tone.gain)
        assertTrue("il focus si restituisce", audio.lastAbandonedAudioFocusRequest != null)
        assertTrue("consegna in finestra critica", awake == 2)
    }

    @Test
    fun `ALM-017 stopping one incident never silences another`() {
        send(intent(LOCAL_AUDIO, incident = "a", intensity = AlertIntensity.MAX))
        send(intent(LOCAL_AUDIO, incident = "b"))
        assertEquals("vale l'intensità maggiore", 1f, tone.gain)
        send(intent(LOCAL_AUDIO, IntentKind.ALERT_STOP, incident = "a", seq = 2))
        assertEquals(gainOf(AlertIntensity.NORMAL), tone.gain)
        assertEquals("mai interrotto", 1, tone.starts)
        send(intent(LOCAL_AUDIO, IntentKind.ALERT_STOP, incident = "b", seq = 2))
        assertNull(tone.gain)
    }

    @Test
    fun `without audio focus it still tries to play and says it is blocked`() {
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertEquals(DeliveryOutcome(DeliveryStatus.BLOCKED, "audio-focus"), send(intent(LOCAL_AUDIO)))
        assertTrue(tone.gain != null)
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        assertEquals("la riemissione lo richiede", ACCEPTED, send(intent(LOCAL_AUDIO, seq = 2)))
        assertEquals(1, tone.starts)
    }

    @Test
    fun `losing the focus keeps the sound and is reported`() {
        send(intent(LOCAL_AUDIO))
        delivery.audio.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertTrue(updates.isEmpty())
        delivery.audio.onFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertEquals(listOf(DeliveryUpdate("i1/1/LOCAL_AUDIO", DeliveryOutcome(DeliveryStatus.FAILED, "audio-focus-lost"))), updates)
        assertTrue(tone.gain != null)
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertEquals("il focus si richiede davvero", DeliveryStatus.BLOCKED, send(intent(LOCAL_AUDIO, seq = 2)).status)
    }

    @Test
    fun `every new alarm asks for the focus again`() {
        send(intent(LOCAL_AUDIO))
        send(intent(LOCAL_AUDIO, IntentKind.ALERT_STOP, seq = 2))
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        assertEquals(DeliveryStatus.BLOCKED, send(intent(LOCAL_AUDIO, seq = 3)).status)
    }

    @Test
    fun `a failure that stops the sound is reported for every incident`() {
        send(intent(LOCAL_AUDIO, incident = "a"))
        tone.gainBroken = true
        assertEquals(DeliveryStatus.FAILED, send(intent(LOCAL_AUDIO, incident = "b")).status)
        assertEquals(listOf("a/1/LOCAL_AUDIO" to DeliveryStatus.FAILED), updates.map { it.idempotencyKey to it.outcome.status })
    }

    @Test
    fun `ENG-018 a stuck sound blocks neither the other channels nor the threads`() = runBlocking {
        val release = CountDownLatch(1)
        val stuck = object : AlarmTone by FakeTone() {
            override fun start(gain: Float) = release.await()
        }
        val single = Executors.newSingleThreadExecutor().asCoroutineDispatcher() // come l'engine, con un solo thread
        val delivery = PlatformAlarmDelivery(app, scope, android.R.drawable.ic_dialog_alert, stuck, { null }, {}, Dispatchers.IO)
        val calls = (1L..5L).map { seq -> launch(single) { delivery.execute(intent(LOCAL_AUDIO, seq = seq)) } }
        try {
            assertEquals(ACCEPTED, withTimeout(5_000) { withContext(single) { delivery.execute(intent(VIBRATION)) } })
            withTimeout(5_000) { calls.drop(1).forEach { it.cancelAndJoin() } }
        } finally {
            release.countDown()
            calls.forEach { it.join() }
            single.close()
        }
    }

    @Test
    fun `a failed or interrupted sound is reported and starts again on request`() {
        tone.broken = true
        assertEquals(DeliveryStatus.FAILED, send(intent(LOCAL_AUDIO)).status)
        tone.broken = false
        assertEquals(ACCEPTED, send(intent(LOCAL_AUDIO, seq = 2)))
        repeat(4) {
            tone.head += 1_000
            scope.advanceTimeBy(1_500)
        }
        assertTrue("avanza: nessun guasto", updates.isEmpty())
        scope.advanceTimeBy(6_000)
        assertEquals(listOf("audio-stopped"), updates.map { it.outcome.failureCode })
        assertEquals(ACCEPTED, send(intent(LOCAL_AUDIO, seq = 3)))
        assertEquals(2, tone.starts)
    }

    // --- Vibrazione ---

    @Test
    fun `ALM-017 vibration is shared and a short one never replaces the alarm`() {
        assertEquals(ACCEPTED, send(intent(VIBRATION, incident = "a")))
        assertTrue(vibrator.repeat >= 0)
        val path = intent(VIBRATION, incident = "p", level = AlarmLevel.WARNING, deviceId = null)
        assertEquals(ACCEPTED, send(path))
        assertTrue("resta quella continua", vibrator.repeat >= 0)
        send(intent(VIBRATION, incident = "b"))
        send(intent(VIBRATION, IntentKind.ALERT_STOP, incident = "a", seq = 2))
        assertFalse(vibrator.isCancelled)
        send(intent(VIBRATION, IntentKind.ALERT_STOP, incident = "b", seq = 2))
        assertTrue(vibrator.isCancelled)
        send(path.copy(intentSeq = 2))
        assertEquals("breve", -1, vibrator.repeat)
    }

    @Test
    fun `a phone without vibrator is blocked`() {
        vibrator.setHasVibrator(false)
        assertEquals(DeliveryStatus.BLOCKED, send(intent(VIBRATION)).status)
        val path = intent(VIBRATION, incident = "p", level = AlarmLevel.WARNING, deviceId = null)
        assertEquals("nemmeno quella breve", DeliveryStatus.BLOCKED, send(path).status)
    }

    private fun screenOff() {
        app.getSystemService(VibratorManager::class.java).defaultVibrator.cancel()
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun screenReceivers() =
        shadowOf(app).registeredReceivers.count { it.intentFilter.hasAction(Intent.ACTION_SCREEN_OFF) }

    @Test
    fun `every alarm renews its vibration and leaves nothing behind`() {
        repeat(2) { round ->
            send(intent(VIBRATION, incident = "i$round"))
            send(intent(VIBRATION, incident = "other$round")) // non raddoppia il rinnovo
            send(intent(VIBRATION, IntentKind.ALERT_STOP, incident = "other$round", seq = 2))
            assertEquals(1, screenReceivers())
            screenOff()
            scope.advanceTimeBy(AlarmVibration.AFTER_SCREEN_OFF_MS + 1)
            assertTrue("allarme $round", vibrator.isVibrating)
            screenOff()
            send(intent(VIBRATION, IntentKind.ALERT_STOP, incident = "i$round", seq = 2))
            scope.advanceTimeBy(AlarmVibration.REPEAT_MS * 2)
            assertFalse("fermato prima del rinnovo", vibrator.isVibrating)
            assertEquals(0, screenReceivers())
        }
    }

    @Test
    @Config(shadows = [FailingVibrator::class])
    fun `a vibration that stops working is reported`() {
        send(intent(VIBRATION, incident = "a"))
        send(intent(VIBRATION, incident = "b"))
        FailingVibrator.broken = true
        try {
            scope.advanceTimeBy(AlarmVibration.REPEAT_MS + 1)
            assertEquals(
                setOf("a/1/VIBRATION" to DeliveryStatus.FAILED, "b/1/VIBRATION" to DeliveryStatus.FAILED),
                updates.map { it.idempotencyKey to it.outcome.status }.toSet(),
            )
            val path = intent(VIBRATION, incident = "p", level = AlarmLevel.WARNING, deviceId = null)
            assertEquals(DeliveryStatus.FAILED, send(path).status)
        } finally {
            FailingVibrator.broken = false
        }
    }

    /** In AOSP il tasto di accensione annulla le vibrazioni delle app, anche d'allarme. */
    @Test
    fun `the alarm vibration comes back after the screen goes off`() {
        send(intent(VIBRATION))
        val before = awake
        screenOff()
        assertFalse(vibrator.isVibrating)
        assertTrue("la CPU resta sveglia", awake > before)
        scope.advanceTimeBy(AlarmVibration.AFTER_SCREEN_OFF_MS + 1)
        assertTrue(vibrator.isVibrating)

        app.getSystemService(VibratorManager::class.java).defaultVibrator.cancel() // annullata senza alcun evento
        scope.advanceTimeBy(AlarmVibration.REPEAT_MS)
        assertTrue(vibrator.isVibrating)

        send(intent(VIBRATION, IntentKind.ALERT_STOP, seq = 2))
        screenOff()
        scope.advanceTimeBy(AlarmVibration.REPEAT_MS * 2)
        assertFalse("dopo lo stop non riparte", vibrator.isVibrating)
    }

    // --- Notifiche ---

    @Test
    fun `an incident keeps one notification until its stop`() {
        send(intent(SYSTEM_NOTIFICATION))
        val critical = shown()!!
        assertEquals(NotificationChannelIds.CRITICAL, critical.channelId)
        assertEquals(Notification.CATEGORY_ALARM, critical.category)
        assertEquals(app.getString(R.string.nido_alert_lost_pad), critical.text())
        assertEquals(app.getString(R.string.nido_alert_experimental), critical.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))

        manager.cancelAll() // rimossa: l'aggiornamento la ricrea
        send(intent(SYSTEM_NOTIFICATION, IntentKind.ALERT_UPDATE, seq = 2, reasons = setOf(ReasonCode.OCCUPANCY_OBSERVED)))
        assertEquals(app.getString(R.string.nido_alert_pending), shown()!!.text())
        send(intent(SYSTEM_NOTIFICATION, incident = "i2", level = AlarmLevel.WARNING))
        send(intent(SYSTEM_NOTIFICATION, IntentKind.ALERT_STOP, seq = 3))
        assertNull(shown())
        assertEquals(NotificationChannelIds.WARNING, shown("i2")!!.channelId)
    }

    @Test
    fun `AND-T06 AND-T07 a blocked notification is declared and does not stop the sound`() {
        channel("other")
        manager.deleteNotificationChannel(NotificationChannelIds.CRITICAL)
        assertEquals(DeliveryOutcome(DeliveryStatus.BLOCKED, "notification-channel"), send(intent(SYSTEM_NOTIFICATION)))
        shadowOf(manager).setNotificationsEnabled(false)
        assertEquals(DeliveryOutcome(DeliveryStatus.BLOCKED, "notification-permission"), send(intent(SYSTEM_NOTIFICATION, seq = 2)))
        assertNull(shown())
        assertEquals(ACCEPTED, send(intent(LOCAL_AUDIO)))
        assertEquals(ACCEPTED, send(intent(VIBRATION)))
        assertEquals(ACCEPTED, send(intent(IN_APP)))
    }

    @Test
    fun `the session confirmation is a notification and a short vibration`() {
        val confirmation = intent(SYSTEM_NOTIFICATION, IntentKind.SESSION_CONFIRMATION, level = AlarmLevel.INFO).copy(incidentId = null)
        assertEquals(ACCEPTED, send(confirmation))
        assertEquals(NotificationChannelIds.SESSION, shadowOf(manager).getNotification("session:dev1", 2).channelId)
        assertEquals(ACCEPTED, send(confirmation.copy(channel = VIBRATION)))
        assertEquals(-1, vibrator.repeat)
        send(intent(SYSTEM_NOTIFICATION, incident = "i9"))
        assertNull("mai accanto a un avviso", shadowOf(manager).getNotification("session:dev1", 2))
    }

    @Test
    fun `only updates stay silent`() {
        fun once() = shown()!!.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        send(intent(SYSTEM_NOTIFICATION))
        assertFalse(once())
        send(intent(SYSTEM_NOTIFICATION, IntentKind.ALERT_UPDATE, seq = 2))
        assertTrue(once())
    }

    @Test
    fun `texts follow the class and never claim a presence from a clip`() {
        fun body(vararg reasons: ReasonCode, level: AlarmLevel = AlarmLevel.CRITICAL, of: MonitoringClass?) =
            textOf(intent(SYSTEM_NOTIFICATION, level = level, reasons = reasons.toSet()), of).body
        val lost = ReasonCode.LINK_LOST_WITH_POSITIVE_HISTORY
        assertEquals(R.string.nido_alert_lost_clip, body(lost, of = MonitoringClass.RESTRAINT))
        assertEquals(R.string.nido_alert_lost, body(lost, of = null))
        assertEquals(R.string.nido_alert_hardware, body(ReasonCode.HARDWARE_ALARM, of = MonitoringClass.OCCUPANCY))
        val transit = body(ReasonCode.LINK_LOST_IN_TRANSIT, level = AlarmLevel.WARNING, of = MonitoringClass.RESTRAINT)
        assertEquals(R.string.nido_alert_transit_clip, transit)
        val radio = body(ReasonCode.RADIO_OFF, ReasonCode.BATTERY_LOW, level = AlarmLevel.WARNING, of = MonitoringClass.OCCUPANCY)
        assertEquals(R.string.nido_alert_radio_off, radio)
        val stale = body(ReasonCode.OBSERVATION_STALE, ReasonCode.BATTERY_LOW, level = AlarmLevel.WARNING, of = MonitoringClass.OCCUPANCY)
        assertEquals("la batteria non nasconde un monitoraggio fermo", R.string.nido_alert_degraded_battery, stale)
        val battery = body(ReasonCode.OCCUPANCY_OBSERVED, ReasonCode.BATTERY_LOW, level = AlarmLevel.WARNING, of = MonitoringClass.OCCUPANCY)
        assertEquals(R.string.nido_alert_battery, battery)
        for (field in R.string::class.java.fields.filter { it.name.startsWith("nido_alert_") }) {
            val text = app.getString(field.getInt(null)).lowercase()
            for (word in listOf("abbandon", "sicur", "garanti", "certific", "omolog")) assertFalse("${field.name}: $word", word in text)
        }
    }

    // --- Ordine e cancellazione ---

    /** AND-T21: chi sente la prova non deve crederla un allarme vero. */
    @Test
    fun `the alert test says it is one`() {
        val test = ALERT_TEST_INCIDENT.value
        send(intent(SYSTEM_NOTIFICATION, incident = test, deviceId = null, reasons = emptySet()))
        val shown = shown(test)!!
        assertEquals(NotificationChannelIds.CRITICAL, shown.channelId)
        assertEquals(app.getString(R.string.nido_alert_title_test), shown.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(app.getString(R.string.nido_alert_test), shown.text())
    }

    @Test
    fun `ENG-018 an older intent never wins`() {
        send(intent(LOCAL_AUDIO, IntentKind.ALERT_STOP, seq = 5))
        assertEquals(DeliveryOutcome(DeliveryStatus.UNKNOWN, "superseded"), send(intent(LOCAL_AUDIO, seq = 4)))
        assertNull(tone.gain)
        send(intent(LOCAL_AUDIO, seq = 6))
        assertEquals("stessa chiave: si riesegue", ACCEPTED, send(intent(LOCAL_AUDIO, seq = 6)))
        send(intent(LOCAL_AUDIO, IntentKind.ALERT_STOP, seq = 5))
        assertTrue("un vecchio stop non zittisce", tone.gain != null)
        assertEquals("gli altri canali hanno il proprio ordine", ACCEPTED, send(intent(VIBRATION, seq = 1)))
    }

    @Test
    fun `ENG-018 a cancelled call does not start the sound`() = runBlocking {
        val job = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            cancel()
            delivery.execute(intent(LOCAL_AUDIO))
        }
        job.join()
        assertEquals(0, tone.starts)
    }

    @Test
    fun `the generated sound loops without clicks`() {
        val samples = alarmSamples()
        assertEquals(SAMPLE_RATE * 16 / 10, samples.size)
        assertTrue(samples.maxOf { it.toInt() } > 30_000)
        assertEquals(0, samples.first().toInt())
        assertEquals(0, samples.last().toInt())
        assertTrue(samples.toList().zipWithNext { a, b -> kotlin.math.abs(a - b) }.max() < 6_000)
    }

    @Test
    fun `the real player starts, changes gain and stops`() {
        val real = LoopingTone()
        var written = 0
        ShadowAudioTrack.addAudioDataListener { _, data, _ -> written += data.size }
        real.start(0.5f)
        assertEquals(alarmSamples().size * 2, written)
        real.setGain(1f)
        real.stop()
        real.start(1f)
        real.stop()
    }
}
