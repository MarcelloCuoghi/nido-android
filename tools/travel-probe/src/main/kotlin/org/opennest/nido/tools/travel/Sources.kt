package org.opennest.nido.tools.travel

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityRecognitionResult
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import org.opennest.nido.runtime.travel.Activity
import org.opennest.nido.runtime.travel.TravelInput
import org.opennest.nido.runtime.travel.TravelSource

/** `null` = nessuna informazione: il telefono che si inclina non dice come ci si muove. */
internal fun activityOf(type: Int, confidence: Int): Activity? = when {
    type == DetectedActivity.TILTING -> null
    confidence < MIN_CONFIDENCE -> Activity.OTHER
    type == DetectedActivity.IN_VEHICLE -> Activity.IN_VEHICLE
    type == DetectedActivity.ON_FOOT || type == DetectedActivity.WALKING || type == DetectedActivity.RUNNING -> Activity.ON_FOOT
    type == DetectedActivity.STILL -> Activity.STILL
    else -> Activity.OTHER
}

/** Senza un'incertezza dichiarata la velocità non prova nulla. Della posizione non resta niente. */
internal fun speedOf(location: Location): TravelInput.SpeedRead? =
    if (!location.hasSpeed() || !location.hasSpeedAccuracy()) null
    else TravelInput.SpeedRead(location.speed, location.speedAccuracyMetersPerSecond, location.elapsedRealtimeNanos / 1_000_000)

private const val MIN_CONFIDENCE = 60

/** Riceve letture periodiche e transizioni da Google Play services. */
class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val emit = (context.applicationContext as TravelApplication).inputs
        ActivityTransitionResult.extractResult(intent)?.transitionEvents
            ?.filter { it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER }
            ?.forEach { event ->
                activityOf(event.activityType, 100)?.let { emit(TravelInput.ActivityRead(it, event.elapsedRealTimeNanos / 1_000_000)) }
            }
        ActivityRecognitionResult.extractResult(intent)?.let { result ->
            val probable = result.mostProbableActivity
            activityOf(probable.type, probable.confidence)?.let { emit(TravelInput.ActivityRead(it, result.elapsedRealtimeMillis)) }
        }
    }
}

/** I permessi si controllano prima; se vengono tolti durante la prova il sistema termina il processo. */
@SuppressLint("MissingPermission")
class ActivitySource(private val context: Context, private val emit: (TravelInput) -> Unit) {
    private val client = ActivityRecognition.getClient(context)

    // Mutabile: i risultati li scrive Google Play services. L'intent è esplicito e il ricevitore non è esportato.
    private fun target(code: Int) = PendingIntent.getBroadcast(
        context, code, Intent(context, ActivityReceiver::class.java), PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun start() {
        val types = listOf(DetectedActivity.IN_VEHICLE, DetectedActivity.WALKING, DetectedActivity.RUNNING, DetectedActivity.STILL)
        val transitions = types.map {
            ActivityTransition.Builder().setActivityType(it).setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
        }
        val lost = { _: Exception -> emit(TravelInput.SourceLost(TravelSource.ACTIVITY)) }
        client.requestActivityUpdates(INTERVAL_MS, target(1)).addOnFailureListener(lost)
        client.requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), target(2)).addOnFailureListener(lost)
    }

    fun stop() {
        client.removeActivityUpdates(target(1))
        client.removeActivityTransitionUpdates(target(2))
    }

    private companion object {
        const val INTERVAL_MS = 10_000L
    }
}

/** GPS della piattaforma, senza Google Play services. */
@SuppressLint("MissingPermission")
class SpeedSource(context: Context, private val emit: (TravelInput) -> Unit) : LocationListener {
    private val manager = context.getSystemService(LocationManager::class.java)

    fun start() {
        if (LocationManager.GPS_PROVIDER !in manager.allProviders) return emit(TravelInput.SourceLost(TravelSource.SPEED))
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0f, this, Looper.getMainLooper())
    }

    fun stop() = manager.removeUpdates(this)

    override fun onLocationChanged(location: Location) {
        speedOf(location)?.let(emit)
    }

    override fun onProviderDisabled(provider: String) = emit(TravelInput.SourceLost(TravelSource.SPEED))
    override fun onProviderEnabled(provider: String) = Unit


    private companion object {
        const val INTERVAL_MS = 5_000L
    }
}
