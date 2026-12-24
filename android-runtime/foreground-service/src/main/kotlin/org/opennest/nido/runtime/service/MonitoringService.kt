package org.opennest.nido.runtime.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.opennest.core.engine.EnginePhase
import org.opennest.core.engine.EngineSnapshot
import org.opennest.nido.runtime.coordinator.NotificationChannelIds
import org.opennest.nido.runtime.coordinator.ProtectionReadiness
import org.opennest.nido.runtime.coordinator.RuntimeHealthSnapshot

/** Allarmi di sistema di Nido, tutti verso [DeadlineAlarmReceiver]. */
enum class WakeAlarm { DEADLINE, LIVENESS, ALERT_TEST }

/** Ciò che il servizio usa del processo. Lo fornisce l'`Application`, che implementa [MonitoringHostProvider]. */
interface MonitoringHost {
    val health: StateFlow<RuntimeHealthSnapshot>
    val engine: StateFlow<EngineSnapshot>

    /** Il test d'avviso sta suonando: il servizio resta attivo anche senza dispositivi (RFC-005 §9.5). */
    val alertTestRunning: StateFlow<Boolean>

    /** [denied]: il sistema ha rifiutato il servizio in foreground. Diventa un blocco della prontezza (AND-T15). */
    fun onServiceStart(denied: Boolean, reason: String?)

    /**
     * Allarme di sistema, sul thread principale, forse in un processo appena avviato dall'allarme stesso. Prima di
     * ritornare deve prendere un wake lock: dopo, la CPU può sospendersi. [done] va chiamato entro 10 secondi, il limite
     * di un broadcast in foreground. [alarm] è scattato e quindi non è più impostato; gli altri possono esserlo.
     */
    fun onWakeAlarm(alarm: WakeAlarm, done: () -> Unit)
}

interface MonitoringHostProvider {
    val monitoringHost: MonitoringHost
}

/** Canali di RFC-005 §9.1. Un canale già creato non cambia: importanza e suono sono dell'utente. */
fun createNotificationChannels(context: Context) {
    fun channel(id: String, name: Int, importance: Int) = NotificationChannel(id, context.getString(name), importance)
    context.getSystemService(NotificationManager::class.java).createNotificationChannels(
        listOf(
            channel(NotificationChannelIds.MONITORING, R.string.nido_channel_monitoring, NotificationManager.IMPORTANCE_LOW),
            channel(NotificationChannelIds.SESSION, R.string.nido_channel_session, NotificationManager.IMPORTANCE_DEFAULT),
            channel(NotificationChannelIds.WARNING, R.string.nido_channel_warning, NotificationManager.IMPORTANCE_DEFAULT),
            channel(NotificationChannelIds.CRITICAL, R.string.nido_channel_critical, NotificationManager.IMPORTANCE_HIGH),
        ),
    )
}

/**
 * Servizio in foreground (RFC-005 §5). Aiuta il processo a restare attivo mentre il monitoraggio è abilitato, ma non lo
 * rende immortale (AND-003) e non possiede nulla: engine e coordinatore sono del processo.
 */
class MonitoringService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updates: Job? = null
    private val host: MonitoringHost get() = (application as MonitoringHostProvider).monitoringHost

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            startForeground(
                NOTIFICATION_ID,
                notification(textOf(host.health.value, host.engine.value, host.alertTestRunning.value)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: ForegroundServiceStartNotAllowedException) {
            return refused(e)
        } catch (e: SecurityException) {
            return refused(e) // permesso Bluetooth mancante (Android 14+)
        }
        host.onServiceStart(denied = false, reason = null)
        // Si riparte a ogni avvio: uno stop già deciso per l'avvio precedente va rivalutato.
        updates?.cancel()
        updates = scope.launch { followState(startId) }
        // Se il sistema ricrea il servizio si passa da qui con un intent nullo. Non è un ripristino garantito.
        return START_STICKY
    }

    /** Nessun nuovo tentativo dal background: produrrebbe un ciclo. Si riprova quando l'utente apre l'app. */
    private fun refused(e: Exception): Int {
        host.onServiceStart(denied = true, reason = e.javaClass.simpleName)
        stopSelf()
        return START_NOT_STICKY
    }

    /** Con [startId] lo stop non vale se nel frattempo è arrivato un altro avvio. */
    private suspend fun followState(startId: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        combine(host.health, host.engine, host.alertTestRunning) { health, engine, testing ->
            if (!testing && canStop(health, engine)) null else textOf(health, engine, testing)
        }
            .distinctUntilChanged()
            .collect { text -> if (text == null) stopSelf(startId) else manager.notify(NOTIFICATION_ID, notification(text)) }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
    }

    override fun onDestroy() {
        isRunning = false
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(text: Int): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, NotificationChannelIds.MONITORING)
            .setSmallIcon(R.drawable.nido_ic_status)
            .setContentTitle(getString(R.string.nido_notification_title))
            .setContentText(getString(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        internal const val NOTIFICATION_ID = 1

        @Volatile
        var isRunning: Boolean = false
            private set

        /**
         * Avvia il servizio se c'è un dispositivo abilitato. In M1 si chiama solo con l'app visibile (RFC-005 §4.5). Un
         * rifiuto si riporta a [host], non si propaga.
         */
        fun startIfNeeded(context: Context, host: MonitoringHost) {
            if (host.health.value.monitoredDeviceIds.isNotEmpty()) start(context, host)
        }

        /** Per il test d'avviso, dal background: lo ammette l'allarme esatto appena scattato. L'esito arriva a [host]. */
        fun startForAlertTest(context: Context, host: MonitoringHost) = start(context, host)

        private fun start(context: Context, host: MonitoringHost) {
            // Senza permesso `startForeground` fallirebbe a servizio già avviato: meglio non partire.
            if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                host.onServiceStart(denied = true, reason = "BLUETOOTH_CONNECT")
                return
            }
            try {
                context.startForegroundService(Intent(context, MonitoringService::class.java))
            } catch (e: ForegroundServiceStartNotAllowedException) {
                host.onServiceStart(denied = true, reason = e.javaClass.simpleName)
            } catch (e: SecurityException) {
                host.onServiceStart(denied = true, reason = e.javaClass.simpleName)
            }
        }
    }
}

/**
 * Il servizio si ferma solo quando nessun dispositivo è abilitato e non resta nulla da seguire (RFC-005 §5). Una
 * configurazione non leggibile dà `UNAVAILABLE`: non prova che non ci siano dispositivi. Gli incidenti del telefono
 * (percorso d'avviso) non contano: senza dispositivi non c'è nulla di cui avvisare.
 */
internal fun canStop(health: RuntimeHealthSnapshot, engine: EngineSnapshot): Boolean =
    engine.phase == EnginePhase.RUNNING &&
        health.lastRecoveryAt != null &&
        health.monitoredDeviceIds.isEmpty() &&
        health.readiness != ProtectionReadiness.UNAVAILABLE &&
        engine.sessions.isEmpty() &&
        engine.openIncidents.none { it.deviceId != null }

/** Un rischio aperto prevale sempre sulla prontezza (RFC-005 §6.1). */
internal fun textOf(health: RuntimeHealthSnapshot, engine: EngineSnapshot, testing: Boolean = false): Int = when {
    engine.openIncidents.any { it.deviceId != null } -> R.string.nido_notification_incident
    testing -> R.string.nido_notification_test
    health.readiness < ProtectionReadiness.DEGRADED -> R.string.nido_notification_unavailable
    health.readiness == ProtectionReadiness.DEGRADED -> R.string.nido_notification_degraded
    else -> R.string.nido_notification_running
}
