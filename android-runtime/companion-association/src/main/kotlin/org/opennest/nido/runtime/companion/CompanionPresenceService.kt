package org.opennest.nido.runtime.companion

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Che cosa dice il sistema della vicinanza radio. **Non è mai una lettura del seggiolino**: [GONE] arriva in ritardo e
 * non significa «vuoto» (RFC-005 §4.1).
 */
enum class Presence { NEARBY, GONE, CONNECTED, DISCONNECTED }

fun interface PresenceListener {
    /** Sul thread principale. Il processo può essere appena nato: non si presume nulla di già pronto. */
    fun onPresence(associationId: Int, presence: Presence)
}

/** Lo implementa l'`Application`. */
interface PresenceListenerProvider {
    val presenceListener: PresenceListener
}

/**
 * Riceve la presenza CDM. Serve solo a far partire il monitoraggio: il percorso d'allarme non dipende da questo servizio,
 * che il sistema scollega proprio quando il dispositivo scompare (AND-020).
 */
class CompanionPresenceService : CompanionDeviceService() {
    private val listener get() = (application as PresenceListenerProvider).presenceListener

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        val presence = when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED -> Presence.NEARBY
            DevicePresenceEvent.EVENT_BLE_DISAPPEARED -> Presence.GONE
            DevicePresenceEvent.EVENT_BT_CONNECTED -> Presence.CONNECTED
            DevicePresenceEvent.EVENT_BT_DISCONNECTED -> Presence.DISCONNECTED
            else -> return
        }
        if (event.associationId != DevicePresenceEvent.NO_ASSOCIATION) listener.onPresence(event.associationId, presence)
    }

    // Android 13–15. Da 16 vale solo l'evento qui sopra: contarli entrambi darebbe ogni comparsa due volte.

    @Deprecated("Sostituito da onDevicePresenceEvent in Android 16")
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceAppeared(associationInfo: AssociationInfo) = legacy(associationInfo, Presence.NEARBY)

    @Deprecated("Sostituito da onDevicePresenceEvent in Android 16")
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) = legacy(associationInfo, Presence.GONE)

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun legacy(association: AssociationInfo, presence: Presence) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) listener.onPresence(association.id, presence)
    }
}
