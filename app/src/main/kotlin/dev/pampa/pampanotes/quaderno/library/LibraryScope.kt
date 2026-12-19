package dev.pampa.pampanotes.quaderno.library

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.search.SearchResponse

/** Keep tag names in the library's ViewModel, out of the system state bundle. */
internal class LibraryNavigation {
  val activeTag = mutableStateOf<String?>(null)
  private var filterTag: String? = null

  val filters = listSaver<LibrarySearchFilters, Any>(
    save = { value ->
      filterTag = value.tag
      listOf(value.hasVoice, value.pinnedOnly, value.field.name, value.date.name, value.tag != null)
    },
    restore = { data ->
      LibrarySearchFilters(
        hasVoice = data[0] as Boolean,
        pinnedOnly = data[1] as Boolean,
        field = SearchFieldFilter.valueOf(data[2] as String),
        date = SearchDateFilter.valueOf(data[3] as String),
        // A missing tag after process death must never broaden a restored selection.
        tag = if (data[4] as Boolean) filterTag.orEmpty() else null,
      )
    },
  )
}

/** Rows retain the query that produced them while a replacement search is running. */
internal data class LibraryAnswer(
  val request: Any? = null,
  val term: String = "",
  val response: SearchResponse = SearchResponse(),
  val failed: Boolean = false,
)

/** Both result groups can point to the same note. Keep the catalogue order used by batch operations. */
internal fun selectedSearchScope(
  available: List<NoteInfo>,
  hitIds: Set<String>,
  folders: Set<String>?,
  unsupported: Set<String>,
): List<NoteInfo> = available.filter {
  it.id in hitIds && (folders == null || it.folderId in folders) && !it.locked && it.trashedAt == null &&
    it.id !in unsupported && DocumentKind.isSupported(it.kind)
}
