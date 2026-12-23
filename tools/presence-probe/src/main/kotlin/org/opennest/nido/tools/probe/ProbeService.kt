package org.opennest.nido.tools.probe

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager

/**
 * Stesso tipo di servizio di Nido, in due modalità (RFC-005 §4.5): avviato dalla presenza (A) o continuo (B). Il battito
 * mostra se resta vivo: a CPU sospesa si ferma, e il vuoto nel registro è la misura.
 */
class ProbeService : Service() {
    private val events get() = (application as ProbeApplication).events
    private val handler = Handler(Looper.getMainLooper())
    private var continuous = false
    private val link by lazy { PersistentLink(this, events::add) }
    private val beat = object : Runnable {
        override fun run() {
            events.add("ALIVE ${batteryPercent()}% ${powerState()}")
            handler.postDelayed(this, beatMs)
        }
    }
    private val beatMs get() = if (continuous) CONTINUOUS_BEAT_MS else BEAT_MS

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_signal)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .build()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW),
        )
        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            return denied(e)
        } catch (e: SecurityException) {
            return denied(e)
        }
        // Un intent nullo arriva solo quando il sistema ricrea il servizio, e succede solo al continuo.
        val wasContinuous = continuous
        continuous = continuous || intent == null || intent.getBooleanExtra(EXTRA_CONTINUOUS, false)
        events.add(if (intent == null) "SERVICE_RECREATED" else if (continuous) "SERVICE_CONTINUOUS" else "SERVICE_FOREGROUND")
        if (continuous && !wasContinuous) link.open()
        handler.removeCallbacks(beat)
        handler.post(beat)
        // Nella modalità A un riavvio del sistema falserebbe la misura dell'avvio per presenza.
        return if (continuous) START_STICKY else START_NOT_STICKY
    }

    private fun denied(e: Exception): Int {
        events.add("SERVICE_DENIED ${e.javaClass.simpleName}")
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(beat)
        if (continuous) link.close()
        events.add("SERVICE_STOPPED")
        super.onDestroy()
    }

    private fun batteryPercent() = getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    private fun powerState(): String {
        val power = getSystemService(PowerManager::class.java)
        return if (power.isInteractive) "SCREEN_ON" else if (power.isDeviceIdleMode) "DOZE" else "SCREEN_OFF"
    }

    companion object {
        private const val CHANNEL = "probe"
        const val BEAT_MS = 10_000L
        const val CONTINUOUS_BEAT_MS = 60_000L
        private const val EXTRA_CONTINUOUS = "continuous"

        fun start(context: Context, continuous: Boolean = false) {
            val events = (context.applicationContext as ProbeApplication).events
            try {
                context.startForegroundService(Intent(context, ProbeService::class.java).putExtra(EXTRA_CONTINUOUS, continuous))
            } catch (e: ForegroundServiceStartNotAllowedException) {
                events.add("SERVICE_DENIED ${e.javaClass.simpleName}")
            } catch (e: SecurityException) {
                events.add("SERVICE_DENIED ${e.javaClass.simpleName}")
            }
        }
    }
}
