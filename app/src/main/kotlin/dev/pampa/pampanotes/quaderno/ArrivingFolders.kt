package dev.pampa.pampanotes.quaderno

import android.content.Context
import androidx.core.content.edit
import dev.pampa.pampanotes.core.quaderno.library.withoutEmpty
import dev.pampa.pampanotes.quaderno.library.libraryPreferences

/**
 * Folders which are being made for notes which are coming in. They are written before the notes: if the app dies between the two, the
 * next time the ones which are still empty go away.
 */
internal class ArrivingFolders(private val context: Context) {
  private val shelf get() = context.getSharedPreferences("quaderno_arriving", Context.MODE_PRIVATE)

  fun begin(ids: Set<String>) = shelf.edit(commit = true) { putStringSet("folders", ids) }
  fun done() = shelf.edit(commit = true) { clear() }

  /** [used]: the folders which have a note. It is asked only when there is something to look at. */
  suspend fun sweep(used: () -> Set<String>) {
    val ids = shelf.getStringSet("folders", null)?.toSet() ?: return
    val there = used()
    context.libraryPreferences.updateData { it.withoutEmpty(ids, there) }
    done()
  }
}
