package org.opennest.nido.tools.probe

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.POST_NOTIFICATIONS
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Bundle
import android.os.ParcelUuid
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.opennest.nido.runtime.companion.AssociationStep
import org.opennest.nido.runtime.companion.companionAssociations
import java.util.UUID

/** I passi della prova, uno per pulsante; ogni esito finisce nel registro. */
class MainActivity : Activity() {
    private val events get() = (application as ProbeApplication).events
    private val associations by lazy { companionAssociations(this) }
    private lateinit var history: TextView

    private val bonding = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                BluetoothDevice.BOND_BONDED -> events.add("BONDED")
                BluetoothDevice.BOND_NONE -> events.add("BOND_NONE")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val space = (24 * resources.displayMetrics.density).toInt()
        history = TextView(this).apply { textSize = 14f; setPadding(0, space, 0, 0) }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(TextView(context).apply { textSize = 16f; setText(R.string.about) })
        }
        fun button(text: Int, action: () -> Unit) = column.addView(Button(this).apply { setText(text); setOnClickListener { action() } })
        button(R.string.associate, ::associate)
        button(R.string.bond, ::bond)
        button(R.string.observe, ::observe)
        button(R.string.continuous) { ProbeService.start(this, continuous = true) }
        button(R.string.stop) { stopService(Intent(this, ProbeService::class.java)) }
        button(R.string.forget, ::forget)
        column.addView(history)
        setContentView(ScrollView(this).apply { setPadding(space, space, space, space); addView(column) })

        registerReceiver(bonding, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        events.onChange = { runOnUiThread(::showHistory) }
        showHistory()
        val missing = listOf(BLUETOOTH_CONNECT, POST_NOTIFICATIONS).filter { checkSelfPermission(it) != PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
        if (savedInstanceState == null) obey(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        obey(intent)
    }

    /** Comandi da adb (README). */
    private fun obey(intent: Intent) {
        when (intent.getStringExtra(EXTRA_DO)) {
            "continuous" -> ProbeService.start(this, continuous = true)
            "stop" -> stopService(Intent(this, ProbeService::class.java))
        }
    }

    override fun onDestroy() {
        events.onChange = {}
        unregisterReceiver(bonding)
        super.onDestroy()
    }

    private fun showHistory() {
        history.text = events.last(20).joinToString("\n")
    }

    private fun associate() {
        val available = associations ?: return events.add("CDM_UNAVAILABLE")
        val service = ScanFilter.Builder().setServiceUuid(ParcelUuid(TEST_SERVICE)).build()
        events.add("ASSOCIATION_REQUESTED")
        available.associate(BluetoothLeDeviceFilter.Builder().setScanFilter(service).build()) { step ->
            when (step) {
                is AssociationStep.ConsentNeeded -> askConsent(step.screen)
                is AssociationStep.Created -> events.add("ASSOCIATED")
                AssociationStep.Failed -> events.add("ASSOCIATION_FAILED")
            }
        }
    }

    private fun askConsent(screen: IntentSender) = try {
        @Suppress("DEPRECATION") // l'alternativa richiede AndroidX Activity, qui inutile
        startIntentSenderForResult(screen, 1, null, 0, 0, 0)
    } catch (_: IntentSender.SendIntentException) {
        events.add("ASSOCIATION_FAILED")
    }

    /**
     * L'indirizzo di un telefono che trasmette cambia: senza accoppiamento la presenza lo perde. Il modulo di Nido non
     * espone gli indirizzi, quindi qui si legge direttamente dal sistema.
     */
    @SuppressLint("MissingPermission") // gestito con SecurityException
    private fun bond() {
        val addresses = getSystemService(CompanionDeviceManager::class.java)?.myAssociations.orEmpty().mapNotNull { it.deviceMacAddress }
        if (addresses.isEmpty()) return events.add("NOT_ASSOCIATED")
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return events.add("BLUETOOTH_UNAVAILABLE")
        try {
            addresses.forEach {
                val device = adapter.getRemoteLeDevice(it.toString().uppercase(), BluetoothDevice.ADDRESS_TYPE_RANDOM)
                events.add(if (device.bondState == BluetoothDevice.BOND_BONDED) "BONDED" else if (device.createBond()) "BOND_REQUESTED" else "BOND_REFUSED")
            }
        } catch (_: SecurityException) {
            events.add("PERMISSION_MISSING")
        }
    }

    private fun observe() {
        val available = associations ?: return events.add("CDM_UNAVAILABLE")
        val ids = available.ids()
        if (ids.isEmpty()) return events.add("NOT_ASSOCIATED")
        ids.forEach { events.add(if (available.observe(it)) "OBSERVING" else "OBSERVE_FAILED") }
    }

    private fun forget() {
        stopService(Intent(this, ProbeService::class.java))
        associations?.let { a -> a.ids().forEach { a.stopObserving(it); a.forget(it) } }
        events.add("FORGOTTEN")
    }

    companion object {
        const val EXTRA_DO = "do"

        /** Servizio annunciato da `tools/test-peripheral`. */
        private val TEST_SERVICE: UUID = UUID.fromString("520c582f-1633-449b-bc40-aef97d8633b1")
    }
}
