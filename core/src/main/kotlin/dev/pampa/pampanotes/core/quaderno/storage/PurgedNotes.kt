package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * L5 · La lapide di una nota tolta per sempre: quale, a quale revisione, quando.
 * Serve alla replica (SYNC.md) per propagare una cancellazione confermata invece di riportare in vita la nota
 * da un altro dispositivo.
 */
@Serializable
data class PurgedNote(val id: String, val revision: Long, val purgedAt: Long)

/** Un file di righe JSON accanto agli archivi, solo in aggiunta con compattazione atomica prima del limite massimo. */
internal object PurgedNotes {
  private const val NAME = "purged.jsonl"
  private const val MAX_BYTES = 8L * 1024 * 1024
  private const val COMPACT_THRESHOLD = 4L * 1024 * 1024
  private val json = Json { ignoreUnknownKeys = true }

  fun append(directory: File, note: PurgedNote) {
    require(NotebookDocument.validId(note.id) && note.revision >= 0)
    val file = File(directory, NAME)
    if (file.exists() && file.length() >= COMPACT_THRESHOLD) compact(directory)
    check(!file.exists() || file.length() < MAX_BYTES) { "Purge ledger is full" }
    FileOutputStream(file, true).use { out ->
      out.write((json.encodeToString(note) + "\n").encodeToByteArray())
      out.fd.sync()
    }
  }

  /**
   * Q9c · Compatta atomicamente `purged.jsonl` deduplicando per `id` (mantiene la revisione/timestamp più alta),
   * scartando eventuali righe corrotte e opzionalmente potando voci più vecchie di [dropOlderThan].
   */
  fun compact(
    directory: File,
    dropOlderThan: Long? = null,
    keepIds: Set<String> = emptySet(),
  ): List<PurgedNote> {
    val file = File(directory, NAME)
    if (!file.isFile) return emptyList()
    val byId = LinkedHashMap<String, PurgedNote>()
    for (entry in read(directory)) {
      val prior = byId[entry.id]
      if (prior == null || entry.revision > prior.revision ||
        (entry.revision == prior.revision && entry.purgedAt >= prior.purgedAt)
      ) {
        byId[entry.id] = entry
      }
    }
    val kept = byId.values.filter { entry ->
      dropOlderThan == null || entry.purgedAt >= dropOlderThan || entry.id in keepIds
    }
    val next = File(directory, "$NAME.next")
    try {
      FileOutputStream(next).use { out ->
        for (entry in kept) {
          out.write((json.encodeToString(entry) + "\n").encodeToByteArray())
        }
        out.fd.sync()
      }
      try {
        Files.move(next.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
      } catch (_: Exception) {
        Files.move(next.toPath(), file.toPath(), REPLACE_EXISTING)
      }
      runCatching { FileChannel.open(directory.toPath(), READ).use { it.force(true) } }
    } finally {
      if (next.exists()) next.delete()
    }
    return kept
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
