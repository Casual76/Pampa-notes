package dev.pampa.pampanotes.quaderno.library

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidBarAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo

/**
 * Lotto CL · The order in which some notes become one. It begins from the oldest, and a date can be the one of an import: Friday's
 * lesson can come before Monday's. Where the new note goes is said before.
 */
@Composable
internal fun JoinNotesSheet(notes: List<NoteInfo>, folderName: (String) -> String, onJoin: (List<String>) -> Unit, onDismiss: () -> Unit) {
  val title = pluralStringResource(R.plurals.qlottobz_question, notes.size, notes.size)
  var order by rememberSaveable { mutableStateOf(notes.sortedWith(compareBy({ it.createdAt }, { it.id })).map { it.id }) }
  val byId = notes.associateBy { it.id }
  // The notes cannot change under this sheet without it being closed: the ones which are not known are not shown.
  val shown = order.mapNotNull(byId::get)
  FluidGlassSheet(visible = true, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(
      title = title,
      message = stringResource(R.string.qlottocl_join_detail),
      actions = {
        FluidButton(stringResource(R.string.qlottobz_join), { onJoin(shown.map { it.id }) }, fillWidth = true, enabled = shown.size == notes.size)
        FluidButton(stringResource(R.string.qlibrary_cancel), onDismiss, fillWidth = true, style = FluidButtonStyle.Plain)
      },
    ) {
      FluidListGroup {
        // The row goes with its note: who listens to the screen stays on the same one.
        shown.forEachIndexed { index, note ->
          key(note.id) {
            if (index > 0) FluidListDivider()
            val name = note.title.ifBlank { stringResource(R.string.qn_untitled) }
            fun move(by: Int) { order = shown.map { it.id }.toMutableList().apply { add(index + by, removeAt(index)) } }
            FluidListRow(
              title = "${index + 1}. $name",
              subtitle = folderName(note.folderId),
              disclosure = false,
              modifier = Modifier.testTag("qjoin:${note.id}"),
              badge = {
                Row {
                  FluidBarAction(FluidIcons.ArrowUpward, stringResource(R.string.qlottocl_join_up, name), { move(-1) }, enabled = index > 0)
                  FluidBarAction(FluidIcons.ArrowDownward, stringResource(R.string.qlottocl_join_down, name), { move(1) }, enabled = index < shown.lastIndex)
                }
              },
            )
          }
        }
      }
      shown.firstOrNull()?.let { Text(stringResource(R.string.qlottocl_join_where, folderName(it.folderId))) }
    }
  }
}
