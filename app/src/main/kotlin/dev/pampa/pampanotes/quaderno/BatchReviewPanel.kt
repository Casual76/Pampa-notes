package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.model.ConversionNotice
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import kotlinx.coroutines.launch

@Composable
internal fun BatchReviewPanel(
  review: BatchReview,
  canTranscribe: Boolean,
  dismiss: () -> Unit,
  confirm: (Boolean) -> Unit,
  route: TranscriptionPreferences? = null,
) {
  val title = stringResource(R.string.qn_batch_title)
  val count = review.notes.size
  val offerTranscription = count > 0 && review.hasAudio && canTranscribe
  var transcribe by remember(review, offerTranscription, route) { mutableStateOf(false) }
  val conversions = remember(review) { review.notes.count { it.conversion != null } }
  val warnings = remember(review) { review.legacy.filterNot { it == LegacyWarning.SECTION_UNKNOWN } }
  val toCheck = remember(review) { review.toCheck }
  var onlyToCheck by rememberSaveable(review.notes.firstOrNull()?.id) { mutableStateOf(false) }
  // How many notes go in each folder, in the order in which they were found.
  val places = remember(review) { if (review.folders == null) emptyList() else review.notes.groupingBy { it.folderId }.eachCount().map { (id, notes) -> review.names[id].orEmpty() to notes } }

  FluidGlassModalPortal(visible = true, onDismissRequest = dismiss,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    FluidSheetScaffold(
      title = title,
      scrollable = false,
      actions = {
        // Keep the decision reachable even after a long list, leaving room for the review in short windows.
        BoxWithConstraints {
          Column(
            Modifier.heightIn(max = maxHeight / 2).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.ActionGap),
          ) {
            if (count > 0) {
              FluidButton(stringResource(R.string.qn_batch_confirm, count),
                { confirm(offerTranscription && transcribe) }, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
              FluidButton(stringResource(R.string.qn_cancel), dismiss, fillWidth = true,
                style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll)
            } else {
              FluidButton(stringResource(R.string.qn_close), dismiss, fillWidth = true)
            }
          }
        }
      },
    ) {
      val list = rememberLazyListState()
      LazyColumn(
        Modifier.fillMaxWidth().reviewKeys(list),
        state = list,
        verticalArrangement = Arrangement.spacedBy(LocalFluidItemSpacing.current),
      ) {
        item {
          Text(stringResource(R.string.qn_batch_summary, review.sourceCount, count, review.failures.size),
            style = MaterialTheme.typography.bodyLarge)
        }
        if (review.others > 0) item {
          Text(pluralStringResource(R.plurals.qlottocl_others, review.others, review.others), style = MaterialTheme.typography.bodyMedium)
        }
        if (count == 0) item {
          Text(stringResource(R.string.qn_batch_empty), style = MaterialTheme.typography.titleMedium)
        }
        if (LegacyWarning.SECTION_UNKNOWN in review.legacy) item {
          FluidInlineMessage(message = stringResource(LegacyWarning.SECTION_UNKNOWN.message()), tone = FluidTone.Warning)
        }
        if (conversions > 0) item {
          FluidInlineMessage(
            title = stringResource(R.string.qn_batch_check_copies, conversions),
            message = stringResource(R.string.qn_batch_originals),
            tone = FluidTone.Warning,
          )
        }
        if (review.unverifiedVoice.isNotEmpty()) item {
          FluidInlineMessage(message = stringResource(R.string.qn_audio_check), tone = FluidTone.Warning)
        }
        if (offerTranscription) item {
          if (route != null) TranscriptionDestination(review.recordingCount, route)
          FluidListGroup {
            FluidToggleRow(stringResource(R.string.qn_batch_transcribe), transcribe, { transcribe = it })
          }
        }
        if (warnings.isNotEmpty()) {
          item { FluidSectionHeader(stringResource(R.string.qn_batch_legacy)) }
          fluidGlassGroups(warnings, key = "legacy") {
            FluidListRow(title = stringResource(it.message()), subtitle = "")
          }
        }
        if (review.failures.isNotEmpty()) {
          item { FluidSectionHeader(stringResource(R.string.qn_batch_excluded, review.failures.size)) }
          fluidGroupedItems(review.failures, material = FluidGroupedMaterial.Tinted, animateItems = false) {
            FluidListRow(title = it.name, subtitle = stringResource(it.reason))
          }
        }
        if (review.closed.isNotEmpty()) {
          item { FluidSectionHeader(stringResource(R.string.qlottocl_closed)) }
          fluidGroupedItems(review.closed, material = FluidGroupedMaterial.Tinted, animateItems = false) {
            FluidListRow(title = it.name, subtitle = stringResource(it.reason))
          }
        }
        if (places.isNotEmpty()) {
          item { FluidSectionHeader(stringResource(R.string.qlottocl_where)) }
          fluidGroupedItems(places, material = FluidGroupedMaterial.Tinted, animateItems = false) { (path, notes) ->
            FluidListRow(title = path.ifBlank { stringResource(R.string.qlibrary_root) }, subtitle = pluralStringResource(R.plurals.qlottocl_notes, notes, notes))
          }
        }
        if (toCheck.isNotEmpty()) item {
          FluidListGroup {
            FluidToggleRow(stringResource(R.string.qlottocl_only_to_check, toCheck.size), onlyToCheck, { onlyToCheck = it })
          }
        }
        if (count > 0) {
          item { FluidSectionHeader(stringResource(R.string.qn_batch_ready)) }
          fluidGroupedItems(if (onlyToCheck) toCheck else review.notes, key = { it.id }, material = FluidGroupedMaterial.Tinted,
            animateItems = false) { note ->
            FluidListRow(
              title = note.title.ifBlank { stringResource(R.string.qn_untitled) },
              eyebrow = if (review.folders == null) null else review.names[note.folderId].orEmpty().ifBlank { stringResource(R.string.qlibrary_root) },
              subtitle = listOfNotNull(note.conversion?.let { conversionDetails(it) },
                if (note.id in review.unverifiedVoice) stringResource(R.string.qn_part_check) else null).joinToString("\n"),
            )
          }
        }
      }
    }
  }
}

@Composable
internal fun TranscriptionDestination(count: Int, route: TranscriptionPreferences) {
  val message = when {
    route.computer && route.local == LocalMode.ALWAYS -> R.string.qn_import_voice_both
    route.computer && route.local == LocalMode.CHARGING -> R.string.qn_import_voice_dual_charging
    route.computer -> R.string.qn_import_voice_pc
    route.local == LocalMode.CHARGING -> R.string.qn_import_voice_charging
    else -> R.string.qn_import_voice_local
  }
  Text(stringResource(R.string.qn_import_voice_count, count, stringResource(message)),
    style = MaterialTheme.typography.bodyMedium)
}

// One tab stop lets the keyboard scroll even when the entire list is read-only.
@Composable
private fun Modifier.reviewKeys(list: LazyListState): Modifier {
  val scope = rememberCoroutineScope()
  return onKeyEvent { event ->
    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
    val page = list.layoutInfo.viewportSize.height.toFloat()
    when (event.key) {
      Key.PageDown -> scope.launch { list.scrollBy(page) }
      Key.PageUp -> scope.launch { list.scrollBy(-page) }
      Key.MoveHome -> scope.launch { list.scrollToItem(0) }
      Key.MoveEnd -> scope.launch { list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) }
      else -> return@onKeyEvent false
    }
    true
  }.focusable()
}

// A reimported .pn can carry a conversion notice without carrying the original Samsung file.
@Composable
private fun conversionDetails(notice: ConversionNotice): String {
  val lines = mutableListOf(stringResource(R.string.qn_converted))
  if (notice.missingImages > 0 || notice.skippedObjects > 0) {
    lines += stringResource(R.string.qn_skipped, notice.missingImages, notice.skippedObjects)
  }
  if (notice.uncertainTiming) lines += stringResource(R.string.qn_times_unconfirmed)
  return lines.joinToString("\n")
}

private fun LegacyWarning.message(): Int = when (this) {
  LegacyWarning.SECTION_UNKNOWN -> R.string.qn_legacy_unknown
  LegacyWarning.MARKDOWN_AS_PLAIN_TEXT -> R.string.qn_legacy_warning
  LegacyWarning.METADATA_PRIVATE_ONLY -> R.string.qn_batch_metadata
  LegacyWarning.SOURCES_PRIVATE_ONLY -> R.string.qn_batch_sources
  LegacyWarning.SOURCES_MISSING -> R.string.qn_legacy_sources
  LegacyWarning.EMPTY_SOURCES_METADATA_ONLY -> R.string.qn_batch_empty_sources
  LegacyWarning.SURFACES_NOT_EDITABLE -> R.string.qn_batch_surfaces
  LegacyWarning.AUDIO_DURATION_UNKNOWN -> R.string.qn_legacy_audio
  LegacyWarning.AUDIO_FORMAT_UNVERIFIED -> R.string.qn_batch_audio_format
  LegacyWarning.IMPLICIT_RAW_SELECTION -> R.string.qn_batch_raw
  LegacyWarning.TIMINGS_PRIVATE_ONLY -> R.string.qn_batch_timings
  LegacyWarning.UNSELECTED_VERSIONS_PRIVATE_ONLY -> R.string.qn_batch_versions
}
