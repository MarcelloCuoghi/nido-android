package org.opennest.nido

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val runtime get() = (application as NidoApplication).runtime

    /** Dopo la risposta l'attività torna in primo piano: la prontezza si ricalcola in [onResume]. */
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val health by runtime.health.collectAsStateWithLifecycle()
            val engine by runtime.engine.collectAsStateWithLifecycle()
            val confirmed by runtime.confirmed.collectAsStateWithLifecycle()
            val notice by runtime.notice.collectAsStateWithLifecycle()
            NidoScreen(
                health, engine, confirmed, notice,
                NidoActions(
                    askPermissions = { permissions.launch(requested()) },
                    associate = { runtime.associate() },
                    enable = { runtime.enable(it) },
                    disable = { id, reviewed -> runtime.disable(id, reviewed) },
                    setLoad = runtime::setLoad,
                    setInRange = runtime::setInRange,
                ),
            )
        }
    }

    override fun onResume() {
        super.onResume()
        runtime.onAppVisible()
    }

    private fun requested(): Array<String> = buildList {
        add(Manifest.permission.BLUETOOTH_CONNECT)
        add(Manifest.permission.BLUETOOTH_SCAN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
}
