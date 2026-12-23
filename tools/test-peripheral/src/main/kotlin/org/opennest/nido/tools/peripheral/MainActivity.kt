package org.opennest.nido.tools.peripheral

import android.Manifest.permission.BLUETOOTH_ADVERTISE
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Una schermata, comandabile anche da adb (README). Resta accesa: con l'app in secondo piano il sistema potrebbe
 * congelare il processo e la misura sarebbe falsa, quindi uscendo la trasmissione si ferma.
 */
class MainActivity : Activity() {
    internal lateinit var peripheral: Peripheral
    internal lateinit var status: TextView
    internal lateinit var toggle: Button
    private var offAfterMs: Long? = null

    private val bluetooth = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state == BluetoothAdapter.STATE_TURNING_OFF || state == BluetoothAdapter.STATE_OFF) peripheral.bluetoothTurnedOff()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val space = (24 * resources.displayMetrics.density).toInt()
        status = TextView(this).apply { textSize = 28f; setPadding(0, space, 0, space) }
        toggle = Button(this).apply { setOnClickListener { if (transmitting()) peripheral.turnOff() else turnOn(null) } }
        val about = TextView(this).apply { textSize = 16f; setText(R.string.about) }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(space, space, space, space)
            listOf(about, status, toggle).forEach(::addView)
        }
        setContentView(column)

        val main = Handler(Looper.getMainLooper())
        val timer = Timer { delayMs, action ->
            val task = Runnable(action)
            main.postDelayed(task, delayMs)
            return@Timer { main.removeCallbacks(task) }
        }
        peripheral = Peripheral(BleRadio(this), timer, ::show)
        show(peripheral.state)
        registerReceiver(bluetooth, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        if (savedInstanceState == null) obey(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        obey(intent)
    }

    override fun onStop() {
        if (transmitting()) peripheral.turnOff()
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(bluetooth)
        super.onDestroy()
    }

    private fun obey(intent: Intent) {
        if (!intent.hasExtra(EXTRA_ON)) return
        if (!intent.getBooleanExtra(EXTRA_ON, false)) return peripheral.turnOff()
        turnOn(intent.getLongExtra(EXTRA_OFF_AFTER_MS, 0).takeIf { it > 0 })
    }

    private fun transmitting() = peripheral.state.let { it == PeripheralState.On || it == PeripheralState.Starting }

    private fun turnOn(offAfterMs: Long?) {
        val missing = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) emptyList()
        else listOf(BLUETOOTH_ADVERTISE, BLUETOOTH_CONNECT).filter { checkSelfPermission(it) != PERMISSION_GRANTED }
        if (missing.isEmpty()) return peripheral.turnOn(offAfterMs)
        this.offAfterMs = offAfterMs
        requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.isNotEmpty() && grantResults.all { it == PERMISSION_GRANTED }) peripheral.turnOn(offAfterMs)
        else peripheral.fail(PeripheralState.Failed(Failure.PERMISSION))
    }

    private fun show(state: PeripheralState) {
        // Solo lo stato: mai indirizzi o nomi. L'istante lo mette logcat.
        Log.i(TAG, if (state is PeripheralState.Failed) "FAILED ${state.failure} ${state.code}" else state.toString())
        status.text = when (state) {
            PeripheralState.Off -> getString(R.string.state_off)
            PeripheralState.Starting -> getString(R.string.state_starting)
            PeripheralState.On -> getString(R.string.state_on)
            is PeripheralState.Failed -> when (state.failure) {
                Failure.BLUETOOTH_OFF -> getString(R.string.failed_bluetooth_off)
                Failure.UNSUPPORTED -> getString(R.string.failed_unsupported)
                Failure.PERMISSION -> getString(R.string.failed_permission)
                Failure.RADIO -> getString(R.string.failed_radio, state.code)
            }
        }
        val active = state == PeripheralState.On || state == PeripheralState.Starting
        toggle.setText(if (active) R.string.turn_off else R.string.turn_on)
    }

    companion object {
        const val TAG = "TestPeripheral"
        const val EXTRA_ON = "on"
        const val EXTRA_OFF_AFTER_MS = "offAfterMs"
    }
}
