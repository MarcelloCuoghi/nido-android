package org.opennest.nido.runtime.recovery

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Scrittura completa o assente, anche se il telefono si spegne: file temporaneo, `fsync`, rinomina. */
internal fun writeDurably(target: File, text: String) {
    val temporary = File(target.path + ".tmp")
    FileOutputStream(temporary).use {
        it.write(text.toByteArray())
        it.fd.sync()
    }
    Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

/**
 * Esiste da quando è stato salvato il primo stato e non si cancella mai. Contiene il riferimento diagnostico
 * dell'ultima perdita. Se c'è ma il contenuto non si legge, vale comunque come «uno stato è esistito».
 */
internal class StateMarker(private val file: File) {
    fun exists(): Boolean = file.exists()

    fun diagnosticRef(): String = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() } ?: "state-missing"

    fun ensure(ref: String) {
        // Un guasto qui non annulla un commit riuscito: si riprova al prossimo.
        if (!exists()) {
            val _ = runCatching { write(ref) }
        }
    }

    fun write(ref: String) {
        file.parentFile?.mkdirs()
        writeDurably(file, ref)
    }
}

/** Conserva i database illeggibili più recenti; contengono dati di stato e non escono mai dall'app da soli. */
internal class Quarantine(private val directory: File, private val keep: Int = 3) {
    private fun entries(): List<Pair<Int, File>> =
        directory.listFiles().orEmpty().mapNotNull { f -> f.name.removePrefix(PREFIX).toIntOrNull()?.let { it to f } }
            .sortedBy { it.first }

    fun nextRef(): String = PREFIX + ((entries().lastOrNull()?.first ?: 0) + 1)

    fun move(database: File, ref: String) {
        val target = File(directory, ref)
        if (!target.isDirectory && !target.mkdirs()) throw IOException("quarantena non disponibile")
        // Prima i file ausiliari: senza il database non hanno effetto, il contrario potrebbe alterarne uno nuovo.
        for (suffix in listOf("-journal", "-wal", "-shm", "")) {
            val source = File(database.path + suffix)
            if (source.exists()) Files.move(source.toPath(), File(target, source.name).toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
        entries().dropLast(keep).forEach { (_, old) -> old.deleteRecursively() }
    }

    private companion object {
        const val PREFIX = "unreadable-"
    }
}
