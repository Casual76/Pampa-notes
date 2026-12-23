package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.fillMaxWidth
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

private const val FEW = 8

/** The notes which can take a recording. «Lezione 3» is in more than one folder: each row says which. */
@Composable
internal fun MoveTargets(
  targets: List<NoteInfo>, folders: Map<String, String>, pick: (NoteInfo) -> Unit, cancel: () -> Unit,
) {
  var query by rememberSaveable { mutableStateOf("") }
  val untitled = stringResource(R.string.note_untitled)
  val root = stringResource(R.string.qlibrary_root)
  val shown = remember(targets, folders, query) {
    val term = SearchText.normalizeQuery(query)
    if (term.isEmpty()) targets else targets.filter {
      term in SearchText.normalizeQuery(it.title) || term in SearchText.normalizeQuery(folders[it.folderId].orEmpty())
    }
  }
  val locale = fluidFormatLocale()
  val dates = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
  FluidSheetScaffold(
    title = stringResource(R.string.qlottoc_voice_move_title), scrollable = false,
    message = if (targets.isEmpty()) null else stringResource(R.string.qvoice_move_detail),
    actions = { FluidButton(stringResource(R.string.qn_cancel), cancel, style = FluidButtonStyle.Plain, fillWidth = true) },
  ) {
    if (targets.isEmpty()) {
      Text(stringResource(R.string.qlottoc_voice_move_empty), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
      return@FluidSheetScaffold
    }
    if (targets.size > FEW) FluidSearchField(query, { if (it.length <= SearchText.MAX_QUERY_LENGTH) query = it },
      modifier = Modifier.fillMaxWidth(), autoFocus = false, placeholder = stringResource(R.string.qvoice_move_search))
    if (shown.isEmpty()) Text(stringResource(R.string.qvoice_move_none), style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    LazyColumn(Modifier.fillMaxWidth()) {
      fluidGroupedItems(shown, key = { it.id }, animateItems = false) { target ->
        val folder = folders[target.folderId]?.ifBlank { null } ?: root
        FluidListRow(
          title = target.title.ifBlank { untitled }, titleMaxLines = 2,
          subtitle = folder + " · " + dates.format(Date(target.updatedAt)),
          leading = { Icon(FluidIcons.DriveFileMove, contentDescription = null) },
          onClick = { pick(target) },
          modifier = Modifier.testTag("qvoice:move-target:${target.id}"),
        )
      }
    }
  }
}
