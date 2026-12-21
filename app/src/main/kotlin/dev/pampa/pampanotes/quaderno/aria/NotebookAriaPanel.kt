package dev.pampa.pampanotes.quaderno.aria

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.aria.GrammarReason
import dev.pampa.pampanotes.core.quaderno.aria.LightRegion
import dev.pampa.pampanotes.quaderno.editor.elapsedLabel
import kotlinx.coroutines.launch

@Composable
internal fun NotebookAriaPanel(
  state: AriaReview,
  select: (AriaAction) -> Unit,
  search: (String) -> Unit,
  open: (String) -> Unit,
  toggleImage: (Int) -> Unit,
  dismiss: () -> Unit,
  onRefreshContext: (() -> Unit)? = null,
  onRecordTurn: (() -> Unit)? = null,
  onReadTranscript: ((Int) -> Unit)? = null,
  onAcceptGrammar: ((String) -> Unit)? = null,
  onIgnoreGrammar: ((String) -> Unit)? = null,
  onAcceptAllGrammar: (() -> Unit)? = null,
  loadThumbnail: (suspend (LightRegion) -> Bitmap?)? = null,
) {
  val window = LocalWindowInfo.current.containerSize
  val density = LocalDensity.current
  val title = stringResource(R.string.qn_aria)
  val wide = window.width > window.height &&
    with(density) { window.width.toDp() } >= FluidNavigationSidebarDefaults.DockedFrom
  val currentLayout by rememberUpdatedState(wide)
  val list = rememberLazyListState()
  // Only selection offsets belong in saved state. The caller owns the query.
  var edit by rememberSaveable(stateSaver = Saver<TextFieldValue, IntArray>(
    save = { intArrayOf(it.selection.start, it.selection.end) },
    restore = { TextFieldValue(state.query, TextRange(it[0], it[1])) },
  )) { mutableStateOf(TextFieldValue(state.query, TextRange(state.query.length))) }
  val body = @Composable { sidePanel: Boolean ->
    AriaContent(
      state = state,
      select = select,
      open = open,
      toggleImage = toggleImage,
      dismiss = dismiss,
      onRefreshContext = onRefreshContext,
      onRecordTurn = onRecordTurn,
      onReadTranscript = onReadTranscript,
      onAcceptGrammar = onAcceptGrammar,
      onIgnoreGrammar = onIgnoreGrammar,
      onAcceptAllGrammar = onAcceptAllGrammar,
      loadThumbnail = loadThumbnail,
      list = list,
      edit = edit.copy(text = state.query),
    ) { next ->
      // The outgoing field collapses its selection as it loses focus. Only the new presentation can edit it.
      if (currentLayout == sidePanel) {
        edit = next
        if (next.text != state.query) search(next.text)
      }
    }
  }
  if (wide) {
    val end = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0f else window.width.toFloat()
    val top = WindowInsets.safeDrawing.getTop(density).toFloat()
    FluidGlassModalPortal(
      visible = true, onDismissRequest = dismiss, paneTitle = title,
      origin = { Rect(end, top, end, top) },
      mode = FluidPresentationMode.Modal,
    ) { body(true) }
  } else {
    FluidGlassSheet(
      visible = true, onDismissRequest = dismiss, paneTitle = title,
      detents = remember { setOf(FluidSheetDetent.Fraction(0.75f), FluidSheetDetent.Large) },
    ) { body(false) }
  }
}

@Composable
private fun AriaContent(
  state: AriaReview,
  select: (AriaAction) -> Unit,
  open: (String) -> Unit,
  toggleImage: (Int) -> Unit,
  dismiss: () -> Unit,
  onRefreshContext: (() -> Unit)?,
  onRecordTurn: (() -> Unit)?,
  onReadTranscript: ((Int) -> Unit)?,
  onAcceptGrammar: ((String) -> Unit)?,
  onIgnoreGrammar: ((String) -> Unit)?,
  onAcceptAllGrammar: (() -> Unit)?,
  loadThumbnail: (suspend (LightRegion) -> Bitmap?)?,
  list: LazyListState,
  edit: TextFieldValue,
  change: (TextFieldValue) -> Unit,
) {
  val keyboard = LocalSoftwareKeyboardController.current
  val searching = state.notes == 0 || state.action == AriaAction.SEARCH
  Column(
    Modifier.fillMaxSize().padding(FluidSheetScaffoldDefaults.ContentPadding).onPreviewKeyEvent {
      if (it.key != Key.Escape || it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
      dismiss()
      true
    },
  ) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Text(stringResource(R.string.qn_aria), style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.weight(1f).semantics { heading() })
      FluidBarAction(FluidIcons.Close, stringResource(R.string.qn_close), dismiss)
    }
    LazyColumn(
      modifier = Modifier.fillMaxWidth().weight(1f).readingKeys(list),
      state = list,
      contentPadding = PaddingValues(vertical = FluidSheetScaffoldDefaults.BodyGap),
    ) {
      item {
        Column(verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.BodyGap)) {
          Text(stringResource(R.string.qn_aria_offline), style = MaterialTheme.typography.bodyMedium)
          FluidTextField(
            value = edit,
            onValueChange = change,
            placeholder = stringResource(R.string.qn_aria_find),
            leading = { FluidIcon(FluidIcons.Search, stringResource(R.string.qn_aria_find)) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
              if (!searching) select(AriaAction.SEARCH)
              keyboard?.hide()
            }),
          )
          if (state.notes > 0) ReviewActions(state.action) {
            keyboard?.hide()
            select(it)
          }
        }
      }
      if (searching) searchResults(state, open)
      else contextPreview(
        state = state,
        open = open,
        toggleImage = toggleImage,
        onRefreshContext = onRefreshContext,
        onRecordTurn = onRecordTurn,
        onReadTranscript = onReadTranscript,
        onAcceptGrammar = onAcceptGrammar,
        onIgnoreGrammar = onIgnoreGrammar,
        onAcceptAllGrammar = onAcceptAllGrammar,
        loadThumbnail = loadThumbnail,
      )
    }
  }
}

@Composable
private fun ReviewActions(selected: AriaAction, select: (AriaAction) -> Unit) {
  FlowRow(
    modifier = Modifier.fillMaxWidth().selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
    verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
  ) {
    for (action in AriaAction.entries) {
      val label = when (action) {
        AriaAction.SEARCH -> R.string.qn_aria_search
        AriaAction.SUMMARY -> R.string.qn_aria_summary
        AriaAction.GRAMMAR -> R.string.qn_aria_grammar
        AriaAction.CHAT -> R.string.qn_aria_chat
      }
      FluidChip(stringResource(label), selected = action == selected, onClick = { select(action) })
    }
  }
}

private fun LazyListScope.searchResults(state: AriaReview, open: (String) -> Unit) {
  val showResults = !state.busy && (state.issue == null || state.issue == AriaIssue.INCOMPLETE_SEARCH)
  item {
    Column(Modifier.padding(vertical = FluidSheetScaffoldDefaults.BodyGap).semantics { liveRegion = LiveRegionMode.Polite },
      verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap)) {
      when {
        state.busy -> Text(stringResource(R.string.qn_aria_searching), style = MaterialTheme.typography.bodyMedium)
        state.issue != null -> Issue(state.issue, state.action)
        state.query.isBlank() -> Text(stringResource(R.string.qn_aria_local), style = MaterialTheme.typography.bodyMedium)
        state.results.isEmpty() -> Text(
          stringResource(R.string.qn_aria_no_results),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (showResults && state.results.isNotEmpty()) {
        Text(pluralStringResource(R.plurals.qn_aria_results, state.results.size, state.results.size),
          style = MaterialTheme.typography.titleMedium)
      }
    }
  }
  if (showResults) {
    fluidGroupedItems(state.results, key = { it.id }, material = FluidGroupedMaterial.Tinted, animateItems = false) { result ->
      FluidListRow(title = result.title.ifBlank { stringResource(R.string.qn_untitled) },
        subtitle = "", onClick = { open(result.id) })
    }
  }
}

private fun LazyListScope.contextPreview(
  state: AriaReview,
  open: (String) -> Unit,
  toggleImage: (Int) -> Unit,
  onRefreshContext: (() -> Unit)?,
  onRecordTurn: (() -> Unit)?,
  onReadTranscript: ((Int) -> Unit)?,
  onAcceptGrammar: ((String) -> Unit)?,
  onIgnoreGrammar: ((String) -> Unit)?,
  onAcceptAllGrammar: (() -> Unit)?,
  loadThumbnail: (suspend (LightRegion) -> Bitmap?)?,
) {
  val chat = state.action == AriaAction.CHAT
  val grammar = state.action == AriaAction.GRAMMAR
  val summary = state.action == AriaAction.SUMMARY
  item {
    Column(Modifier.padding(vertical = FluidSheetScaffoldDefaults.BodyGap),
      verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap)) {
      Text(stringResource(R.string.qn_aria_preview), style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() })
      val scope = when {
        state.selectedText -> stringResource(R.string.qn_aria_selection)
        state.selectedObjects -> stringResource(R.string.qn_aria_lasso)
        state.visibleArea -> stringResource(R.string.qn_aria_visible)
        state.notes > 1 -> pluralStringResource(R.plurals.qn_aria_notes, state.notes, state.notes)
        else -> stringResource(R.string.qn_aria_note)
      }
      val typedHint = if (!chat) stringResource(R.string.qn_aria_typed) else ""
      val turnsSummary = if (state.turnCount > 0) {
        stringResource(R.string.qlottob_aria_turns_summary, state.turnCount, state.newZoneCount, state.reusedZoneCount)
      } else ""
      val subtitleParts = listOf(typedHint, turnsSummary).filter { it.isNotBlank() }.joinToString("\n")
      FluidListGroup {
        FluidListRow(
          title = scope,
          subtitle = subtitleParts,
          disclosure = false,
        )
      }
      if (state.hasStaleTurns) {
        FluidInlineMessage(
          message = stringResource(R.string.qlottob_aria_stale_banner),
          tone = FluidTone.Warning,
          action = if (onRefreshContext != null) stringResource(R.string.qlottob_aria_refresh_context) else null,
          onClick = onRefreshContext,
        )
      }
      if (state.busy) {
        Text(stringResource(R.string.qn_aria_preparing), style = MaterialTheme.typography.bodyMedium)
      } else {
        state.issue?.let { issue ->
          Issue(issue, state.action)
          if (issue == AriaIssue.CHANGED && onRefreshContext != null) {
            FluidButton(
              text = stringResource(R.string.qlottob_aria_refresh_context),
              onClick = onRefreshContext,
              style = FluidButtonStyle.Tinted,
              fillWidth = true,
              grip = FluidPressGrip.YieldsToScroll,
            )
          }
        }
        if (state.issue == null || state.issue == AriaIssue.EMPTY) ContextCounts(state)
      }
    }
  }
  if (state.busy || state.issue != null) return
  if (chat && state.images.isNotEmpty()) item {
    FluidListGroup {
      state.images.forEachIndexed { index, image ->
        if (index > 0) FluidListDivider()
        val thumb by produceState<ImageBitmap?>(null, image.area, loadThumbnail) {
          value = loadThumbnail?.invoke(image.area)?.asImageBitmap()
        }
        FluidToggleRow(
          title = stringResource(R.string.qn_aria_area, index + 1, image.pageNumber),
          subtitle = image.title.ifBlank { stringResource(R.string.qn_untitled) },
          checked = image.included,
          onCheckedChange = { toggleImage(index) },
          leadingTile = false,
          leading = {
            val bmp = thumb
            if (bmp != null) {
              Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
              )
            } else {
              FluidIcon(FluidIcons.Image, contentDescription = null)
            }
          },
        )
      }
    }
  }
  if (summary && state.structuredSummary != null) item {
    val stats = state.structuredSummary
    Column(
      modifier = Modifier.fillMaxWidth().padding(vertical = FluidSheetScaffoldDefaults.BodyGap).testTag("qaria:summary"),
      verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
    ) {
      Text(
        text = stringResource(R.string.qlottof_aria_summary_stats),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
      )
      if (stats.truncatedNotes > 0) {
        FluidInlineMessage(
          message = pluralStringResource(
            R.plurals.qlottobi_aria_summary_truncated, stats.truncatedNotes, stats.noteCount, stats.truncatedNotes),
          tone = FluidTone.Info,
        )
      }
      FluidListGroup {
        if (stats.noteCount > 1) {
          FluidListRow(
            title = stringResource(R.string.qlottof_aria_summary_notes),
            subtitle = stats.noteCount.toString(),
            disclosure = false,
          )
          FluidListDivider()
        }
        FluidListRow(
          title = stringResource(R.string.qlottof_aria_summary_pages),
          subtitle = stats.pageCount.toString(),
          disclosure = false,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.qlottof_aria_summary_words),
          subtitle = stats.wordCount.toString(),
          disclosure = false,
        )
        FluidListDivider()
        FluidListRow(
          title = stringResource(R.string.qlottof_aria_summary_strokes),
          subtitle = stats.strokeCount.toString(),
          disclosure = false,
        )
        if (stats.tapeCount > 0) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.qlottof_aria_summary_tapes),
            subtitle = stats.tapeCount.toString(),
            disclosure = false,
          )
        }
        if (stats.checklistTotal > 0) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.qlottof_aria_summary_checklists),
            subtitle = "${stats.checklistDone}/${stats.checklistTotal}",
            disclosure = false,
          )
        }
        if (stats.recordingCount > 0) {
          FluidListDivider()
          FluidListRow(
            title = stringResource(R.string.qlottof_aria_summary_voice),
            subtitle = "${stats.recordingCount} · ${elapsedLabel(stats.voiceDurationMs)}",
            disclosure = false,
          )
        }
      }
      if (stats.headings.isNotEmpty()) {
        Text(
          text = stringResource(R.string.qlottof_aria_summary_outline),
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.semantics { heading() },
        )
        FluidListGroup {
          stats.headings.forEachIndexed { idx, heading ->
            if (idx > 0) FluidListDivider()
            val indent = when (heading.level) {
              1 -> 0.dp
              2 -> 12.dp
              else -> 24.dp
            }
            val sub = buildString {
              if (stats.noteCount > 1 && heading.noteTitle.isNotBlank()) {
                append(heading.noteTitle)
                append(" · ")
              }
              append(stringResource(R.string.qn6b_outline_page, heading.pageIndex + 1))
            }
            FluidListRow(
              title = heading.title,
              subtitle = sub,
              modifier = Modifier.padding(start = indent),
              disclosure = false,
              onClick = if (stats.noteCount > 1) ({ open(heading.noteId) }) else null,
            )
          }
        }
      }
    }
  }
  if (chat && onRecordTurn != null) item {
    Spacer(Modifier.height(FluidSheetScaffoldDefaults.ActionGap))
    FluidButton(
      text = stringResource(R.string.qlottob_aria_record_turn),
      onClick = onRecordTurn,
      style = FluidButtonStyle.Tinted,
      fillWidth = true,
    )
  }
  if (chat && state.transcriptCandidates.isNotEmpty() && onReadTranscript != null) item {
    Column(
      modifier = Modifier.fillMaxWidth().padding(top = FluidSheetScaffoldDefaults.ActionGap),
      verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
    ) {
      val defaultLabel = stringResource(R.string.qlottob_aria_read_transcript)
      state.transcriptCandidates.forEachIndexed { idx, candidate ->
        val noteTitle = state.transcriptNoteTitles[candidate.window.note.id].orEmpty()
        val detail = listOfNotNull(
          noteTitle.takeIf { state.notes > 1 && it.isNotBlank() },
          candidate.recordingTitle.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
        val btnText = if (detail.isBlank() && state.transcriptCandidates.size == 1) {
          defaultLabel
        } else if (detail.isBlank()) {
          "$defaultLabel #${idx + 1}"
        } else {
          "$defaultLabel · $detail"
        }
        FluidButton(
          text = btnText,
          onClick = { onReadTranscript(idx) },
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      }
    }
  }
  if (state.transcriptRequested) item {
    Column(Modifier.padding(vertical = FluidSheetScaffoldDefaults.BodyGap),
      verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap)) {
      Text(stringResource(R.string.qlottob_aria_transcript_heading), style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() })
      Text(
        state.transcriptExcerpt.ifBlank { stringResource(R.string.qlottob_aria_transcript_empty) },
        style = MaterialTheme.typography.bodyMedium,
      )
    }
  }
  if (grammar) {
    val singleEdits = state.grammarProposal?.edits.orEmpty().filterNot { it.id in state.dismissedGrammarIds }
    val multiEntries = state.grammarNotes.mapNotNull { entry ->
      val visibleEdits = entry.proposal.edits.filterNot { it.id in state.dismissedGrammarIds }
      if (visibleEdits.isEmpty()) null else entry.copy(proposal = entry.proposal.copy(edits = visibleEdits))
    }
    val totalPending = singleEdits.size + multiEntries.sumOf { it.proposal.edits.size }
    item {
      Column(Modifier.padding(vertical = FluidSheetScaffoldDefaults.BodyGap),
        verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap)) {
        if (state.grammarAppliedCount > 0) {
          FluidInlineMessage(
            message = stringResource(R.string.qlottob_aria_grammar_applied),
            tone = FluidTone.Success,
            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
          )
        }
        if (!state.canApplyGrammar && totalPending > 0) {
          FluidInlineMessage(
            message = stringResource(R.string.qlottof_aria_grammar_readonly_hint),
            tone = FluidTone.Info,
          )
        }
        Text(
          stringResource(R.string.qlottob_aria_grammar_heading, totalPending),
          style = MaterialTheme.typography.titleMedium,
          modifier = Modifier.semantics { heading() },
        )
        if (totalPending == 0) {
          Text(
            stringResource(R.string.qlottob_aria_grammar_none),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        } else if (multiEntries.isNotEmpty()) {
          val arrow = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "←" else "→"
          for (entry in multiEntries) {
            FluidGlassContainer {
              Column(
                modifier = Modifier.fillMaxWidth().padding(FluidSheetScaffoldDefaults.BodyGap),
                verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
              ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                  Text(
                    text = "${entry.noteTitle.ifBlank { stringResource(R.string.qn_untitled) }} · ${stringResource(R.string.qn6b_outline_page, entry.pageNumber)}",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                  )
                  FluidButton(
                    text = stringResource(R.string.qlottof_aria_grammar_open_note),
                    onClick = { open(entry.noteId) },
                    style = FluidButtonStyle.Tinted,
                    grip = FluidPressGrip.YieldsToScroll,
                    modifier = Modifier.testTag("qaria:grammar-multi-open:${entry.noteId}"),
                  )
                }
                for (edit in entry.proposal.edits) {
                  val reasonLabel = when (edit.reason) {
                    GrammarReason.DOUBLE_SPACE -> R.string.qlottob_aria_grammar_double_space
                    GrammarReason.SPACE_BEFORE_PUNCTUATION -> R.string.qlottob_aria_grammar_space_punct
                    GrammarReason.MISSING_SPACE_AFTER_PUNCTUATION -> R.string.qlottob_aria_grammar_missing_space
                    GrammarReason.REPEATED_WORD -> R.string.qlottob_aria_grammar_repeated
                    GrammarReason.SENTENCE_CAPITALIZATION -> R.string.qlottob_aria_grammar_capital
                  }
                  Text(stringResource(reasonLabel), style = MaterialTheme.typography.labelLarge)
                  @OptIn(ExperimentalLayoutApi::class)
                  FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
                    verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap / 2),
                  ) {
                    Text(
                      text = "«${edit.original}»",
                      style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.LineThrough),
                      color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                      text = "$arrow «${edit.replacement}»",
                      style = MaterialTheme.typography.bodyMedium,
                      color = MaterialTheme.colorScheme.primary,
                    )
                    if (onIgnoreGrammar != null) {
                      FluidButton(
                        text = stringResource(R.string.qlottob_aria_grammar_ignore),
                        onClick = { onIgnoreGrammar(edit.id) },
                        style = FluidButtonStyle.Plain,
                        grip = FluidPressGrip.YieldsToScroll,
                      )
                    }
                  }
                }
              }
            }
          }
        } else {
          if (singleEdits.size > 1 && state.canApplyGrammar && onAcceptAllGrammar != null) {
            FluidButton(
              text = stringResource(R.string.qlottob_aria_grammar_accept_all, singleEdits.size),
              onClick = onAcceptAllGrammar,
              fillWidth = true,
              grip = FluidPressGrip.YieldsToScroll,
            )
          }
          val arrow = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "←" else "→"
          for (edit in singleEdits) {
            val reasonLabel = when (edit.reason) {
              GrammarReason.DOUBLE_SPACE -> R.string.qlottob_aria_grammar_double_space
              GrammarReason.SPACE_BEFORE_PUNCTUATION -> R.string.qlottob_aria_grammar_space_punct
              GrammarReason.MISSING_SPACE_AFTER_PUNCTUATION -> R.string.qlottob_aria_grammar_missing_space
              GrammarReason.REPEATED_WORD -> R.string.qlottob_aria_grammar_repeated
              GrammarReason.SENTENCE_CAPITALIZATION -> R.string.qlottob_aria_grammar_capital
            }
            FluidGlassContainer {
              Column(
                modifier = Modifier.fillMaxWidth().padding(FluidSheetScaffoldDefaults.BodyGap),
                verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
              ) {
                Text(stringResource(reasonLabel), style = MaterialTheme.typography.labelLarge)
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
                  verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap / 2),
                ) {
                  Text(
                    text = "«${edit.original}»",
                    style = MaterialTheme.typography.bodyMedium.copy(textDecoration = TextDecoration.LineThrough),
                    color = MaterialTheme.colorScheme.error,
                  )
                  Text(
                    text = "$arrow «${edit.replacement}»",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                  )
                }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                  horizontalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
                  verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap / 2),
                ) {
                  if (state.canApplyGrammar && onAcceptGrammar != null) {
                    FluidButton(
                      text = stringResource(R.string.qlottob_aria_grammar_accept),
                      onClick = { onAcceptGrammar(edit.id) },
                      style = FluidButtonStyle.Tinted,
                      grip = FluidPressGrip.YieldsToScroll,
                    )
                  }
                  if (onIgnoreGrammar != null) {
                    FluidButton(
                      text = stringResource(R.string.qlottob_aria_grammar_ignore),
                      onClick = { onIgnoreGrammar(edit.id) },
                      style = FluidButtonStyle.Plain,
                      grip = FluidPressGrip.YieldsToScroll,
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
  }
  if (state.excerpt.isNotBlank()) item {
    Text(stringResource(R.string.qn_aria_excerpt), style = MaterialTheme.typography.titleMedium,
      modifier = Modifier.padding(vertical = FluidSheetScaffoldDefaults.BodyGap).semantics { heading() })
    Text(state.excerpt, style = MaterialTheme.typography.bodyLarge)
  }
}

@Composable
private fun ContextCounts(state: AriaReview) {
  val chat = state.action == AriaAction.CHAT
  val counts = buildList {
    add(pluralStringResource(R.plurals.qn_aria_characters, state.characters, state.characters))
    if (chat) {
      val included = state.images.count { it.included }
      add(pluralStringResource(R.plurals.qn_aria_areas, included, included))
    }
    add(
      if (state.transcriptCalls == 0) stringResource(R.string.qn_aria_no_transcripts)
      else stringResource(R.string.qlottob_aria_transcript_calls, state.transcriptCalls),
    )
  }
  Text(counts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
  if (state.truncated) Text(stringResource(R.string.qn_aria_truncated))
  if (chat && state.omittedImages > 0) {
    // Unavailable areas are already part of the total omitted by the region collector.
    val omitted = pluralStringResource(R.plurals.qn_aria_omitted, state.omittedImages, state.omittedImages)
    val missing = state.unavailableImages
    Text(if (missing == 0) omitted else stringResource(R.string.qn_aria_omissions, omitted,
      pluralStringResource(R.plurals.qn_aria_missing, missing, missing)))
  }
}

@Composable
private fun Issue(issue: AriaIssue, action: AriaAction) {
  val label = when (issue) {
    AriaIssue.UNAVAILABLE -> R.string.qn_aria_unavailable
    AriaIssue.UNREADABLE -> R.string.qn_aria_unreadable
    AriaIssue.CHANGED -> R.string.qn_aria_changed
    AriaIssue.EMPTY -> if (action == AriaAction.CHAT) R.string.qn_aria_empty_chat else R.string.qn_aria_empty_text
    AriaIssue.DRAFT -> R.string.qn_aria_draft
    AriaIssue.INCOMPLETE_SEARCH -> R.string.qn_aria_partial
    AriaIssue.LIMIT -> R.string.qn_aria_limit
  }
  Text(stringResource(label), style = MaterialTheme.typography.bodyMedium,
    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

@Composable
private fun Modifier.readingKeys(list: LazyListState): Modifier {
  val scope = rememberCoroutineScope()
  return onKeyEvent {
    if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
    val page = list.layoutInfo.viewportSize.height.toFloat()
    when (it.key) {
      Key.PageDown -> scope.launch { list.scrollBy(page) }
      Key.PageUp -> scope.launch { list.scrollBy(-page) }
      Key.MoveHome -> scope.launch { list.scrollToItem(0) }
      Key.MoveEnd -> scope.launch { list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
      else -> return@onKeyEvent false
    }
    true
  }.focusable()
}
