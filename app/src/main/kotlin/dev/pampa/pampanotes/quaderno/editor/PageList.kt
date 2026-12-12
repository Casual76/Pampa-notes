package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import kotlinx.coroutines.launch

@Composable
internal fun PageList(
  state: EditingState,
  session: NotebookSession,
  visible: Boolean,
  onDuplicate: (() -> Unit)? = null,
  readingOnly: Boolean = false,
  close: () -> Unit,
) {
  val pages = state.document.pages
  val title = stringResource(R.string.qn_pages)
  var confirm by remember { mutableStateOf<String?>(null) }
  FluidGlassModalPortal(visible = visible, onDismissRequest = close,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    val list = rememberLazyListState(initialFirstVisibleItemIndex = state.index)
    LaunchedEffect(state.index, pages.size) { list.scrollToItem(state.index) }
    FluidSheetScaffold(title = title, modifier = Modifier.dismissPageSheetOnEscape(close), scrollable = false) {
      if (!readingOnly) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        FluidBarAction(FluidIcons.Add, stringResource(R.string.qn_add_page), {
          session.insertPage()
          close()
        })
        if (onDuplicate != null) {
          FluidBarAction(FluidIcons.ContentCopy, stringResource(R.string.qn_page_duplicate), {
            onDuplicate()
            close()
          }, enabled = visible)
        }
        FluidBarAction(FluidIcons.ArrowUpward, stringResource(R.string.qn_page_before),
          { session.movePage(state.index - 1) }, enabled = state.index > 0)
        FluidBarAction(FluidIcons.ArrowDownward, stringResource(R.string.qn_page_after),
          { session.movePage(state.index + 1) }, enabled = state.index < pages.lastIndex)
        FluidBarAction(FluidIcons.Delete, stringResource(R.string.qn_page_remove), {
          confirm = state.page.id
          close()
        }, enabled = pages.size > 1)
      }
      PageRows(pages, list, selectedId = state.page.id) { index ->
        session.showPage(index)
        close()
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

internal fun Modifier.dismissPageSheetOnEscape(close: () -> Unit) = onPreviewKeyEvent {
  if (it.key != Key.Escape || it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
  close()
  true
}

@Composable
internal fun PageRows(
  pages: List<NotePage>,
  list: LazyListState,
  selectedId: String?,
  excludeIndex: Int = -1,
  onSelect: (Int) -> Unit,
) {
  // The destination list skips the source but keeps the notebook's page numbers.
  fun pageIndex(row: Int) = if (excludeIndex in 0..row) row + 1 else row
  val count = if (excludeIndex < 0) pages.size else pages.size - 1
  val scope = rememberCoroutineScope()
  // The host initially focuses a sibling of the sheet. Let Escape and paging work before the first Tab.
  val focus = remember { FocusRequester() }
  LaunchedEffect(focus) { focus.requestFocus() }
  LazyColumn(Modifier.fillMaxWidth().onKeyEvent {
    if (it.type != KeyEventType.KeyDown || count == 0) return@onKeyEvent false
    val height = list.layoutInfo.viewportSize.height.toFloat()
    when (it.key) {
      Key.MoveHome -> scope.launch { list.scrollToItem(0) }
      Key.MoveEnd -> scope.launch { list.scrollToItem(count - 1) }
      Key.PageUp -> scope.launch { list.scrollBy(-height) }
      Key.PageDown -> scope.launch { list.scrollBy(height) }
      else -> return@onKeyEvent false
    }
    true
  }.focusRequester(focus).focusable(), state = list) {
    fluidGroupedItems(count, key = { pages[pageIndex(it)].id }, animateItems = false) { row ->
      val index = pageIndex(row)
      val page = pages[index]
      val selected = selectedId == page.id
      val icon = when {
        selected && excludeIndex >= 0 -> FluidIcons.Check
        page.pdf != null -> FluidIcons.PictureAsPdf
        else -> FluidIcons.Description
      }
      FluidListRow(
        title = stringResource(R.string.qn_page, index + 1, pages.size),
        subtitle = pageLabel(page),
        selected = selected,
        disclosure = excludeIndex < 0,
        leading = { Icon(icon, null) },
        onClick = { onSelect(index) },
      )
    }
  }
}

@Composable
private fun pageLabel(page: NotePage): String {
  val subject = remember(page.text.value) {
    page.text.value.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
      .trimStart().take(80).trimEnd { it.isHighSurrogate() }
  }
  val pdf = page.pdf?.let { stringResource(R.string.qn_page_pdf, it.index + 1) }
  return when {
    pdf != null && subject.isNotBlank() -> "$pdf\n$subject"
    pdf != null -> pdf
    subject.isNotBlank() -> subject
    page.strokes.isEmpty() && page.images.isEmpty() -> stringResource(R.string.qn_page_notes)
    else -> stringResource(R.string.qn_page_annotation, page.strokes.size, page.images.size)
  }
}
