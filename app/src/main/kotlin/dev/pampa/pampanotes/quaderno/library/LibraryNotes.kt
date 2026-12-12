package dev.pampa.pampanotes.quaderno.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import kotlinx.coroutines.CancellationException
import dev.pampa.pampanotes.core.quaderno.storage.IncompleteSearch

internal sealed interface LibraryAction {
  data class Move(val folderId: String) : LibraryAction
  data class Pin(val enabled: Boolean) : LibraryAction
  data object Duplicate : LibraryAction
  data object Trash : LibraryAction
  data object Restore : LibraryAction
}

internal enum class LibraryView { Folder, Favorites, Trash }

internal class LibraryNotes(private val all: List<NoteInfo>) {
  val active = all.filter { it.trashedAt == null }

  fun counts(library: LibraryPreferences): Map<String, Int> =
    (active.map { it.folderId } + library.folders.values.map { it.parentId }).groupingBy { it }.eachCount()

  fun visible(
    library: LibraryPreferences,
    view: LibraryView,
    query: String = "",
    matches: Set<String> = emptySet(),
  ): List<NoteInfo> {
    if (query.isNotBlank()) {
      val titles = library.visibleNotes(active, query)
      if (matches.isEmpty()) return titles
      val ids = titles.mapTo(hashSetOf()) { it.id }
      return active.filter { it.id in ids || it.id in matches }
    }
    return when (view) {
      LibraryView.Folder -> library.visibleNotes(active, "")
      LibraryView.Favorites -> active.filter { it.pinned }
      LibraryView.Trash -> all.filter { it.trashedAt != null }
    }
  }
}

internal data class LibrarySearch(
  val matches: Set<String> = emptySet(),
  val pending: Boolean = false,
  val failed: Boolean = false,
)

@Composable
internal fun rememberLibrarySearch(
  query: String,
  active: List<NoteInfo>,
  search: suspend (String) -> Set<String>,
): LibrarySearch {
  val term = query.trim()
  if (term.isEmpty()) return LibrarySearch()
  var result by remember(term, active, search) { mutableStateOf(LibrarySearch(pending = true)) }
  LaunchedEffect(term, active, search) {
    result = try {
      LibrarySearch(matches = search(term))
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: IncompleteSearch) {
      LibrarySearch(matches = failure.matches, failed = true)
    } catch (_: Exception) {
      LibrarySearch(failed = true)
    }
  }
  return result
}
