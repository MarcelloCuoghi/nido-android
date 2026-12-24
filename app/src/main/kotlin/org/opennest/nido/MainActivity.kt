package org.opennest.nido

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.opennest.nido.runtime.coordinator.RuntimeBlocker

class MainActivity : ComponentActivity() {
    private val runtime get() = (application as NidoApplication).runtime

    /** Dopo la risposta l'attività torna in primo piano: la prontezza si ricalcola in [onResume]. */
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        // Dopo due rifiuti Android non mostra più la richiesta: restano solo le impostazioni.
        if (results.any { (name, granted) -> !granted && !shouldShowRequestPermissionRationale(name) }) openAppSettings()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        val actions = NidoActions(
            resolve = ::resolve,
            associate = { runtime.associate() },
            enable = { runtime.enable(it) },
            disable = { id, reviewed -> runtime.disable(id, reviewed) },
            acknowledge = { runtime.acknowledge(it) },
            confirmPhysicalCheck = { runtime.confirmPhysicalCheck(it) },
            clearNotice = { runtime.clearNotice() },
            startAlertTest = { runtime.startAlertTest() },
            cancelAlertTest = { runtime.cancelAlertTest() },
            answerAlertTest = { runtime.answerAlertTest(it) },
            setLoad = { id, loaded -> runtime.setLoad(id, loaded) },
            setInRange = { id, inRange -> runtime.setInRange(id, inRange) },
        )
        setContent {
            val health by runtime.health.collectAsStateWithLifecycle()
            val engine by runtime.engine.collectAsStateWithLifecycle()
            val confirmed by runtime.confirmed.collectAsStateWithLifecycle()
            val notice by runtime.notice.collectAsStateWithLifecycle()
            val simulated by runtime.simulated.collectAsStateWithLifecycle()
            val alertTest by runtime.alertTest.collectAsStateWithLifecycle()
            NidoScreen(NidoUiState(health, engine, confirmed, notice, simulated, alertTest), actions)
        }
    }

    override fun onStart() {
        super.onStart()
        runtime.appVisible.value = true
    }

    override fun onStop() {
        runtime.appVisible.value = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        runtime.onAppVisible()
    }

    /** Nido non cambia impostazioni al posto dell'utente: apre la schermata giusta. */
    private fun resolve(blocker: RuntimeBlocker) = when (blocker) {
        RuntimeBlocker.BLUETOOTH_PERMISSION_MISSING ->
            permissions.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN))
        RuntimeBlocker.NOTIFICATION_PERMISSION_MISSING ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            } else {
                openNotificationSettings()
            }
        RuntimeBlocker.CRITICAL_CHANNEL_BLOCKED, RuntimeBlocker.SECONDARY_CHANNEL_BLOCKED -> openNotificationSettings()
        RuntimeBlocker.BLUETOOTH_OFF -> open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        RuntimeBlocker.LOCATION_SERVICES_OFF -> open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        RuntimeBlocker.ALARM_VOLUME_MUTED -> open(Intent(Settings.ACTION_SOUND_SETTINGS))
        RuntimeBlocker.BATTERY_OPTIMIZATION_ACTIVE -> open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        RuntimeBlocker.EXACT_ALARM_PERMISSION_MISSING ->
            open(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", packageName, null)))
        else -> openAppSettings()
    }

    private fun openNotificationSettings() =
        open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

    private fun openAppSettings() =
        open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
