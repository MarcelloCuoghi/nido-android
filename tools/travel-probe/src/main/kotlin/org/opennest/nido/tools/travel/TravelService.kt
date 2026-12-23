package org.opennest.nido.tools.travel

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.ACTIVITY_RECOGNITION
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.os.IBinder

/** Tiene vive le sorgenti a schermo spento. Parte solo dalla schermata visibile: la posizione è un permesso «mentre è in uso». */
class TravelService : Service() {
    private val app get() = application as TravelApplication
    private var sources: Pair<ActivitySource, SpeedSource>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW),
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_signal)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_text))
            .setOngoing(true)
            .build()
        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            if (sources == null) {
                app.begin() // prima delle sorgenti: la prima lettura non si perde
                sources = (ActivitySource(this, app.inputs) to SpeedSource(this, app.inputs)).also { (activity, speed) ->
                    activity.start()
                    speed.start()
                }
            }
        } catch (_: ForegroundServiceStartNotAllowedException) {
            stopSelf()
        } catch (_: SecurityException) {
            stopSelf()
        }
        return START_NOT_STICKY // una prova interrotta non si riprende: mancherebbe un pezzo
    }

    override fun onDestroy() {
        sources?.let { (activity, speed) ->
            activity.stop()
            speed.stop()
        }
        app.end()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "travel"

        fun missingPermissions(context: Context) =
            listOf(ACTIVITY_RECOGNITION, ACCESS_FINE_LOCATION).filter { context.checkSelfPermission(it) != PERMISSION_GRANTED }

        /** Falso se il sistema rifiuta. */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, TravelService::class.java))
            true
        } catch (_: ForegroundServiceStartNotAllowedException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
