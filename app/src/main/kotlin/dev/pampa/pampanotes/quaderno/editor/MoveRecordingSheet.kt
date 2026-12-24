package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import java.text.DateFormat
import java.util.Date

/** Where each folder is, by name. The first level has none. */
internal fun LibraryPreferences.folderPaths(): Map<String, String> = folders.keys.associateWith { id ->
  runCatching { pathTo(id) }.getOrDefault(listOf(id))
    .mapNotNull { folders[it]?.name?.takeIf(String::isNotBlank) }.joinToString(" › ")
}

/** From this many notes on, they can be looked for. */
internal const val FEW_NOTES = 8

/** [notes] whose title or folder has the words of [query], as they are written in the list. With [open] the protected ones are not looked
 * for: D54, as in the search of the library. */
@Composable
internal fun rememberFoundNotes(notes: List<NoteInfo>, folders: Map<String, String>, query: String, open: Boolean = false): List<NoteInfo> {
  val untitled = stringResource(R.string.note_untitled)
  val root = stringResource(R.string.qlibrary_root)
  // What the row says is what can be looked for, also «Senza titolo» and a title longer than any question. A folder is read once.
  val words = remember(notes, folders, untitled, root) {
    lazy {
      val places = HashMap<String, String>()
      notes.map { note ->
        listOf(SearchText.normalizeWithMap(note.title.ifBlank { untitled }).value,
          places.getOrPut(note.folderId) { SearchText.normalizeWithMap(folders.nameOf(note, root)).value })
      }
    }
  }
  return remember(notes, words, query) {
    val term = SearchText.normalizeQuery(query)
    if (term.isEmpty()) notes else notes.filterIndexed { i, note -> !(open && note.locked) && words.value[i].any { term in it } }
  }
}

internal fun Map<String, String>.nameOf(note: NoteInfo, root: String) = this[note.folderId]?.ifBlank { null } ?: root

/** The notes which can take a recording. «Lezione 3» is in more than one folder: each row says which. */
@Composable
internal fun MoveTargets(
  targets: List<NoteInfo>, folders: Map<String, String>, pick: (NoteInfo) -> Unit, cancel: () -> Unit,
) {
  var query by rememberSaveable { mutableStateOf("") }
  val untitled = stringResource(R.string.note_untitled)
  val root = stringResource(R.string.qlibrary_root)
  val shown = rememberFoundNotes(targets, folders, query)
  val locale = fluidFormatLocale()
  val dates = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
  FluidSheetScaffold(
    title = stringResource(R.string.qlottoc_voice_move_title), scrollable = false,
    actions = { FluidButton(stringResource(R.string.qn_cancel), cancel, style = FluidButtonStyle.Plain, fillWidth = true) },
  ) {
    if (targets.isEmpty()) {
      Text(stringResource(R.string.qlottoc_voice_move_empty), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
      return@FluidSheetScaffold
    }
    // Everything scrolls together: with large text and the keyboard open, what stood above left no room for the notes.
    LazyColumn(Modifier.fillMaxWidth()) {
      item(key = "detail") {
        Text(stringResource(R.string.qvoice_move_detail), Modifier.padding(bottom = FluidSheetScaffoldDefaults.BodyGap),
          style = MaterialTheme.typography.bodyMedium)
      }
      if (targets.size > FEW_NOTES) item(key = "search") {
        FluidSearchField(query, { if (it.length <= SearchText.MAX_QUERY_LENGTH) query = it },
          modifier = Modifier.fillMaxWidth().padding(bottom = FluidSheetScaffoldDefaults.BodyGap), autoFocus = false,
          placeholder = stringResource(R.string.qvoice_move_search))
      }
      if (shown.isEmpty()) item(key = "none") {
        Text(stringResource(R.string.qvoice_move_none), style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
      }
      fluidGroupedItems(shown, key = { "note:${it.id}" }, animateItems = false) { target ->
        FluidListRow(
          title = target.title.ifBlank { untitled }, titleMaxLines = 2,
          subtitle = folders.nameOf(target, root) + " · " + dates.format(Date(target.updatedAt)),
          leading = { Icon(FluidIcons.DriveFileMove, contentDescription = null) },
          onClick = { pick(target) },
          modifier = Modifier.testTag("qvoice:move-target:${target.id}"),
        )
      }
    }
  }
}
