package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.text.DocumentOutline
import dev.pampa.pampanotes.core.quaderno.text.OutlineItem

/**
 * N6b · Indice del documento (H1/H2/H3) ricavato dai titoli, sottotitoli e intestazioni in grassetto di tutte le
 * pagine della nota aperta. Un tocco salta direttamente alla pagina e alla riga scelta.
 */
@Composable
internal fun OutlineSheet(
  visible: Boolean,
  note: NotebookDocument,
  onJump: (OutlineItem) -> Unit,
  onDismiss: () -> Unit,
) {
  if (!visible) return
  val items = remember(note.pages) { DocumentOutline.extract(note) }
  val title = stringResource(R.string.qn6b_outline)
  val showPages = note.paginated && note.pages.size > 1
  FluidGlassSheet(visible = true, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(
      title = title,
      message = if (items.isEmpty()) stringResource(R.string.qn6b_outline_empty) else null,
    ) {
      if (items.isNotEmpty()) {
        FluidListGroup {
          items.forEachIndexed { index, item ->
            if (index > 0) FluidListDivider()
            val indent = when (item.level) {
              1 -> 0.dp
              2 -> 14.dp
              else -> 28.dp
            }
            FluidListRow(
              title = item.title,
              subtitle = "",
              modifier = Modifier.padding(start = indent),
              disclosure = false,
              badge = if (showPages) ({
                Text(
                  text = stringResource(R.string.qn6b_outline_page, item.pageIndex + 1),
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }) else null,
              onClick = { onJump(item) },
            )
          }
        }
      }
    }
  }
}
