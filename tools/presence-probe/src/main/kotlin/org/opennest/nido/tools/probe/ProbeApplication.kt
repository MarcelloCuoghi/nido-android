package org.opennest.nido.tools.probe

import android.app.Application
import org.opennest.nido.runtime.companion.Presence
import org.opennest.nido.runtime.companion.PresenceListener
import org.opennest.nido.runtime.companion.PresenceListenerProvider
import java.io.File

class ProbeApplication : Application(), PresenceListenerProvider {
    lateinit var events: EventLog
        private set

    /** Alla comparsa prova ad avviare il servizio; alla scomparsa non lo ferma: deve reggersi da solo (AND-020). */
    override val presenceListener = PresenceListener { _, presence ->
        events.add(presence.name)
        if (presence == Presence.NEARBY || presence == Presence.CONNECTED) ProbeService.start(this)
    }

    override fun onCreate() {
        super.onCreate()
        events = EventLog(File(filesDir, "events.csv")) // prima di tutto: un evento può aver appena creato il processo
        events.add("PROCESS_START")
    }
}
