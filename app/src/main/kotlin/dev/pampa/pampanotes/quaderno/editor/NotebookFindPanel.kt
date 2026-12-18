package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.*
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun NotebookFindPanel(
  note: NotebookDocument,
  session: NotebookSession,
  visible: Boolean,
  close: () -> Unit,
  pdfReader: NotebookPdfReader,
  visitPdf: (PdfJump) -> Unit,
  readingOnly: Boolean = false,
  initialQuery: String = "",
  initialPdf: Boolean? = null,
  onSearchAllNotes: ((String) -> Unit)? = null,
  drafts: EditorDrafts? = null,
  jump: (TextMatch) -> Unit,
) {
  val title = stringResource(R.string.qn_find)
  FluidGlassModalPortal(visible = visible, onDismissRequest = close,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title, content = editorSheetContent {
    // H2 · Query e testo di sostituzione vivono solo in memoria (`drafts` su ViewModel), mai nel Bundle SavedInstanceState.
    val matchingDraft = drafts != null && drafts.findNoteId == note.info.id
    var query by remember(note.info.id) {
      mutableStateOf(
        if (matchingDraft && (drafts!!.findQuery.isNotEmpty() || drafts.lastAppliedInitialQuery == initialQuery)) {
          drafts.findQuery
        } else {
          initialQuery
        },
      )
    }
    val hasPdf = remember(note.pages) { note.pages.any { it.pdf != null } }
    var pdf by remember(note.info.id, hasPdf) {
      mutableStateOf(
        (if (matchingDraft) drafts!!.findPdf?.takeIf { !it || hasPdf } else null)
          ?: initialPdf?.takeIf { !it || hasPdf }
          ?: (hasPdf && note.pages.none { it.text.value.isNotBlank() }),
      )
    }
    LaunchedEffect(initialQuery, initialPdf, hasPdf) {
      if (initialQuery.isNotBlank() && (drafts == null || drafts.lastAppliedInitialQuery != initialQuery)) {
        query = initialQuery
        drafts?.lastAppliedInitialQuery = initialQuery
      }
      if (initialPdf != null && (!initialPdf || hasPdf) && (drafts == null || drafts.lastAppliedInitialPdf != initialPdf)) {
        pdf = initialPdf
        drafts?.lastAppliedInitialPdf = initialPdf
      }
    }
    var replacement by remember(note.info.id) { mutableStateOf(if (matchingDraft) drafts!!.findReplacement else "") }
    LaunchedEffect(note.info.id, query, replacement, pdf) {
      if (drafts != null) {
        drafts.findNoteId = note.info.id
        drafts.findQuery = query
        drafts.findReplacement = replacement
        drafts.findPdf = pdf
      }
    }
    var selected by remember(query) { mutableIntStateOf(0) }
    var changed by remember(query) { mutableStateOf(false) }
    var result by remember(query, note.pages) { mutableStateOf<MatchSet?>(null) }
    LaunchedEffect(query, note.pages, pdf, visible) {
      if (!pdf && query.isNotEmpty() && visible) {
        result = withContext(Dispatchers.Default) {
          val job = currentCoroutineContext()
          note.findTyped(query) { job.ensureActive() }
        }
      }
    }
    val found = result?.matches.orEmpty()
    val index = selected.coerceAtMost(found.lastIndex)
    val hit = found.getOrNull(index)
    val focus = remember { FocusRequester() }
    LaunchedEffect(visible) { if (visible) focus.requestFocus() }
    FluidSheetScaffold(title = title, modifier = Modifier.dismissPageSheetOnEscape(close)) {
      if (hasPdf) {
        val notesLabel = stringResource(R.string.qn_pdf_typed)
        val pdfLabel = stringResource(R.string.qn_pdf_label)
        FluidSegmentedControl(listOf(false, true), pdf, { pdf = it }, Modifier.fillMaxWidth()) {
          if (it) pdfLabel else notesLabel
        }
      }
      FluidTextField(
        value = query, onValueChange = { if (it.length <= 512) query = it },
        label = stringResource(R.string.qn_find_term), modifier = Modifier.fillMaxWidth().focusRequester(focus),
      )
      if (pdf) {
        if (visible) PdfResults(note, query, pdfReader, visitPdf)
        if (onSearchAllNotes != null) {
          FluidButton(
            text = stringResource(R.string.qsearch_all_notes),
            onClick = {
              val term = query
              close()
              onSearchAllNotes(term)
            },
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
          )
        }
        FluidButton(stringResource(R.string.qn_close), close, style = FluidButtonStyle.Plain, fillWidth = true)
        return@FluidSheetScaffold
      }
      if (changed) Text(stringResource(R.string.qn_find_changed), color = MaterialTheme.colorScheme.error)
      if (query.isNotEmpty() && result == null) Text(stringResource(R.string.qn_working))
      if (result != null && found.isEmpty()) Text(stringResource(R.string.qn_find_empty))
      if (hit != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(stringResource(R.string.qn_find_count, index + 1, found.size, hit.index + 1),
            style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
          FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_find_prev),
            { selected = (index + found.size - 1) % found.size }, enabled = found.size > 1)
          FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_find_next),
            { selected = (index + 1) % found.size }, enabled = found.size > 1)
        }
        Text(hit.snippet, style = MaterialTheme.typography.bodyMedium)
        FluidButton(stringResource(R.string.qn_find_show), { jump(hit) }, fillWidth = true)
        if (!readingOnly) {
          FluidTextField(
            value = replacement, onValueChange = { if (it.length <= 512) replacement = it },
            label = stringResource(R.string.qn_find_replacement), modifier = Modifier.fillMaxWidth(),
          )
          FluidButton(stringResource(R.string.qn_find_replace), {
            changed = !session.replaceTyped(listOf(hit), replacement)
          }, style = FluidButtonStyle.Tinted, fillWidth = true)
          if (result?.truncated == true) {
            Text(stringResource(R.string.qn_find_more), style = MaterialTheme.typography.bodySmall)
          } else if (found.size > 1) {
            FluidButton(stringResource(R.string.qn_find_replace_all, found.size), {
              changed = !session.replaceTyped(found, replacement)
              if (!changed) close()
            }, style = FluidButtonStyle.Tinted, fillWidth = true)
          }
        }
      }
      if (onSearchAllNotes != null) {
        FluidButton(
          text = stringResource(R.string.qsearch_all_notes),
          onClick = {
            val term = query
            close()
            onSearchAllNotes(term)
          },
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
        )
      }
      FluidButton(stringResource(R.string.qn_close), close, style = FluidButtonStyle.Plain, fillWidth = true)
    }
  })
}
