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
import dev.pampa.pampanotes.core.quaderno.model.isBookmarked
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * N2a · La panoramica delle pagine: una griglia di miniature. Un tocco porta alla pagina; tenendo premuto e
 * trascinando la si sposta (un passo di Annulla); tenendo premuto senza trascinare si scelgono più pagine da eliminare,
 * duplicare (si apre la prima copia, D64) o spostare in un punto. Scegliendo, tenere premuto aggiunge una pagina e
 * trascinarne una scelta sposta tutto il gruppo. Con TalkBack ogni pagina ha «Sposta prima», «Sposta dopo» e «Vai alla
 * pagina»; da tastiera Tab arriva alle pagine, Invio o Spazio aprono, Ctrl+frecce spostano.
 */
@Composable
internal fun PageList(
  state: EditingState,
  session: NotebookSession,
  visible: Boolean,
  media: NotebookMedia,
  readingOnly: Boolean = false,
  onNotice: (Int) -> Unit = {},
  thumbnails: PageThumbnails? = null,
  onJump: (Int) -> Unit = {},
  close: () -> Unit,
) {
  val pages = state.document.pages
  val title = stringResource(R.string.qn_pages)
  val context = LocalContext.current
  val missing by rememberUpdatedState(state.document.missingMedia)
  // Recensione N2a · Una copia verificata di ogni PDF per griglia, non una per miniatura.
  val sources = remember(session, media) { ThumbnailSources(session.noteId, media) }
  DisposableEffect(sources) { onDispose { sources.close() } }
  val pictures = thumbnails ?: remember(sources) {
    PageThumbnails { page, edge -> renderPageThumbnail(context, page, missing, sources, edge) }
  }
  if (visible) sources.resume()
  LaunchedEffect(visible, sources) {
    if (visible) {
      sources.resume()
    } else {
      pictures.clear()
      withContext(NonCancellable + Dispatchers.IO) { sources.pause() }
    }
  }
  var selecting by rememberSaveable { mutableStateOf(false) }
  var chosen by rememberSaveable { mutableStateOf(listOf<String>()) }
  var deleting by remember { mutableStateOf(false) }
  var formats by remember { mutableStateOf(false) }
  var moving by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  LaunchedEffect(pages) {
    val present = pages.mapTo(hashSetOf()) { it.id }
    if (chosen.any { it !in present }) chosen = chosen.filter { it in present }
  }
  fun leaveSelection() {
    selecting = false
    chosen = emptyList()
  }
  val glass = rememberFluidGlassNamespace()
  fun id(name: String) = Modifier.fluidGlassId(name, glass)
  FluidGlassModalPortal(visible = visible && !moving && !formats, onDismissRequest = close,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    val heading = if (selecting) pluralStringResource(R.plurals.qpage_selected, chosen.size, chosen.size) else title
    FluidSheetScaffold(title = heading, modifier = Modifier.dismissPageSheetOnEscape(close), scrollable = false) {
      // Scegliendo le pagine «Duplica» e l'ultimo tasto restano gli stessi vetri; gli altri vi rientrano o ne nascono.
      if (!readingOnly) FluidGlassContainer(Modifier.fillMaxWidth()) {
        val count = if (selecting) 4 else 6
        Row(
          Modifier.fillMaxWidth().wrapContentWidth()
            .widthIn(max = FluidMetrics.TouchTarget * count + FluidMetrics.GlassSpacing * (count - 1)).fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          if (!selecting) {
            FluidBarAction(FluidIcons.Add, stringResource(R.string.qn_add_page), { formats = true }, id("add"))
            FluidBarAction(FluidIcons.ArrowUpward, stringResource(R.string.qlottoe_page_insert_before), {
              if (session.insertPageBefore(state.index)) {
                onJump(state.index)
                close()
              }
            }, id("before"))
          }
          FluidBarAction(FluidIcons.ContentCopy,
            stringResource(if (selecting) R.string.qpage_duplicate else R.string.qlottoe_page_duplicate_current), {
              val many = chosen.takeIf { selecting }
              busy = true
              scope.launch {
                val done = try {
                  if (many != null) session.duplicatePagesAsync(many) else session.duplicatePageAsync(state.page)
                } finally {
                  busy = false
                }
                // D64 · Duplicare apre la copia (con più pagine, la prima): il foglio si chiude su di lei.
                if (done) {
                  if (many != null) leaveSelection()
                  close()
                } else onNotice(R.string.qn_page_duplicate_refused)
              }
            }, id("duplicate"), enabled = !busy && (!selecting || chosen.isNotEmpty()))
          if (!selecting) {
            FluidBarAction(FluidIcons.RotateRight, stringResource(R.string.qlottoe_page_rotate), {
              busy = true
              scope.launch {
                val rotated = try {
                  session.rotatePageAsync(state.index, state.page)
                } finally {
                  busy = false
                }
                onNotice(if (rotated) R.string.qlottoe_page_rotate_done else R.string.qlottoz_page_rotate_blocked)
              }
            }, id("rotate"), enabled = !busy && state.page.pdf == null && state.page.width != state.page.height)
            FluidBarAction(
              if (state.page.isBookmarked) FluidIcons.Filled.Star else FluidIcons.Star,
              stringResource(if (state.page.isBookmarked) R.string.qlottoe_page_bookmark_remove else R.string.qlottoe_page_bookmark_add),
              {
                val willBookmark = !state.page.isBookmarked
                if (session.setPageBookmark(state.index, willBookmark)) {
                  onNotice(if (willBookmark) R.string.qlottoe_page_bookmarked_notice else R.string.qlottoe_page_bookmark_removed_notice)
                }
              },
              id("bookmark"),
            )
          } else {
            FluidBarAction(FluidIcons.DriveFileMove, stringResource(R.string.qpage_move), { moving = true }, id("move"),
              enabled = chosen.isNotEmpty() && chosen.size < pages.size)
            FluidBarAction(FluidIcons.Delete, stringResource(R.string.qpage_delete), { deleting = true }, id("delete"),
              enabled = chosen.isNotEmpty() && chosen.size < pages.size)
          }
          FluidBarAction(if (selecting) FluidIcons.Check else FluidIcons.CheckCircle,
            stringResource(if (selecting) R.string.qpage_done else R.string.qpage_select), {
              if (selecting) leaveSelection() else {
                selecting = true
                chosen = listOf(state.page.id)
              }
            }, id("select"))
        }
      }
      PageGrid(
        pages = pages,
        current = state.index,
        thumbnails = pictures,
        selecting = selecting,
        chosen = chosen,
        editable = !readingOnly,
        onOpen = { index ->
          session.showPage(index)
          onJump(index)
          close()
        },
        onToggle = { id -> chosen = if (id in chosen) chosen - id else chosen + id },
        // Tenere premuto: comincia a scegliere, o aggiunge una pagina alla scelta (mai la sostituisce).
        onStartSelection = { id ->
          if (!readingOnly) {
            if (!selecting) chosen = listOf(id) else if (id !in chosen) chosen = chosen + id
            selecting = true
          }
        },
        onMove = { ids, target -> session.movePages(ids, target) },
      )
    }
  }
  FluidGlassModalPortal(visible = visible && moving, onDismissRequest = { moving = false },
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = stringResource(R.string.qpage_move_title)) {
    FluidSheetScaffold(title = stringResource(R.string.qpage_move_title), scrollable = false) {
      PagePositions(pages, chosen.toSet()) { target ->
        session.movePages(chosen.toSet(), target)
        moving = false
        leaveSelection()
      }
    }
  }
  PageFormatDialog(visible && formats, state.page, onPick = { size ->
    formats = false
    if (session.insertPage(size)) close()
  }, onDismiss = { formats = false }, notePages = state.document.pages)
  if (deleting) {
    FluidAlert(
      onDismissRequest = { deleting = false },
      title = pluralStringResource(R.plurals.qpage_delete_title, chosen.size, chosen.size),
      message = stringResource(R.string.qn_page_remove_detail),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qn_cancel), { deleting = false }),
        FluidAlertAction(stringResource(R.string.qpage_delete), {
          deleting = false
          if (session.removePages(chosen.toSet())) leaveSelection()
        }, FluidAlertAction.Emphasis.Destructive),
      ),
    )
  }
}

/** Dove possono andare le pagine scelte: prima di una delle altre, o in fondo. */
@Composable
private fun PagePositions(pages: List<NotePage>, chosen: Set<String>, onTarget: (Int) -> Unit) {
  val rest = remember(pages, chosen) { pages.withIndex().filter { it.value.id !in chosen } }
  LazyColumn(Modifier.fillMaxWidth()) {
    fluidGroupedItems(rest.size + 1, key = { if (it < rest.size) rest[it].value.id else "end" }, animateItems = false) { row ->
      FluidListRow(
        title = if (row < rest.size) stringResource(R.string.qpage_before, rest[row].index + 1)
          else stringResource(R.string.qpage_at_end),
        subtitle = "",
        disclosure = false,
        onClick = { onTarget(row) },
      )
    }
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
