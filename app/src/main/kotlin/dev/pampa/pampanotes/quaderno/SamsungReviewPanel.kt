package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch

internal data class SamsungReview(
  val candidates: List<NoteInfo>,
  val selected: NoteInfo? = null,
  val source: Set<SamsungArea> = emptySet(),
  val local: Set<SamsungArea> = emptySet(),
  val conflicts: Set<SamsungArea> = emptySet(),
  val pages: Set<Int> = emptySet(),
  val canCombine: Boolean = false,
)

@Composable
internal fun SamsungReviewPanel(
  review: SamsungReview,
  choose: (String) -> Unit,
  back: () -> Unit,
  combine: () -> Unit,
) {
  val selected = review.selected
  val title = stringResource(if (selected == null) R.string.qn_samsung_choose else R.string.qn_samsung_review)
  FluidGlassSheet(visible = true, onDismissRequest = back, paneTitle = title) {
    FluidSheetScaffold(
      title = title,
      scrollable = false,
      modifier = Modifier.onPreviewKeyEvent {
        if (it.key != Key.Escape || it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        back()
        true
      },
      actions = {
        FluidButton(stringResource(R.string.qn_samsung_back), back, style = FluidButtonStyle.Plain, fillWidth = true)
      },
    ) {
      // A choice made at the end of a long list must still open the comparison at the top.
      key(selected?.id) { SamsungReviewList(review, choose, combine) }
    }
  }
}

@Composable
private fun SamsungReviewList(review: SamsungReview, choose: (String) -> Unit, combine: () -> Unit) {
  val selected = review.selected
  val locale = fluidFormatLocale()
  val dates = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale) }
  val list = rememberLazyListState()
  val focus = remember { FocusRequester() }
  val scope = rememberCoroutineScope()
  // Keep Escape within the sheet on entry and if the focused copy button disappears.
  LaunchedEffect(review.canCombine) { focus.requestFocus() }
  LazyColumn(
    modifier = Modifier.fillMaxSize().onKeyEvent {
      if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
      val height = list.layoutInfo.viewportSize.height.toFloat()
      when (it.key) {
        Key.MoveHome -> scope.launch { list.scrollToItem(0) }
        Key.MoveEnd -> scope.launch { list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
        Key.PageUp -> scope.launch { list.scrollBy(-height) }
        Key.PageDown -> scope.launch { list.scrollBy(height) }
        else -> return@onKeyEvent false
      }
      true
    }.focusRequester(focus).focusable(),
    state = list,
    verticalArrangement = Arrangement.spacedBy(LocalFluidItemSpacing.current),
  ) {
    if (selected == null) {
      item {
        val hint = if (review.candidates.isEmpty()) R.string.qn_samsung_empty else R.string.qn_samsung_folder
        Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium)
      }
      fluidGroupedItems(review.candidates, key = { it.id }, material = FluidGroupedMaterial.Tinted,
        animateItems = false) { note ->
        SamsungNoteRow(note, dates) { choose(note.id) }
      }
    } else {
      item { FluidListGroup { SamsungNoteRow(selected, dates) } }
      samsungDifferences(review, combine)
    }
  }
}

@Composable
private fun SamsungNoteRow(note: NoteInfo, dates: DateFormat, onClick: (() -> Unit)? = null) {
  val date = remember(dates, note.updatedAt) { dates.format(Date(note.updatedAt)) }
  FluidListRow(
    title = note.title.ifBlank { stringResource(R.string.qn_untitled) },
    subtitle = stringResource(R.string.qn_samsung_updated, date),
    onClick = onClick,
  )
}

private fun LazyListScope.samsungDifferences(review: SamsungReview, combine: () -> Unit) {
  item {
    FluidInlineMessage(message = stringResource(R.string.qn_samsung_partial), tone = FluidTone.Warning)
  }
  item {
    FluidListGroup {
      FluidListRow(title = stringResource(R.string.qn_samsung_source), subtitle = areaNames(review.source))
      FluidListDivider()
      FluidListRow(title = stringResource(R.string.qn_samsung_local), subtitle = areaNames(review.local))
      if (review.conflicts.isNotEmpty()) {
        FluidListDivider()
        FluidListRow(title = stringResource(R.string.qn_samsung_conflicts), subtitle = areaNames(review.conflicts))
      }
    }
  }
  // Keep each TalkBack announcement and text layout bounded even for a document with thousands of pages.
  fluidGroupedItems(review.pages.sorted().chunked(32), animateItems = false) { pages ->
    FluidListRow(title = stringResource(R.string.qn_samsung_pages),
      subtitle = pages.joinToString(", ") { (it + 1).toString() })
  }
  item {
    val detail = if (review.canCombine) R.string.qn_samsung_copy_detail else R.string.qn_samsung_separate
    Text(stringResource(detail), style = MaterialTheme.typography.bodyMedium)
  }
  if (review.canCombine) item {
    FluidButton(stringResource(R.string.qn_samsung_create), combine, fillWidth = true,
      grip = FluidPressGrip.YieldsToScroll)
  }
}

@Composable
private fun areaNames(areas: Set<SamsungArea>): String {
  if (areas.isEmpty()) return stringResource(R.string.qn_samsung_unchanged)
  return areas.sorted().map {
    stringResource(when (it) {
      SamsungArea.TITLE -> R.string.qn_samsung_title
      SamsungArea.PAPER -> R.string.qn_paper
      SamsungArea.SIZE -> R.string.qn_samsung_size
      SamsungArea.TEXT -> R.string.qn_samsung_text
      SamsungArea.INK -> R.string.qn_samsung_ink
      SamsungArea.IMAGES -> R.string.qn_samsung_images
      SamsungArea.PDF -> R.string.qn_pdf_label
      SamsungArea.AUDIO -> R.string.qn_voice
      SamsungArea.PAGES -> R.string.qn_samsung_page_order
      SamsungArea.UNRESOLVED -> R.string.qn_samsung_unresolved
    })
  }.joinToString(", ")
}
