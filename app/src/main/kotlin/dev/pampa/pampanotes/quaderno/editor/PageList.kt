package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession

@Composable
internal fun PageList(
  state: EditingState,
  session: NotebookSession,
  visible: Boolean,
  close: () -> Unit,
) {
  val pages = state.document.pages
  val title = stringResource(R.string.qn_pages)
  var confirm by remember { mutableStateOf<String?>(null) }
  FluidGlassModalPortal(visible = visible, onDismissRequest = close,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = state.index)
    LaunchedEffect(state.index, pages.size) { list.scrollToItem(state.index) }
    FluidSheetScaffold(title = title, scrollable = false) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        FluidBarAction(FluidIcons.Add, stringResource(R.string.qn_add_page), {
          session.insertPage()
          close()
        })
        FluidBarAction(FluidIcons.ArrowUpward, stringResource(R.string.qn_page_before),
          { session.movePage(state.index - 1) }, enabled = state.index > 0)
        FluidBarAction(FluidIcons.ArrowDownward, stringResource(R.string.qn_page_after),
          { session.movePage(state.index + 1) }, enabled = state.index < pages.lastIndex)
        FluidBarAction(FluidIcons.Delete, stringResource(R.string.qn_page_remove), {
          confirm = state.page.id
          close()
        }, enabled = pages.size > 1)
      }
      LazyColumn(Modifier.fillMaxWidth(), state = list) {
        itemsIndexed(pages, key = { _, item -> item.id }) { index, page ->
          val subject = page.text.value.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
            .trimStart().take(80).trimEnd { it.isHighSurrogate() }
          val label = when {
            subject.isNotBlank() -> subject
            page.pdf != null -> stringResource(R.string.qn_page_pdf, requireNotNull(page.pdf).index + 1)
            page.strokes.isEmpty() && page.images.isEmpty() -> stringResource(R.string.qn_page_notes)
            else -> stringResource(R.string.qn_page_annotation, page.strokes.size, page.images.size)
          }
          FluidListRow(
            title = stringResource(R.string.qn_page, index + 1, pages.size),
            subtitle = label,
            selected = index == state.index,
            leading = { Icon(FluidIcons.Description, null) },
            onClick = {
              session.showPage(index)
              close()
            },
          )
        }
      }
    }
  }
  if (confirm != null) {
    FluidAlert(
      onDismissRequest = { confirm = null }, title = stringResource(R.string.qn_page_remove_title),
      message = stringResource(R.string.qn_page_remove_detail),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qn_cancel), { confirm = null }),
        FluidAlertAction(stringResource(R.string.qn_page_remove), {
          if (state.page.id == confirm) session.removePage()
          confirm = null
        }, FluidAlertAction.Emphasis.Destructive),
      ),
    )
  }
}
