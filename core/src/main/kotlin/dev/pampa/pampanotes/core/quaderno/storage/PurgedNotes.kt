package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.io.FileOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * L5 · La lapide di una nota tolta per sempre: quale, a quale revisione, quando. Oggi la variante è senza rete e nessuno
 * la legge; serve alla replica (SYNC.md) per propagare una cancellazione confermata invece di riportare in vita la nota
 * da un altro dispositivo.
 */
@Serializable
data class PurgedNote(val id: String, val revision: Long, val purgedAt: Long)

/** Un file di righe JSON accanto agli archivi, solo in aggiunta e forzato su disco a ogni riga. */
internal object PurgedNotes {
  private const val NAME = "purged.jsonl"
  private const val MAX_BYTES = 8L * 1024 * 1024
  private val json = Json { ignoreUnknownKeys = true }

  fun append(directory: File, note: PurgedNote) {
    require(NotebookDocument.validId(note.id) && note.revision >= 0)
    val file = File(directory, NAME)
    check(!file.exists() || file.length() < MAX_BYTES) { "Purge ledger is full" }
    FileOutputStream(file, true).use { out ->
      out.write((json.encodeToString(note) + "\n").encodeToByteArray())
      out.fd.sync()
    }
  }

  /** Una riga rovinata (un arresto a metà scrittura) si salta: le altre restano valide. */
  fun read(directory: File): List<PurgedNote> {
    val file = File(directory, NAME)
    if (!file.isFile) return emptyList()
    return file.readLines().mapNotNull { line ->
      runCatching { json.decodeFromString<PurgedNote>(line) }.getOrNull()?.takeIf { NotebookDocument.validId(it.id) }
    }
  }
}
