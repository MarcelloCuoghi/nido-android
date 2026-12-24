package org.opennest.nido.runtime.coordinator

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Canali di notifica (RFC-005 §9.1). Un canale non ancora creato conta come bloccato: non può consegnare nulla. */
object NotificationChannelIds {
    const val MONITORING: String = "nido.monitoring"
    const val SESSION: String = "nido.session"
    const val WARNING: String = "nido.warning"
    const val CRITICAL: String = "nido.critical"
}

/**
 * Stato del telefono (RFC-005 §6). Una sola istanza per processo: gli ascoltatori restano registrati per tutta la sua vita.
 *
 * Il contesto di viaggio ha un esito fisso finché manca la parte che lo risolve (M2). L'esito del test d'avviso arriva da
 * [alertTestPassed]: quando cambia si chiama [refresh]. La batteria del telefono non si controlla: la soglia si fissa in M5 (§8.4). I servizi di
 * localizzazione contano solo durante l'associazione CDM (M2).
 */
class AndroidPlatformStatus(
    context: Context,
    private val alertTestPassed: () -> Boolean = { false },
    /** Il sistema ha rifiutato il servizio in foreground (AND-T15): senza, il processo può fermarsi in ogni momento. */
    private val serviceDenied: () -> Boolean = { false },
) : PlatformStatus {
    private val context = context.applicationContext
    private val mutableBlockers = MutableStateFlow(read())
    override val blockers: StateFlow<Set<RuntimeBlocker>> = mutableBlockers.asStateFlow()

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = refresh()
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
            addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_GROUP_BLOCK_STATE_CHANGED)
            // Arriva solo alla concessione: alla revoca il sistema ferma l'app (§8.2).
            addAction(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
        }
        // `EXPORTED`: il Bluetooth è un'app privilegiata, e i suoi broadcast non arrivano a un ricevitore non esportato.
        // Sono azioni riservate al sistema, e il contenuto dell'intent non si usa: si rilegge lo stato.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            this.context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @SuppressLint("UnspecifiedRegisterReceiverFlag") // il flag esiste da API 33
            this.context.registerReceiver(receiver, filter)
        }
        refresh() // un cambiamento tra la prima lettura e la registrazione non va perso
    }

    @Synchronized
    override fun refresh() {
        mutableBlockers.value = read()
    }

    private fun read(): Set<RuntimeBlocker> = buildSet {
        fun check(ok: Boolean, blocker: RuntimeBlocker) {
            if (!ok) add(blocker)
        }
        check(isRadioOn(), RuntimeBlocker.BLUETOOTH_OFF)
        check(
            granted(Manifest.permission.BLUETOOTH_CONNECT) && granted(Manifest.permission.BLUETOOTH_SCAN),
            RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING,
        )

        val notifications = service(NotificationManager::class.java)
        check(notifications.areNotificationsEnabled(), RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING)
        check(notifications.canShow(NotificationChannelIds.CRITICAL), RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED)
        check(
            notifications.canShow(NotificationChannelIds.SESSION) && notifications.canShow(NotificationChannelIds.WARNING),
            RuntimeBlocker.SECONDARY_CHANNEL_BLOCKED,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            check(notifications.canUseFullScreenIntent(), RuntimeBlocker.FULL_SCREEN_INTENT_UNAVAILABLE)
        }

        check(service(AlarmManager::class.java).canScheduleExactAlarms(), RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING)
        check(
            !service(ActivityManager::class.java).isBackgroundRestricted && !serviceDenied(),
            RuntimeBlocker.BACKGROUND_RESTRICTED,
        )
        check(
            service(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
            RuntimeBlocker.BATTERY_OPTIMIZATION_ACTIVE,
        )
        check(context.packageManager.isAutoRevokeWhitelisted, RuntimeBlocker.UNUSED_APP_RESTRICTIONS_ACTIVE)
        check(service(AudioManager::class.java).getStreamVolume(AudioManager.STREAM_ALARM) > 0, RuntimeBlocker.ALARM_VOLUME_MUTED)
        check(alertTestPassed(), RuntimeBlocker.ALERT_TEST_NOT_PASSED)
        add(RuntimeBlocker.TRAVEL_CONTEXT_UNAVAILABLE)
    }

    /** Durante lo spegnimento è già spento: non si aspettano i callback GATT (AND-018). */
    private fun isRadioOn(): Boolean = service(BluetoothManager::class.java).adapter?.state == BluetoothAdapter.STATE_ON

    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun <T> service(type: Class<T>): T = context.getSystemService(type)

    private fun NotificationManager.canShow(id: String): Boolean {
        val channel = getNotificationChannel(id) ?: return false
        val group = channel.group?.let(::getNotificationChannelGroup)
        return channel.importance != NotificationManager.IMPORTANCE_NONE && group?.isBlocked != true
    }
}
