package dev.pampa.pampanotes.quaderno

import android.content.Context
import androidx.core.content.edit

/**
 * Lotto DC · A folder goes to the trash, and comes back, one note after the other. It is written down before the first of them moves: if the app ends halfway,
 * or a note cannot be written, the ones which are still in the trash of [at] come back the next time. Without this the folder is out, half empty, and what is
 * left in the trash goes away for good after thirty days.
 */
internal class MovingFolders(context: Context) {
  data class Move(val folder: String, val at: Long)
  private val shelf = context.getSharedPreferences("quaderno_moving_folders", Context.MODE_PRIVATE)

  var waiting: Set<Move>
    get() = shelf.getStringSet(KEY, null).orEmpty().mapNotNullTo(linkedSetOf()) { line ->
      val at = line.substringBefore('|').toLongOrNull() ?: return@mapNotNullTo null
      Move(line.substringAfter('|'), at)
    }
    private set(value) = shelf.edit(commit = true) { if (value.isEmpty()) clear() else putStringSet(KEY, value.mapTo(hashSetOf()) { "${it.at}|${it.folder}" }) }

  fun begin(move: Move) { waiting = waiting + move }
  fun done(move: Move) { waiting = waiting - move }

  private companion object { const val KEY = "moves" }
}
