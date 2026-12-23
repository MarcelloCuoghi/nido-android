package org.opennest.nido.tools.travel

import android.Manifest.permission.ACCESS_COARSE_LOCATION
import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.ACTIVITY_RECOGNITION
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as TravelApplication
    internal lateinit var toggle: Button
    internal lateinit var marks: Map<Truth, Button>
    internal lateinit var result: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val space = (24 * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        column.addView(TextView(this).apply { textSize = 16f; setText(R.string.about) })
        toggle = Button(this).apply { setOnClickListener { toggle() } }.also(column::addView)
        val labels = mapOf(Truth.VEHICLE to R.string.vehicle, Truth.FOOT to R.string.foot, Truth.OTHER to R.string.other, Truth.STILL to R.string.still)
        marks = labels.mapValues { (truth, label) ->
            Button(this).apply {
                setText(label)
                setOnClickListener {
                    app.mark(truth)
                    showMark(truth)
                }
            }.also(column::addView)
        }
        result = TextView(this).apply { textSize = 14f; setPadding(0, space, 0, 0) }.also(column::addView)
        setContentView(ScrollView(this).apply { setPadding(space, space, space, space); addView(column) })
        scope.launch { app.running.collect(::show) }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(running: Boolean) {
        toggle.setText(if (running) R.string.stop else R.string.start)
        marks.values.forEach { it.isEnabled = running }
        // Il resoconto si legge a prova finita, quando non cambia più.
        result.text = if (running) "" else app.report()
        if (!running) showMark(null)
    }

    private fun showMark(current: Truth?) = marks.forEach { (truth, button) -> button.isSelected = truth == current; button.alpha = if (current == null || truth == current) 1f else 0.5f }

    private fun toggle() {
        if (app.running.value) {
            stopService(Intent(this, TravelService::class.java))
        } else if (TravelService.missingPermissions(this).isEmpty()) {
            start()
        } else {
            // La posizione precisa si chiede sempre insieme a quella approssimativa.
            val wanted = listOf(ACTIVITY_RECOGNITION, ACCESS_FINE_LOCATION, ACCESS_COARSE_LOCATION)
            requestPermissions((if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) wanted + POST_NOTIFICATIONS else wanted).toTypedArray(), 1)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (TravelService.missingPermissions(this).isEmpty()) start() else result.setText(R.string.permissions_missing)
    }

    private fun start() {
        if (!TravelService.start(this)) result.setText(R.string.start_refused)
    }
}
