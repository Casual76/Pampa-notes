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
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.core.quaderno.timeline.SpokenMoments
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class FindIn { Typed, Pdf, Heard }

private class TypedSearch(val noteId: String, val pages: List<NotePage>, val query: String, val set: MatchSet)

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
  findTyped: (NotebookDocument, String, () -> Unit) -> MatchSet = { doc, term, check -> doc.findTyped(term, checkCancelled = check) },
  findHeard: (NotebookDocument, String, (RecordingVersion) -> SpokenMoments, () -> Unit) -> HeardMatches =
    { doc, term, lookup, check -> doc.findHeard(term, momentsOf = lookup, checkCancelled = check) },
  buildMoments: (RecordingVersion) -> SpokenMoments = ::SpokenMoments,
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
  DisposableEffect(session, note.info.id, visible, readingOnly, initialQuery, initialPdf, initialHeard) {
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
    LaunchedEffect(initialQuery, initialPdf, initialHeard, hasPdf, hasWords) {
      if (initialQuery.length <= SearchText.MAX_QUERY_LENGTH && initialQuery.isNotBlank() && (drafts == null || drafts.lastAppliedInitialQuery != initialQuery)) {
        withdraw()
        query = initialQuery
        drafts?.lastAppliedInitialQuery = initialQuery
        if (initialHeard && hasWords) heard = true
      }
      if (initialPdf != null && (!initialPdf || hasPdf) && (drafts == null || drafts.lastAppliedInitialPdf != initialPdf)) {
        withdraw()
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
    val heardMoments = remember(note.info.id) { SpokenMomentCache(buildMoments) }
    var result by remember(note.info.id) { mutableStateOf<TypedSearch?>(null) }
    val shown = result?.takeIf { query.isNotEmpty() && it.noteId == note.info.id && !(note.info.locked && !visible) }
    val samePages = remember(shown, note.pages) { shown != null && shown.pages == note.pages }
    val fresh = visible && !pdf && !heard && shown != null && shown.query == query && samePages
    /** Asked at the moment of the touch: a letter can have been written after what is on the screen was drawn. */
    fun stillFresh() = fresh && !pdf && !heard && result === shown && shown?.query == query
    val slow = rememberSlowSearch(fresh || !visible || pdf || heard, query)
    var selected by remember(note.info.id, shown?.query) { mutableIntStateOf(0) }
    var outcome by remember(note.info.id, query, replacement) { mutableStateOf(NotebookSession.Replacement.APPLIED) }
    val scope = rememberCoroutineScope()
    fun replace(targets: List<TextMatch>) {
      if (!stillFresh() || shown == null || pending != null || readingOnly || session.noteId != note.info.id) return
      if (session.state.value.document.pages != shown.pages) {
        outcome = NotebookSession.Replacement.STALE
        return
      }
      val job = scope.launch(start = CoroutineStart.LAZY) {
        val next = session.replaceTypedResult(targets, replacement)
        outcome = next
        pending = null
        if (next == NotebookSession.Replacement.APPLIED && targets.size > 1) close()
      }
      pending = job
      job.start()
    }
    LaunchedEffect(note.info.id, note.info.locked, query, note.pages, pdf, heard, visible) {
      if (!visible) {
        heardMoments.clear()
        if (note.info.locked || result?.query != query) result = null
        return@LaunchedEffect
      }
      if (query.isEmpty()) {
        result = null
        return@LaunchedEffect
      }
      if (!heard) heardMoments.clear()
      if (pdf || heard) {
        if (result?.query != query) result = null
        return@LaunchedEffect
      }
      val current = result
      if (current != null && current.noteId == note.info.id && current.query == query && current.pages == note.pages) {
        return@LaunchedEffect
      }
      if (current == null || current.noteId != note.info.id || current.query != query) {
        delay(FIND_DEBOUNCE_MS)
      }
      val found = withContext(Dispatchers.Default) {
        val job = currentCoroutineContext()
        findTyped(note, query) { job.ensureActive() }
      }
      result = TypedSearch(note.info.id, note.pages, query, found)
    }
    val found = shown?.set?.matches.orEmpty()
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
        value = query, onValueChange = {
          if (it.length <= SearchText.MAX_QUERY_LENGTH && it != query) {
            withdraw()
            if (it.isEmpty()) result = null
            query = it
          }
        },
        label = stringResource(R.string.qn_find_term), modifier = Modifier.fillMaxWidth().focusRequester(focus),
      )
      if (pdf || heard) {
        val asked = query
        if (visible && heard) HeardResults(note, asked, heardMoments, findHeard) { if (heard && query == asked) { withdraw(); listen?.invoke(it) } }
        else if (visible) PdfResults(note, asked, pdfReader) { if (pdf && !heard && query == asked) { withdraw(); visitPdf(it) } }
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
      if (pending != null || slow || visible && query.isNotEmpty() && shown == null) Text(stringResource(R.string.qn_working))
      if (shown != null && found.isEmpty() && !slow) Text(stringResource(R.string.qn_find_empty),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite })
      if (shown != null && found.isEmpty() && hasWords) FluidButton(stringResource(R.string.qlottocs_find_there), { withdraw(); heard = true },
        style = FluidButtonStyle.Tinted, fillWidth = true, modifier = Modifier.testTag("qfind:heard"))
      if (hit != null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
          Text(stringResource(R.string.qn_find_count, index + 1, found.size, hit.index + 1),
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
          FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_find_prev),
            { if (stillFresh()) selected = (index + found.size - 1) % found.size }, enabled = fresh && pending == null && found.size > 1)
          FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_find_next),
            { if (stillFresh()) selected = (index + 1) % found.size }, enabled = fresh && pending == null && found.size > 1)
        }
        hit.cell?.let { cell ->
          Text(stringResource(R.string.qn6_table_cell_label, cell.row + 1, cell.column + 1), style = MaterialTheme.typography.labelMedium)
        }
        Text(hit.snippet, style = MaterialTheme.typography.bodyMedium)
        FluidButton(stringResource(R.string.qn_find_show), {
          if (stillFresh() && pending == null && session.noteId == note.info.id) {
            withdraw()
            jump(hit)
          }
        }, enabled = fresh && pending == null, fillWidth = true)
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
            style = FluidButtonStyle.Tinted, enabled = fresh && !blocked && pending == null, fillWidth = true)
          if (alike.size > 1 && shown?.set?.truncated != true) {
            FluidButton(stringResource(R.string.qn_find_replace_all, alike.size), { replace(alike) },
              style = FluidButtonStyle.Tinted, enabled = fresh && !includesBlock && pending == null, fillWidth = true)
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
        if (shown?.set?.truncated == true) {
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
