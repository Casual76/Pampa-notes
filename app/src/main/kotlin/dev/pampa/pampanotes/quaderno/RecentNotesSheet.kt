package dev.pampa.pampanotes.quaderno

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import java.text.DateFormat
import java.util.Date

/**
 * D55 · ⇄ dalla nota: le altre note aperte di recente, dalla più vicina. Un tocco apre quella scelta, e Indietro
 * riporta a questa. È un'aggiunta piccola: niente schede di note aperte da gestire.
 */
@Composable
internal fun RecentNotesSheet(
  visible: Boolean,
  load: suspend () -> List<NoteInfo>,
  onPick: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qnav_switch)
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    val notes by produceState<List<NoteInfo>?>(null, visible) { value = if (visible) load() else null }
    val untitled = stringResource(R.string.qlibrary_untitled)
    val locale = fluidFormatLocale()
    val format = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    FluidSheetScaffold(title = title) {
      val shown = notes ?: return@FluidSheetScaffold
      if (shown.isEmpty()) {
        Text(stringResource(R.string.qnav_switch_empty), style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
      } else {
        FluidListGroup {
          shown.forEachIndexed { index, note ->
            if (index > 0) FluidListDivider()
            FluidListRow(
              title = note.title.ifBlank { untitled },
              subtitle = format.format(Date(note.updatedAt)),
              onClick = { onPick(note.id) },
            )
          }
        }
      }
    }
  }
}
