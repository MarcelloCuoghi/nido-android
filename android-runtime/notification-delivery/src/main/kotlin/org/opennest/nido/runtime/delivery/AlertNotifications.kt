package org.opennest.nido.runtime.delivery

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import org.opennest.core.api.AlarmIntent
import org.opennest.core.api.DeliveryOutcome
import org.opennest.core.api.DeliveryStatus
import org.opennest.core.api.DeviceId
import org.opennest.core.api.IntentKind
import org.opennest.core.api.MonitoringClass
import org.opennest.nido.runtime.coordinator.NotificationChannelIds

/** Una sola conferma per dispositivo: la sessione successiva la sostituisce. */
internal fun sessionOwner(id: DeviceId): String = "session:${id.value}"

/** Una notifica per incidente: ogni aggiornamento la ripubblica con lo stesso identificativo, anche se rimossa (§9.1). */
internal class AlertNotifications(private val context: Context, private val icon: Int) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun show(owner: String, intent: AlarmIntent, monitoringClass: MonitoringClass?): DeliveryOutcome {
        val channel = when {
            intent.kind == IntentKind.SESSION_CONFIRMATION -> NotificationChannelIds.SESSION
            intent.level.isCritical -> NotificationChannelIds.CRITICAL
            else -> NotificationChannelIds.WARNING
        }
        if (!manager.areNotificationsEnabled()) return blocked("notification-permission")
        if (!isOpen(channel)) return blocked("notification-channel")
        // «Avviato» accanto a un avviso dello stesso dispositivo confonderebbe.
        if (intent.kind == IntentKind.ALERT) intent.deviceId?.let { remove(sessionOwner(it)) }
        manager.notify(owner, NOTIFICATION_ID, build(channel, intent, textOf(intent, monitoringClass)))
        return ACCEPTED
    }

    fun remove(owner: String) = manager.cancel(owner, NOTIFICATION_ID)

    private fun blocked(code: String) = DeliveryOutcome(DeliveryStatus.BLOCKED, code)

    private fun isOpen(id: String): Boolean {
        val channel = manager.getNotificationChannel(id) ?: return false
        val group = channel.group?.let(manager::getNotificationChannelGroup)
        return channel.importance != NotificationManager.IMPORTANCE_NONE && group?.isBlocked != true
    }

    private fun build(channel: String, intent: AlarmIntent, text: AlertText): Notification {
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        val session = intent.kind == IntentKind.SESSION_CONFIRMATION
        val body = context.getString(text.body)
        return Notification.Builder(context, channel)
            .setSmallIcon(icon)
            .setContentTitle(context.getString(text.title))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setSubText(context.getString(R.string.nido_alert_experimental))
            .setContentIntent(open)
            .setCategory(if (intent.level.isCritical) Notification.CATEGORY_ALARM else Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC) // nessun dato personale: deve leggersi a schermo bloccato
            .setOngoing(!session)
            .setAutoCancel(session)
            .setShowWhen(true)
            .apply { if (session) setTimeoutAfter(SESSION_SHOWN_MS) } // descrive un istante, non lo stato attuale
            .setOnlyAlertOnce(intent.kind == IntentKind.ALERT_UPDATE)
            .build()
    }

    private companion object {
        /** Distinto dalla notifica del servizio; gli incidenti si distinguono per tag. */
        const val NOTIFICATION_ID = 2
        const val SESSION_SHOWN_MS = 10 * 60_000L
    }
}
