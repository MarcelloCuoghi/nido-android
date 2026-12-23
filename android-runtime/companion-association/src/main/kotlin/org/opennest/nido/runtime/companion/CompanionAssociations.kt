package org.opennest.nido.runtime.companion

import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.CompanionDeviceManager
import android.companion.DeviceFilter
import android.companion.DeviceNotAssociatedException
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi

sealed interface AssociationStep {
    /** Il sistema chiede il consenso: la schermata va aperta dall'attività visibile. */
    class ConsentNeeded(val screen: IntentSender) : AssociationStep
    data class Created(val associationId: Int) : AssociationStep

    /** Anche quando l'utente chiude la schermata o nessun dispositivo corrisponde. */
    data object Failed : AssociationStep
}

/**
 * Associazioni CDM (RFC-005 §4.1), identificate solo dal numero del sistema: nessun indirizzo esce da qui. Quel numero
 * esiste da Android 13, quindi prima la presenza non è disponibile.
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
class CompanionAssociations internal constructor(private val context: Context, private val manager: CompanionDeviceManager) {

    fun ids(): Set<Int> = manager.myAssociations.map { it.id }.toSet()

    /** [onStep] può arrivare più volte: prima il consenso, poi l'esito. Sul thread principale. */
    fun associate(filter: DeviceFilter<*>, onStep: (AssociationStep) -> Unit) {
        val request = AssociationRequest.Builder().addDeviceFilter(filter).build()
        manager.associate(
            request,
            context.mainExecutor,
            object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) = onStep(AssociationStep.ConsentNeeded(intentSender))
                override fun onAssociationCreated(associationInfo: AssociationInfo) = onStep(AssociationStep.Created(associationInfo.id))
                override fun onFailure(error: CharSequence?) = onStep(AssociationStep.Failed)
            },
        )
    }

    /** Falso se l'associazione non esiste più o il sistema rifiuta: senza osservazione non arriva nessun evento. */
    fun observe(associationId: Int): Boolean = onAssociation(associationId) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) manager.startObservingDevicePresence(request(associationId))
        else @Suppress("DEPRECATION") manager.startObservingDevicePresence(addressOf(it) ?: return false)
    }

    fun stopObserving(associationId: Int): Boolean = onAssociation(associationId) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) manager.stopObservingDevicePresence(request(associationId))
        else @Suppress("DEPRECATION") manager.stopObservingDevicePresence(addressOf(it) ?: return false)
    }

    fun forget(associationId: Int): Boolean = onAssociation(associationId) { manager.disassociate(associationId) }

    /** L'utente può togliere l'associazione dalle impostazioni in qualunque momento. */
    private inline fun onAssociation(associationId: Int, action: (AssociationInfo) -> Unit): Boolean {
        val association = manager.myAssociations.find { it.id == associationId } ?: return false
        return try {
            action(association)
            true
        } catch (_: DeviceNotAssociatedException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun request(associationId: Int) = ObservingDevicePresenceRequest.Builder().setAssociationId(associationId).build()

    private fun addressOf(association: AssociationInfo) = association.deviceMacAddress?.toString()?.uppercase()
}

/** `null` se questo telefono non offre la presenza: serve un'altra strategia di attivazione (§4.3). */
fun companionAssociations(context: Context): CompanionAssociations? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)) return null
    return context.getSystemService(CompanionDeviceManager::class.java)?.let { CompanionAssociations(context, it) }
}
