package dev.pampa.pampanotes.quaderno.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.IncompleteSearch
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

internal sealed interface LibraryAction {
  data class Move(val folderId: String) : LibraryAction
  data class Pin(val enabled: Boolean) : LibraryAction
  data object Duplicate : LibraryAction
  data object Trash : LibraryAction
  data object Restore : LibraryAction
}

internal enum class LibraryView { Folder, Favorites, Trash, Recent }

/** Only paths connected to the known root can be presented as ordinary folders.
 * The stored tree is left intact for a later sync of the parent. */
internal fun LibraryPreferences.forDisplay(): LibraryPreferences {
  val children = folders.entries.groupBy { it.value.parentId }
  val permitted = hashSetOf(NoteInfo.ROOT)
  val queue = ArrayDeque<String>().apply { add(NoteInfo.ROOT) }
  while (queue.isNotEmpty()) {
    for ((id, folder) in children[queue.removeFirst()].orEmpty()) {
      if (!folder.reconstructed && folder.name.isNotBlank() && permitted.add(id)) queue.add(id)
    }
  }
  if (permitted.size == folders.size + 1 && currentId in permitted) return this
  val destination = lastPath.lastOrNull { it in permitted } ?: NoteInfo.ROOT
  return copy(folders = folders.filterKeys { it in permitted }).visit(destination)
}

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
    val available = library.forDisplay()
    fun permitted(note: NoteInfo) = note.folderId == NoteInfo.ROOT || note.folderId in available.folders
    val readable = active.filter(::permitted)
    if (query.isNotBlank()) {
      val titles = library.visibleNotes(readable, query)
      if (matches.isEmpty()) return titles
      val ids = titles.mapTo(hashSetOf()) { it.id }
      return readable.filter { it.id in ids || it.id in matches }
    }
    return when (view) {
      LibraryView.Folder -> readable.filter { it.folderId == library.currentId }
      LibraryView.Recent -> readable
      LibraryView.Favorites -> readable.filter { it.pinned }
      LibraryView.Trash -> all.filter { it.trashedAt != null && permitted(it) }
    }
  }
}

// Solo la griglia cambia ordine. A parità di data rimane l'ordine del catalogo, usato anche per l'export.
internal fun libraryMonths(notes: List<NoteInfo>, zone: ZoneId): Map<YearMonth, List<NoteInfo>> =
  notes.sortedByDescending { it.updatedAt }.groupBy {
    YearMonth.from(Instant.ofEpochMilli(it.updatedAt).atZone(zone))
  }

internal fun libraryMonthTitle(month: YearMonth, current: YearMonth, locale: Locale, thisMonth: String): String =
  if (month == current) thisMonth
  else month.format(DateTimeFormatter.ofPattern("LLLL uuuu", locale)).replaceFirstChar { it.titlecase(locale) }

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
