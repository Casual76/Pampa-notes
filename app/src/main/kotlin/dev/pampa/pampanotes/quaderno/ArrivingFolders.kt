package dev.pampa.pampanotes.quaderno

import android.content.Context
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.withoutFolders
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Folders which are being made for notes which are coming in, as they are made. They are written before the notes: if the app dies between
 * the two, the next time the ones which are still empty, and still like that, go away.
 */
internal class ArrivingFolders(private val context: Context) {
  private val shelf get() = context.getSharedPreferences("quaderno_arriving", Context.MODE_PRIVATE)
  private var waiting: Map<String, LibraryFolder>
    get() = shelf.getString("folders", null)?.let { runCatching { Json.decodeFromString<Map<String, LibraryFolder>>(it) }.getOrNull() }.orEmpty()
    set(value) = shelf.edit(commit = true) { if (value.isEmpty()) clear() else putString("folders", Json.encodeToString(value)) }

  /** The ones of another import which could not be looked at yet are still waiting. */
  fun begin(made: Map<String, LibraryFolder>) { waiting = waiting + made }
  fun done(ids: Set<String>) { waiting = waiting - ids }

  /** [used]: the folders which have a note, or null when not every note can be read: then nobody knows, and it is asked the next time. */
  suspend fun sweep(used: () -> Set<String>?) {
    val made = waiting.ifEmpty { return }
    val there = used() ?: return
    context.libraryPreferences.updateData { it.withoutFolders(made, there) }
    done(made.keys)
  }
}
