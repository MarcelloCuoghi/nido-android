package org.opennest.nido.tools.probe

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** Stesso tipo di servizio di Nido. Il battito mostra se resta vivo, e puntuale, dopo la scomparsa (AND-T37). */
class ProbeService : Service() {
    private val events get() = (application as ProbeApplication).events
    private val handler = Handler(Looper.getMainLooper())
    private val beat = object : Runnable {
        override fun run() {
            events.add("ALIVE")
            handler.postDelayed(this, BEAT_MS)
        }
    }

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
        events.add("SERVICE_FOREGROUND")
        handler.removeCallbacks(beat)
        handler.postDelayed(beat, BEAT_MS)
        return START_NOT_STICKY // un riavvio del sistema falserebbe la misura dell'avvio per presenza
    }

    private fun denied(e: Exception): Int {
        events.add("SERVICE_DENIED ${e.javaClass.simpleName}")
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(beat)
        events.add("SERVICE_STOPPED")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "probe"
        const val BEAT_MS = 10_000L

        fun start(context: Context) {
            val events = (context.applicationContext as ProbeApplication).events
            try {
                context.startForegroundService(Intent(context, ProbeService::class.java))
            } catch (e: ForegroundServiceStartNotAllowedException) {
                events.add("SERVICE_DENIED ${e.javaClass.simpleName}")
            } catch (e: SecurityException) {
                events.add("SERVICE_DENIED ${e.javaClass.simpleName}")
            }
        }
    }
}
