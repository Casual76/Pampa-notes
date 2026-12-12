package dev.pampa.pampanotes.quaderno.aria

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.LayoutDirection
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import kotlinx.coroutines.launch

@Composable
internal fun NotebookAriaPanel(
  state: AriaReview,
  select: (AriaAction) -> Unit,
  search: (String) -> Unit,
  open: (String) -> Unit,
  toggleImage: (Int) -> Unit,
  dismiss: () -> Unit,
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
    AriaContent(state, select, open, toggleImage, dismiss, list, edit.copy(text = state.query)) { next ->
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
      if (searching) searchResults(state, open) else contextPreview(state, toggleImage)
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
        state.busy -> Text(stringResource(R.string.qn_aria_searching))
        state.issue != null -> Issue(state.issue, state.action)
        state.query.isBlank() -> Text(stringResource(R.string.qn_aria_local), style = MaterialTheme.typography.bodyMedium)
        state.results.isEmpty() -> Text(stringResource(R.string.qn_aria_no_results))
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

private fun LazyListScope.contextPreview(state: AriaReview, toggleImage: (Int) -> Unit) {
  val chat = state.action == AriaAction.CHAT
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
      Text(scope, style = MaterialTheme.typography.bodyLarge)
      if (!chat) Text(stringResource(R.string.qn_aria_typed), style = MaterialTheme.typography.bodyMedium)
      if (state.busy) {
        Text(stringResource(R.string.qn_aria_preparing))
      } else {
        state.issue?.let { Issue(it, state.action) }
        if (state.issue == null || state.issue == AriaIssue.EMPTY) ContextCounts(state)
      }
    }
  }
  if (state.busy || state.issue != null) return
  if (chat && state.images.isNotEmpty()) item {
    FluidListGroup {
      state.images.forEachIndexed { index, image ->
        if (index > 0) FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.qn_aria_area, index + 1, image.pageNumber),
          subtitle = image.title.ifBlank { stringResource(R.string.qn_untitled) },
          checked = image.included, onCheckedChange = { toggleImage(index) },
        )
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
    add(stringResource(R.string.qn_aria_no_transcripts))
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
      Key.MoveEnd -> scope.launch { list.scrollToItem(list.layoutInfo.totalItemsCount - 1) }
      else -> return@onKeyEvent false
    }
    true
  }.focusable()
}
