package dev.pampa.pampanotes.quaderno.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.icu.text.BreakIterator
import android.os.PersistableBundle
import java.util.Locale
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.media.PdfMatches
import dev.pampa.pampanotes.quaderno.media.PdfTextPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun PdfResults(note: NotebookDocument, query: String, reader: NotebookPdfReader, visit: (PdfJump) -> Unit) {
  if (query.isBlank()) {
    Text(stringResource(R.string.qn_pdf_find_hint), style = MaterialTheme.typography.bodyMedium)
    return
  }
  var selected by rememberSaveable(query) { mutableIntStateOf(0) }
  var result by remember(query, note.pages, note.missingMedia) { mutableStateOf<PdfMatches?>(null) }
  var failed by remember(query, note.pages, note.missingMedia) { mutableStateOf(false) }
  LaunchedEffect(query, note.pages, note.missingMedia) {
    delay(250)
    try {
      result = reader.find(note, query)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      failed = true
    }
  }
  val ready = result
  when {
    failed -> Text(stringResource(R.string.qn_pdf_find_fail), color = MaterialTheme.colorScheme.error)
    ready == null -> Text(stringResource(R.string.qn_working))
    else -> {
      val hits = ready.matches
      if (ready.unavailable > 0) Text(stringResource(R.string.qn_pdf_find_unavailable, ready.unavailable))
      if (ready.truncated) Text(stringResource(R.string.qn_pdf_find_more))
      if (hits.isEmpty()) {
        if (!ready.truncated && ready.unavailable == 0) {
          Text(stringResource(if (ready.hasText) R.string.qn_pdf_find_empty else R.string.qn_pdf_find_image))
        }
        return
      }
      val index = selected.coerceIn(hits.indices)
      val current = hits[index]
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.qn_find_count, index + 1, hits.size, current.page.index + 1),
          style = MaterialTheme.typography.labelLarge,
          modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_find_prev),
          { selected = (index + hits.size - 1) % hits.size }, enabled = hits.size > 1)
        FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_find_next),
          { selected = (index + 1) % hits.size }, enabled = hits.size > 1)
      }
      SelectionContainer { Text(current.snippet, style = MaterialTheme.typography.bodyMedium) }
      if (current.bounds.isEmpty()) {
        Text(stringResource(R.string.qn_pdf_find_no_position), style = MaterialTheme.typography.bodySmall)
      }
      FluidButton(stringResource(R.string.qn_find_show), {
        visit(PdfJump(current.page, current.bounds))
      }, fillWidth = true)
    }
  }
}

private enum class PdfTab(val label: Int) {
  Text(R.string.qn_pdf_text), Outline(R.string.qn_pdf_outline), Links(R.string.qn_pdf_links),
}

@Composable
internal fun PdfPagePanel(
  note: NotebookDocument, page: NotePage, reader: NotebookPdfReader,
  visible: Boolean, close: () -> Unit, visit: (PdfJump) -> Unit,
  sensitive: Boolean = false,
) {
  val number = remember(note.pages, page.id) { note.pages.indexOfFirst { it.id == page.id } + 1 }
  val title = stringResource(R.string.qn_pdf_page_title, number)
  FluidGlassModalPortal(visible = visible, onDismissRequest = close,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    var attempt by remember { mutableIntStateOf(0) }
    var shown by remember(page.id, note.pages, note.missingMedia, attempt) { mutableStateOf<PdfTextPage?>(null) }
    var failed by remember(page.id, note.pages, note.missingMedia, attempt) { mutableStateOf(false) }
    LaunchedEffect(page.id, note.pages, note.missingMedia, attempt, visible) {
      if (!visible) return@LaunchedEffect
      try {
        shown = reader.inspect(note, page.id)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        failed = true
      }
    }
    val ready = shown
    val focus = remember { FocusRequester() }
    LaunchedEffect(visible, ready) { if (visible) focus.requestFocus() }
    val placement = Modifier.dismissPageSheetOnEscape(close).focusRequester(focus).focusable()
    if (ready == null) {
      FluidSheetScaffold(title = title, modifier = placement) {
        if (failed) {
          Text(stringResource(R.string.qn_pdf_missing))
          FluidButton(stringResource(R.string.qn_retry), { attempt++ }, fillWidth = true)
        } else Text(stringResource(R.string.qn_working))
        FluidButton(stringResource(R.string.qn_close), close, style = FluidButtonStyle.Plain, fillWidth = true)
      }
    } else {
      PdfPageContent(title, ready, close, visit, placement, sensitive)
    }
  }
}

@Composable
private fun PdfPageContent(
  title: String, ready: PdfTextPage, close: () -> Unit, visit: (PdfJump) -> Unit, modifier: Modifier,
  sensitive: Boolean,
) {
  val options = buildList {
    add(PdfTab.Text)
    if (ready.outline.isNotEmpty()) add(PdfTab.Outline)
    if (ready.links.isNotEmpty()) add(PdfTab.Links)
  }
  val labels = options.map { stringResource(it.label) }
  var selected by rememberSaveable(ready.page.id) { mutableStateOf(PdfTab.Text) }
  val tab = selected.takeIf { it in options } ?: PdfTab.Text
  FluidSheetScaffold(title = title, modifier = modifier, scrollable = false) {
    if (options.size > 1) FluidSegmentedControl(options, tab, { selected = it }, modifier = Modifier.fillMaxWidth()) {
      labels[options.indexOf(it)]
    }
    key(tab) {
      LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
        verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.BodyGap)) {
        if (ready.partial && !ready.textFailed) item { Text(stringResource(R.string.qn_pdf_partial)) }
        if (tab == PdfTab.Text) {
          item {
            if (ready.textFailed) Text(stringResource(R.string.qn_pdf_text_failed))
            else SelectablePdfText(ready.text, sensitive)
          }
        } else {
          val targets = if (tab == PdfTab.Outline) ready.outline else ready.links
          if (tab == PdfTab.Links) item { Text(stringResource(R.string.qn_pdf_links_hint)) }
          itemsIndexed(targets) { _, target ->
            val toPage = stringResource(R.string.qn_pdf_link_target, target.page.index + 1)
            FluidListGroup {
              FluidListRow(title = target.title.ifBlank { toPage },
                subtitle = if (target.title.isBlank()) "" else toPage,
                onClick = { visit(PdfJump(target.page, top = target.top)) })
            }
          }
        }
        item { FluidButton(stringResource(R.string.qn_close), close, style = FluidButtonStyle.Plain, fillWidth = true) }
      }
    }
  }
}

@Composable
private fun SelectablePdfText(text: String, sensitive: Boolean) {
  if (text.isBlank()) {
    Text(stringResource(R.string.qn_pdf_missing_text))
    return
  }
  val context = LocalContext.current
  var copied by remember(text) { mutableStateOf<Boolean?>(null) }
  val chunks = remember(text) { pdfTextChunks(text) }
  var section by rememberSaveable { mutableIntStateOf(0) }
  val index = section.coerceIn(chunks.indices)
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.BodyGap)) {
    FluidButton(stringResource(R.string.qn_pdf_copy_page), {
      copied = try {
        val service = checkNotNull(context.getSystemService(ClipboardManager::class.java))
        val data = ClipData.newPlainText(null, text)
        if (sensitive) {
          data.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        service.setPrimaryClip(data)
        true
      } catch (_: RuntimeException) { false }
    }, fillWidth = true)
    copied?.let {
      Text(stringResource(if (it) R.string.qn_pdf_copied else R.string.qn_clipboard_failed),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (chunks.size > 1) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.qn_pdf_section, index + 1, chunks.size), modifier = Modifier.weight(1f))
        FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_pdf_prev_section),
          { section = index - 1 }, enabled = index > 0)
        FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_pdf_next_section),
          { section = index + 1 }, enabled = index < chunks.lastIndex)
      }
    }
    key(index) { SelectionContainer { Text(chunks[index], style = MaterialTheme.typography.bodyLarge) } }
  }
}

/** Limit both characters and paragraphs per layout, even on a narrow phone with large fonts. */
internal fun pdfTextChunks(text: String): List<String> = buildList {
  val boundaries by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).also { it.setText(text) } }
  var start = 0
  while (start < text.length) {
    var lines = 0
    var end = start
    while (end < text.length && end - start < 3072 && lines < 80) {
      if (text[end] == '\n') lines++
      end++
    }
    if (end < text.length && !boundaries.isBoundary(end)) {
      val before = boundaries.preceding(end)
      end = if (before > start) before else boundaries.following(start)
    }
    add(text.substring(start, end))
    start = end
  }
}
