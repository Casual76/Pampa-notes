package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.*
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private enum class FindIn { Typed, Pdf, Heard }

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
  /** The words come from a recording: they are looked for there. */
  initialHeard: Boolean = false,
  onSearchAllNotes: ((String) -> Unit)? = null,
  drafts: EditorDrafts? = null,
  /** From which moment of a recording. Without it nobody looks for what was said. */
  listen: ((AudioAnchor) -> Unit)? = null,
  jump: (TextMatch) -> Unit,
) {
  val title = stringResource(R.string.qn_find)
  // The host can keep the sheet composed during its exit animation. Withdraw
  // the command at the input event itself, before asking the host to close.
  var pending by remember(session) { mutableStateOf<Job?>(null) }
  fun withdraw() {
    pending?.cancel()
    pending = null
  }
  val dismiss = {
    withdraw()
    close()
  }
  DisposableEffect(session, visible, readingOnly, initialQuery, initialPdf) {
    onDispose { withdraw() }
  }
  FluidGlassModalPortal(visible = visible, onDismissRequest = dismiss,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title, content = editorSheetContent {
    // H2 · Query e testo di sostituzione vivono solo in memoria (`drafts` su ViewModel), mai nel Bundle SavedInstanceState.
    val matchingDraft = drafts != null && drafts.findNoteId == note.info.id
    var query by remember(note.info.id) {
      mutableStateOf(
        if (matchingDraft && (drafts!!.findQuery.isNotEmpty() || drafts.lastAppliedInitialQuery == initialQuery)) {
          drafts.findQuery
        } else {
          initialQuery.takeIf { it.length <= SearchText.MAX_QUERY_LENGTH }.orEmpty()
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
    val hasWords = remember(note.recordings, listen == null) { listen != null && note.recordings.any { it.currentVersion != null } }
    var heard by remember(note.info.id, hasWords) {
      // What was looked at the last time, or what was asked for. Without either, where there is something to look for.
      mutableStateOf(hasWords && ((if (matchingDraft) drafts!!.findHeard else null)
        ?: (initialHeard || initialPdf == null && !hasPdf && note.pages.none { it.text.value.isNotBlank() || it.text.tables.isNotEmpty() })))
    }
    LaunchedEffect(initialQuery, initialPdf, hasPdf) {
      if (initialQuery.length <= SearchText.MAX_QUERY_LENGTH && initialQuery.isNotBlank() && (drafts == null || drafts.lastAppliedInitialQuery != initialQuery)) {
        query = initialQuery
        drafts?.lastAppliedInitialQuery = initialQuery
        if (initialHeard && hasWords) heard = true
      }
      if (initialPdf != null && (!initialPdf || hasPdf) && (drafts == null || drafts.lastAppliedInitialPdf != initialPdf)) {
        pdf = initialPdf
        heard = false
        drafts?.lastAppliedInitialPdf = initialPdf
      }
    }
    var replacement by remember(note.info.id) { mutableStateOf(if (matchingDraft) drafts!!.findReplacement else "") }
    LaunchedEffect(note.info.id, query, replacement, pdf, heard) {
      if (drafts != null) {
        drafts.findNoteId = note.info.id
        drafts.findQuery = query
        drafts.findReplacement = replacement
        drafts.findPdf = pdf
        drafts.findHeard = heard
      }
    }
    var selected by remember(query) { mutableIntStateOf(0) }
    var outcome by remember(query, replacement) { mutableStateOf(NotebookSession.Replacement.APPLIED) }
    val scope = rememberCoroutineScope()
    fun replace(targets: List<TextMatch>) {
      if (pending != null || !visible || readingOnly || pdf || heard) return
      val job = scope.launch(start = CoroutineStart.LAZY) {
        outcome = session.replaceTypedResult(targets, replacement)
        pending = null
        if (outcome == NotebookSession.Replacement.APPLIED && targets.size > 1) close()
      }
      pending = job
      job.start()
    }
    var result by remember(query, note.pages) { mutableStateOf<MatchSet?>(null) }
    LaunchedEffect(query, note.pages, pdf, heard, visible) {
      if (!pdf && !heard && query.isNotEmpty() && visible) {
        result = withContext(Dispatchers.Default) {
          val job = currentCoroutineContext()
          note.findTyped(query) { job.ensureActive() }
        }
      }
    }
    val found = result?.matches.orEmpty()
    // «Papa» also shows «papà», but it is not what somebody asked to replace: that one is changed by itself, looking at
    // it. A cell is changed from its table.
    val alike = remember(found) { found.filter { it.exact && it.cell == null } }
    val someInTables = remember(found) { found.any { it.cell != null } }
    val includesBlock = remember(found) { found.any { it.cell == null && it.crossesBlock } }
    val index = selected.coerceAtMost(found.lastIndex)
    val hit = found.getOrNull(index)
    val focus = remember { FocusRequester() }
    LaunchedEffect(visible) { if (visible) focus.requestFocus() }
    FluidSheetScaffold(title = title, modifier = Modifier.dismissPageSheetOnEscape(dismiss)) {
      if (hasPdf || hasWords) {
        val labels = mapOf(FindIn.Typed to stringResource(R.string.qn_pdf_typed), FindIn.Pdf to stringResource(R.string.qn_pdf_label),
          FindIn.Heard to stringResource(R.string.qlottocs_find_in))
        FluidSegmentedControl(FindIn.entries.filter { it == FindIn.Typed || (if (it == FindIn.Pdf) hasPdf else hasWords) },
          if (heard) FindIn.Heard else if (pdf) FindIn.Pdf else FindIn.Typed, { withdraw(); pdf = it == FindIn.Pdf; heard = it == FindIn.Heard },
          Modifier.fillMaxWidth()) { labels.getValue(it) }
      }
      FluidTextField(
        value = query, onValueChange = { if (it.length <= SearchText.MAX_QUERY_LENGTH && it != query) { withdraw(); query = it } },
        label = stringResource(R.string.qn_find_term), modifier = Modifier.fillMaxWidth().focusRequester(focus),
      )
      if (pdf || heard) {
        if (visible && heard) HeardResults(note, query) { withdraw(); listen?.invoke(it) }
        else if (visible) PdfResults(note, query, pdfReader, visitPdf)
        if (onSearchAllNotes != null) {
          FluidButton(
            text = stringResource(R.string.qsearch_all_notes),
            onClick = {
              val term = query
              dismiss()
              onSearchAllNotes(term)
            },
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
          )
        }
        FluidButton(stringResource(R.string.qn_close), dismiss, style = FluidButtonStyle.Plain, fillWidth = true)
        return@FluidSheetScaffold
      }
      when (outcome) {
        NotebookSession.Replacement.STALE -> Text(stringResource(R.string.qn_find_changed), color = MaterialTheme.colorScheme.error)
        NotebookSession.Replacement.TOO_LARGE -> Text(stringResource(R.string.qn_find_too_large), color = MaterialTheme.colorScheme.error)
        NotebookSession.Replacement.APPLIED -> Unit
      }
      if (pending != null || query.isNotEmpty() && result == null) Text(stringResource(R.string.qn_working))
      if (result != null && found.isEmpty()) Text(stringResource(R.string.qn_find_empty),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite })
      if (result != null && found.isEmpty() && hasWords) FluidButton(stringResource(R.string.qlottocs_find_there), { heard = true },
        style = FluidButtonStyle.Tinted, fillWidth = true, modifier = Modifier.testTag("qfind:heard"))
      if (hit != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(stringResource(R.string.qn_find_count, index + 1, found.size, hit.index + 1),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
          FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_find_prev),
            { selected = (index + found.size - 1) % found.size }, enabled = pending == null && found.size > 1)
          FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_find_next),
            { selected = (index + 1) % found.size }, enabled = pending == null && found.size > 1)
        }
        hit.cell?.let { cell ->
          Text(stringResource(R.string.qn6_table_cell_label, cell.row + 1, cell.column + 1), style = MaterialTheme.typography.labelMedium)
        }
        Text(hit.snippet, style = MaterialTheme.typography.bodyMedium)
        FluidButton(stringResource(R.string.qn_find_show), { withdraw(); jump(hit) }, fillWidth = true)
        if (!readingOnly) {
          // Keep the same controls when moving between two results. A block
          // changes the actions available, not the position of the next tap.
          val blocked = hit.crossesBlock
          FluidTextField(
            value = replacement, onValueChange = { if (it.length <= 512 && it != replacement) { withdraw(); replacement = it } },
            label = stringResource(R.string.qn_find_replacement), modifier = Modifier.fillMaxWidth(),
            enabled = !blocked,
          )
          FluidButton(stringResource(R.string.qn_find_replace), { replace(listOf(hit)) },
            style = FluidButtonStyle.Tinted, enabled = !blocked && pending == null, fillWidth = true)
          if (alike.size > 1 && result?.truncated != true) {
            FluidButton(stringResource(R.string.qn_find_replace_all, alike.size), { replace(alike) },
              style = FluidButtonStyle.Tinted, enabled = !includesBlock && pending == null, fillWidth = true)
          }
          val reason = when {
            hit.cell != null -> R.string.qlottobq_find_cell
            blocked -> R.string.qn_find_block
            includesBlock && alike.size > 1 -> R.string.qn_find_block_all
            someInTables && alike.size > 1 -> R.string.qlottobq_find_cells
            else -> null
          }
          if (reason != null) Text(stringResource(reason), style = MaterialTheme.typography.bodySmall)
        }
        if (result?.truncated == true) {
          Text(stringResource(if (readingOnly) R.string.qlottobq_find_more else R.string.qn_find_more),
            style = MaterialTheme.typography.bodySmall)
        }
      }
      if (onSearchAllNotes != null) {
        FluidButton(
          text = stringResource(R.string.qsearch_all_notes),
          onClick = {
            val term = query
            dismiss()
            onSearchAllNotes(term)
          },
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
        )
      }
      FluidButton(stringResource(R.string.qn_close), dismiss, style = FluidButtonStyle.Plain, fillWidth = true)
    }
  })
}
