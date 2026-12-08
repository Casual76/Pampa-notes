package dev.pampa.pampanotes.ui.editor

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Conserva sul dispositivo il legame tra una nota e le sue copie di conflitto non ancora risolte,
 * cosi' «Decidi dopo», la chiusura dell'editor o la morte del processo non fanno sparire il confronto.
 */
interface NoteConflictLinks {
  suspend fun get(noteId: String): List<String>
  suspend fun add(noteId: String, conflictNoteId: String)
  suspend fun remove(noteId: String, conflictNoteIds: Collection<String>)
  suspend fun replace(noteId: String, conflictNoteIds: List<String>)
}

@Singleton
class SharedPrefsNoteConflictLinks @Inject constructor(
  @ApplicationContext context: Context,
) : NoteConflictLinks {

  private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  private val lock = Any()

  override suspend fun get(noteId: String): List<String> = withContext(Dispatchers.IO) {
    synchronized(lock) { readLocked(noteId) }
  }

  override suspend fun add(noteId: String, conflictNoteId: String) {
    if (noteId.isBlank() || conflictNoteId.isBlank() || noteId == conflictNoteId) return
    withContext(Dispatchers.IO) {
      synchronized(lock) {
        val updated = readLocked(noteId).filterNot { it == conflictNoteId } + conflictNoteId
        writeLocked(noteId, updated, throwOnFailure = true)
      }
    }
  }

  override suspend fun remove(noteId: String, conflictNoteIds: Collection<String>) {
    if (noteId.isBlank() || conflictNoteIds.isEmpty()) return
    val drop = conflictNoteIds.toSet()
    withContext(Dispatchers.IO) {
      synchronized(lock) {
        writeLocked(noteId, readLocked(noteId).filterNot { it in drop }, throwOnFailure = false)
      }
    }
  }

  override suspend fun replace(noteId: String, conflictNoteIds: List<String>) {
    if (noteId.isBlank()) return
    val clean = conflictNoteIds.filter { it.isNotBlank() && it != noteId }.distinct()
    withContext(Dispatchers.IO) {
      synchronized(lock) {
        writeLocked(noteId, clean, throwOnFailure = false)
      }
    }
  }

  private fun readLocked(noteId: String): List<String> {
    if (noteId.isBlank()) return emptyList()
    val raw = prefs.getString(keyOf(noteId), null) ?: return emptyList()
    return runCatching {
      val array = JSONArray(raw)
      buildList(array.length()) {
        for (i in 0 until array.length()) {
          val id = array.optString(i)
          if (id.isNotBlank()) add(id)
        }
      }.distinct()
    }.getOrDefault(emptyList())
  }

  private fun writeLocked(noteId: String, ids: List<String>, throwOnFailure: Boolean) {
    val editor = prefs.edit()
    if (ids.isEmpty()) {
      editor.remove(keyOf(noteId))
    } else {
      val array = JSONArray()
      ids.forEach { array.put(it) }
      editor.putString(keyOf(noteId), array.toString())
    }
    // Commit sincrono su Dispatchers.IO prima della transazione Room: se il commit fallisce su `add`,
    // segnala errore cosi' Room non commette una copia di conflitto priva di legame su disco.
    if (!editor.commit() && throwOnFailure) {
      throw IOException("Impossibile salvare il legame di conflitto su disco")
    }
  }

  private fun keyOf(noteId: String): String = "note:$noteId"

  private companion object {
    const val PREFS_NAME = "pampa-editor-conflicts"
  }
}

/** Implementazione in memoria per i test unitari JVM (deterministica sul TestDispatcher). */
class InMemoryNoteConflictLinks : NoteConflictLinks {
  private val links = LinkedHashMap<String, List<String>>()

  @Synchronized
  fun snapshot(noteId: String): List<String> = links[noteId].orEmpty()

  override suspend fun get(noteId: String): List<String> = snapshot(noteId)

  override suspend fun add(noteId: String, conflictNoteId: String) {
    synchronized(this) {
      if (noteId.isBlank() || conflictNoteId.isBlank() || noteId == conflictNoteId) return
      links[noteId] = links[noteId].orEmpty().filterNot { it == conflictNoteId } + conflictNoteId
    }
  }

  override suspend fun remove(noteId: String, conflictNoteIds: Collection<String>) {
    synchronized(this) {
      val drop = conflictNoteIds.toSet()
      val next = links[noteId].orEmpty().filterNot { it in drop }
      if (next.isEmpty()) links.remove(noteId) else links[noteId] = next
    }
  }

  override suspend fun replace(noteId: String, conflictNoteIds: List<String>) {
    synchronized(this) {
      val clean = conflictNoteIds.filter { it.isNotBlank() && it != noteId }.distinct()
      if (clean.isEmpty()) links.remove(noteId) else links[noteId] = clean
    }
  }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NoteConflictLinksModule {
  @Binds
  abstract fun bindNoteConflictLinks(impl: SharedPrefsNoteConflictLinks): NoteConflictLinks
}
