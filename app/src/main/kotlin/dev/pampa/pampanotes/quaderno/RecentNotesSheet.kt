@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidSearchField
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffoldDefaults
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidGroupedItems
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.quaderno.editor.FEW_NOTES
import dev.pampa.pampanotes.quaderno.editor.nameOf
import dev.pampa.pampanotes.quaderno.editor.rememberFoundNotes
import dev.pampa.pampanotes.quaderno.library.shownTitle
import java.text.DateFormat
import java.util.Date

private enum class SwitchTab { Recent, Folder, All }

/**
 * D55 / N4b · ⇄ dalla nota: le altre note aperte di recente, nella seconda scheda le altre note della stessa
 * cartella e nella terza tutte, da cercare per nome. Un tocco apre quella scelta, e Indietro riporta a questa.
 */
@Composable
internal fun RecentNotesSheet(
  visible: Boolean,
  load: suspend () -> List<NoteInfo>,
  onPick: (String) -> Unit,
  onDismiss: () -> Unit,
  loadFolder: (suspend () -> List<NoteInfo>)? = null,
  /** Every note, and where each folder is: «Lezione 3» is in more than one. */
  loadAll: (suspend () -> List<NoteInfo>)? = null,
  loadFolders: suspend () -> Map<String, String> = { emptyMap() },
  activeNoteId: String? = null,
  title: String = stringResource(R.string.qnav_switch),
  /** Of the notes which have a voice: without a title it is all that they are known by. */
  durations: Map<String, Long> = emptyMap(),
  /** A note which is not there yet, before the others. */
  onNew: (() -> Unit)? = null,
  /** The open note itself, before the others. */
  onItself: (() -> Unit)? = null,
) {
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    var tab by rememberSaveable(visible, activeNoteId) { mutableStateOf(SwitchTab.Recent) }
    val tabs = SwitchTab.entries.filter { it == SwitchTab.Recent || (if (it == SwitchTab.Folder) loadFolder else loadAll) != null }
    val activeTab = tab.takeIf { it in tabs } ?: SwitchTab.Recent
    // M9 · Azzera sempre prima di sospendere così il cambio scheda non lampeggia mai con i dati dell'altra scheda.
    val notes by produceState<List<NoteInfo>?>(null, visible, activeTab, activeNoteId, load, loadFolder, loadAll) {
      value = null
      if (visible) {
        value = when (activeTab) {
          SwitchTab.Folder -> loadFolder
          SwitchTab.All -> loadAll
          SwitchTab.Recent -> null
        }?.invoke() ?: load()
      }
    }
    val folders by produceState<Map<String, String>?>(null, visible, activeTab, loadFolders) {
      if (visible && activeTab == SwitchTab.All) value = loadFolders()
    }
    val locale = fluidFormatLocale()
    val format = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    val root = stringResource(R.string.qlibrary_root)
    var query by rememberSaveable(visible, activeNoteId) { mutableStateOf("") }
    val everywhere = activeTab == SwitchTab.All
    val names = folders.orEmpty()
    val shown = notes.takeIf { !everywhere || folders != null }
    val searchable = everywhere && shown.orEmpty().size > FEW_NOTES
    val found = if (searchable) rememberFoundNotes(shown.orEmpty(), names, query, open = true) else shown.orEmpty()
    val list = key(activeNoteId, activeTab) { rememberLazyListState() }
    FluidSheetScaffold(title = title, scrollable = false) {
      // Everything scrolls together: with large text and the keyboard open, what stood above would leave no room for the notes.
      LazyColumn(state = list) {
        val gap = Modifier.padding(bottom = FluidSheetScaffoldDefaults.BodyGap)
        if (tabs.size > 1) item(key = "tabs") {
          // L4 · FlowRow evita tagli orizzontali con testo al 200% su telefoni stretti.
          FlowRow(
            gap,
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
            verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          ) {
            for (one in tabs) FluidChip(
              label = stringResource(when (one) {
                SwitchTab.Recent -> R.string.qnav_switch_recent
                SwitchTab.Folder -> R.string.qnav_switch_folder
                SwitchTab.All -> R.string.qlottocb_all
              }),
              selected = activeTab == one,
              onClick = { tab = one },
            )
          }
        }
        if (onNew != null) item(key = "new") {
          FluidListGroup(gap) {
            FluidListRow(title = stringResource(R.string.qlibrary_new_note), subtitle = stringResource(R.string.qlottoby_new_detail), onClick = onNew)
          }
        }
        if (onItself != null) item(key = "itself") {
          FluidListGroup(gap) {
            FluidListRow(title = stringResource(R.string.qlottodr_itself), subtitle = stringResource(R.string.qlottodr_itself_detail), onClick = onItself)
          }
        }
        if (shown == null) return@LazyColumn
        if (searchable) item(key = "search") {
          FluidSearchField(query, { if (it.length <= SearchText.MAX_QUERY_LENGTH) query = it }, modifier = gap.fillMaxWidth(), autoFocus = false,
            placeholder = stringResource(R.string.qvoice_move_search))
        }
        if (found.isEmpty()) item(key = "none") {
          Text(
            stringResource(when {
              shown.isNotEmpty() -> R.string.qvoice_move_none
              activeTab == SwitchTab.Recent -> R.string.qnav_switch_empty
              activeTab == SwitchTab.Folder -> R.string.qnav_switch_folder_empty
              else -> R.string.qlottocb_all_empty
            }),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
          )
        }
        fluidGroupedItems(found.size, key = { "note:" + found[it].id }, animateItems = false) { index ->
          val note = found[index]
          val date = format.format(Date(if (activeTab == SwitchTab.Folder) note.createdAt else note.updatedAt))
          FluidListRow(
            title = note.shownTitle(durations[note.id]),
            titleMaxLines = if (everywhere) 2 else 1,
            subtitle = if (everywhere) names.nameOf(note, root) + " · " + date else date,
            onClick = { onPick(note.id) },
          )
        }
      }
    }
  }
}
