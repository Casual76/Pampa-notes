@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidChip
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.fluidGroupedItems
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import java.text.DateFormat
import java.util.Date

private enum class SwitchTab { Recent, Folder }

/**
 * D55 / N4b · ⇄ dalla nota: le altre note aperte di recente e, nella seconda scheda, le altre note della stessa
 * cartella. Un tocco apre quella scelta, e Indietro riporta a questa.
 */
@Composable
internal fun RecentNotesSheet(
  visible: Boolean,
  load: suspend () -> List<NoteInfo>,
  onPick: (String) -> Unit,
  onDismiss: () -> Unit,
  loadFolder: (suspend () -> List<NoteInfo>)? = null,
  activeNoteId: String? = null,
  title: String = stringResource(R.string.qnav_switch),
  /** A note which is not there yet, before the others. */
  onNew: (() -> Unit)? = null,
) {
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    var tab by rememberSaveable(visible, activeNoteId) { mutableStateOf(SwitchTab.Recent) }
    val activeTab = if (loadFolder == null) SwitchTab.Recent else tab
    // M9 · Azzera sempre prima di sospendere così il cambio scheda non lampeggia mai con i dati dell'altra scheda.
    val notes by produceState<List<NoteInfo>?>(null, visible, activeTab, activeNoteId, load, loadFolder) {
      value = null
      if (visible) {
        value = if (activeTab == SwitchTab.Folder && loadFolder != null) loadFolder() else load()
      }
    }
    val untitled = stringResource(R.string.qlibrary_untitled)
    val locale = fluidFormatLocale()
    val format = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    FluidSheetScaffold(title = title, scrollable = false) {
      if (loadFolder != null) {
        // L4 · FlowRow evita tagli orizzontali con testo al 200% su telefoni stretti.
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        ) {
          FluidChip(
            label = stringResource(R.string.qnav_switch_recent),
            selected = activeTab == SwitchTab.Recent,
            onClick = { tab = SwitchTab.Recent },
          )
          FluidChip(
            label = stringResource(R.string.qnav_switch_folder),
            selected = activeTab == SwitchTab.Folder,
            onClick = { tab = SwitchTab.Folder },
          )
        }
      }
      if (onNew != null) FluidListGroup {
        FluidListRow(title = stringResource(R.string.qlibrary_new_note), subtitle = stringResource(R.string.qlottoby_new_detail), onClick = onNew)
      }
      val shown = notes ?: return@FluidSheetScaffold
      if (shown.isEmpty()) {
        val emptyRes = if (activeTab == SwitchTab.Folder) R.string.qnav_switch_folder_empty else R.string.qnav_switch_empty
        Text(stringResource(emptyRes), style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
      } else {
        key(activeNoteId, activeTab) {
          LazyColumn {
            fluidGroupedItems(shown.size, key = { shown[it].id }, animateItems = false) { index ->
              val note = shown[index]
              val date = if (activeTab == SwitchTab.Folder) note.createdAt else note.updatedAt
              FluidListRow(
                title = note.title.ifBlank { untitled },
                subtitle = format.format(Date(date)),
                onClick = { onPick(note.id) },
              )
            }
          }
        }
      }
    }
  }
}
