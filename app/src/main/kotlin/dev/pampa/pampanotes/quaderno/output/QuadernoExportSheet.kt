package dev.pampa.pampanotes.quaderno.output

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportEstimator
import dev.pampa.pampanotes.quaderno.NotebookFormat
import kotlin.math.roundToInt

/**
 * Q8 (`LEZIONE.md` §3) · Foglio unificato pre-esportazione: scelta formato (PN / PDF / Word / Markdown),
 * modalità separata/unita, ordine note, riepilogo materiali/rasterizzazione/media mancanti, gestione elementi > A4
 * e accesso all'anteprima/regolazione manuale dei salti pagina A4 sui fogli continui.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuadernoExportSheet(
  ids: List<String>,
  format: NotebookFormat,
  separate: Boolean,
  preflight: ExportPreflight?,
  loading: Boolean,
  oversizedPolicy: OversizedPolicy,
  onSelectFormat: (NotebookFormat) -> Unit,
  onSelectSeparate: (Boolean) -> Unit,
  onSelectOversizedPolicy: (OversizedPolicy) -> Unit,
  onOpenOrder: () -> Unit,
  onOpenPaginationPreview: () -> Unit,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  preflightError: String? = null,
  /** For an assistant: straight to its app, or only the words to paste. */
  onShare: () -> Unit = {},
  onCopyText: () -> Unit = {},
) {
  val multiple = ids.size > 1
  val supportsJoin = format.choosesSeparate
  val effectiveSeparate = format.separate(ids.size, separate)
  val title = stringResource(R.string.qlottob_export_title)

  FluidGlassSheet(
    visible = true,
    onDismissRequest = onDismiss,
    paneTitle = title,
  ) {
    FluidSheetScaffold(
      title = title,
      actions = {
        val canProceed = !loading && preflightError == null &&
          preflight != null && preflight.format == format && preflight.canExport
        if (format == NotebookFormat.ASSISTANT) {
          FluidButton(stringResource(R.string.qlottocv_share), onShare, Modifier.testTag("qexport:share"), enabled = canProceed, fillWidth = true)
          FluidButton(stringResource(R.string.qlottob_export_confirm), onConfirm, Modifier.testTag("qexport:confirm"), enabled = canProceed,
            style = FluidButtonStyle.Tinted, fillWidth = true)
        } else FluidButton(
          text = stringResource(R.string.qlottob_export_confirm),
          onClick = onConfirm,
          enabled = canProceed,
          fillWidth = true,
          modifier = Modifier.testTag("qexport:confirm"),
        )
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = onDismiss,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      Text(
        stringResource(R.string.qlottob_export_format),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.semantics { heading() },
      )
      FlowRow(
        modifier = Modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        for (item in NotebookFormat.entries) {
          FluidChip(
            label = stringResource(item.label),
            selected = format == item,
            onClick = { onSelectFormat(item) },
            modifier = Modifier.testTag("qexport:format:${item.name}"),
          )
        }
      }
      Text(
        stringResource(format.description),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      if (multiple && supportsJoin) {
        val separateLabel = stringResource(R.string.qn_separate)
        val joinLabel = stringResource(R.string.qn_join)
        FluidSegmentedControl(
          options = listOf(true, false),
          selected = effectiveSeparate,
          onSelect = onSelectSeparate,
          modifier = Modifier.fillMaxWidth(),
        ) { sep ->
          if (sep) separateLabel else joinLabel
        }
        if (!effectiveSeparate) {
          FluidButton(
            text = stringResource(R.string.qn_merge_order),
            onClick = onOpenOrder,
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
          )
        }
      }

      Text(
        stringResource(R.string.qlottob_export_summary_title),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.semantics { heading() },
      )
      if (preflightError != null) {
        FluidInlineMessage(message = preflightError, tone = FluidTone.Danger)
      } else if (loading || preflight == null || preflight.format != format) {
        Text(stringResource(R.string.qlottob_export_checking), style = MaterialTheme.typography.bodyMedium)
      } else {
        FluidListGroup {
          val statsTitle = listOfNotNull(
            pluralStringResource(R.plurals.qlottob_export_notes_count, preflight.noteCount, preflight.noteCount),
            pluralStringResource(R.plurals.qlottob_export_pages_count, preflight.pageCount, preflight.pageCount),
            // For an assistant only the drawn ones are printed, and there may be none.
            if (preflight.estimatedOutputPages == 0) null else pluralStringResource(
              R.plurals.qlottob_export_output_pages_count,
              preflight.estimatedOutputPages,
              preflight.estimatedOutputPages,
            ),
          ).joinToString(" · ")
          val materialsSubtitle = stringResource(
            R.string.qlottob_export_materials_prefix,
            listOf(
              pluralStringResource(R.plurals.qlottob_export_images_count, preflight.imageCount, preflight.imageCount),
              pluralStringResource(R.plurals.qlottob_export_pdf_pages_count, preflight.pdfPageCount, preflight.pdfPageCount),
              pluralStringResource(R.plurals.qlottob_export_recordings_count, preflight.recordingCount, preflight.recordingCount),
            ).joinToString(" · "),
          )
          FluidListRow(
            title = statsTitle,
            subtitle = materialsSubtitle,
            disclosure = false,
          )
        }

        if (format == NotebookFormat.ASSISTANT) {
          val amount = remember(preflight.tokens) { java.text.NumberFormat.getIntegerInstance().format((preflight.tokens + 500) / 1000) }
          if (preflight.tokens > ExportEstimator.CHAT_MAX_TOKENS) FluidInlineMessage(message = stringResource(R.string.qlottocv_too_much, amount), tone = FluidTone.Warning)
          else Text(stringResource(R.string.qlottocv_tokens, amount), style = MaterialTheme.typography.bodyMedium)
          FluidButton(stringResource(R.string.qlottocv_copy), onCopyText, Modifier.testTag("qexport:copy-text"), style = FluidButtonStyle.Tinted, fillWidth = true)
        }
        if (preflight.hasUnverifiedConversion) {
          FluidInlineMessage(message = stringResource(R.string.qn_delivery_incomplete), tone = FluidTone.Warning)
        }
        if (preflight.willRasterizePdf) {
          FluidInlineMessage(message = stringResource(if (format == NotebookFormat.PDF) R.string.qlottocq_pdf_words else R.string.qlottob_export_raster_pdf), tone = FluidTone.Info)
        }
        if (preflight.willRasterizeDenseInk) {
          FluidInlineMessage(message = stringResource(R.string.qlottob_export_raster_ink), tone = FluidTone.Info)
        }
        if (preflight.missingRequiredMediaCount > 0) {
          val msgRes = if (format == NotebookFormat.PN) R.string.qlottob_export_missing_pn else R.string.qlottob_export_missing_visual
          FluidInlineMessage(
            message = stringResource(msgRes, preflight.missingRequiredMediaCount),
            tone = FluidTone.Danger,
          )
        }
        if (preflight.missingOptionalAudioCount > 0) {
          FluidInlineMessage(
            message = pluralStringResource(
              R.plurals.qlottob_export_missing_audio_info,
              preflight.missingOptionalAudioCount,
              preflight.missingOptionalAudioCount,
            ),
            tone = FluidTone.Warning,
          )
        }
        if (format == NotebookFormat.WORD && preflight.figureOutsidePageNotes.isNotEmpty()) {
          FluidInlineMessage(
            message = stringResource(R.string.qlottob_export_figure_outside),
            tone = FluidTone.Danger,
            action = stringResource(R.string.qlottob_export_use_pdf),
            onClick = { onSelectFormat(NotebookFormat.PDF) },
          )
        }
        if (format == NotebookFormat.PDF && preflight.oversizedElements.isNotEmpty()) {
          if (preflight.oversizedElements.any { it.marginLine }) {
            FluidInlineMessage(message = stringResource(R.string.qap_margin_line), tone = FluidTone.Info)
          }
          val adjustable = preflight.oversizedElements.count { !it.marginLine }
          if (adjustable > 0) {
            val splitLabel = stringResource(R.string.qlottob_export_oversized_split)
            val fitLabel = stringResource(R.string.qlottob_export_oversized_fit)
            FluidInlineMessage(
              message = stringResource(R.string.qlottob_export_oversized_notice, adjustable),
              tone = FluidTone.Warning,
            )
            FluidSegmentedControl(
              options = listOf(OversizedPolicy.SPLIT, OversizedPolicy.FIT_PAGE),
              selected = oversizedPolicy,
              onSelect = onSelectOversizedPolicy,
              modifier = Modifier.fillMaxWidth(),
            ) { policy ->
              if (policy == OversizedPolicy.SPLIT) splitLabel else fitLabel
            }
          }
        }
        if (format == NotebookFormat.PDF && preflight.hasContinuousSheets) {
          FluidButton(
            text = stringResource(R.string.qlottob_export_pagination_button),
            onClick = onOpenPaginationPreview,
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            modifier = Modifier.testTag("qexport:pagination"),
          )
        }
      }
    }
  }
}

/**
 * Q8 (`LEZIONE.md` §3) · Anteprima e regolazione manuale accessibile dei salti pagina A4 per i fogli continui.
 * Mostra le pagine calcolate dalla stampa e fornisce etichette TalkBack numerate per ciascun taglio.
 */
@Composable
internal fun PdfPaginationPreviewSheet(
  sheets: List<ContinuousSheetInfo>,
  manualBreaks: Map<String, List<Float>>,
  onUpdateBreaks: (pageKey: String, breaks: List<Float>) -> Unit,
  onResetBreaks: (pageKey: String) -> Unit,
  onDone: () -> Unit,
) {
  val title = stringResource(R.string.qlottob_pagination_title)
  FluidGlassSheet(
    visible = true,
    onDismissRequest = onDone,
    paneTitle = title,
  ) {
    FluidSheetScaffold(
      title = title,
      message = stringResource(R.string.qlottob_pagination_subtitle),
      actions = {
        FluidButton(text = stringResource(R.string.qpage_done), onClick = onDone, fillWidth = true)
      },
    ) {
      for (sheet in sheets) {
        val key = sheet.key
        val requested = manualBreaks[key] ?: manualBreaks[sheet.pageId]
        val current = requested ?: sheet.autoBreaks
        val ready = requested == sheet.requested
        val step = manualStep(sheet.a4Capacity)
        val noteLabel = sheet.noteTitle.ifBlank { stringResource(R.string.note_untitled) }.let { note ->
          sheet.number?.let { pluralStringResource(R.plurals.qlottoby_pages_of, 1, note, "$it") } ?: note
        }
        // Two rolls in a note have the same cuts: heard one by one, each says whose it is.
        val whose = if (sheet.number == null) "" else " · $noteLabel"
        Text(
          noteLabel,
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.semantics { heading() },
        )

        // Use the writer's actual page boundaries, including manual and fitted slices.
        if (!ready) {
          Text(stringResource(R.string.qlottob_export_checking))
          continue
        }
        val effectiveSlices = sheet.slices
        FluidListGroup {
          for (i in effectiveSlices.indices) {
            if (i > 0) FluidListDivider()
            val slice = effectiveSlices[i]
            val fromY = slice.top
            val toY = slice.bottom
            FluidListRow(
              title = stringResource(
                R.string.qlottob_pagination_page_row,
                i + 1,
                fromY.roundToInt(),
                toY.roundToInt(),
              ),
              subtitle = if (slice.fitToPage) stringResource(
                R.string.qap_fit_slice,
                ((sheet.a4Capacity / (toY - fromY)) * 100).roundToInt().coerceIn(1, 100),
              ) else "",
              disclosure = false,
            )
          }
        }

        // Controlli per regolare ciascun taglio
        current.forEachIndexed { idx, cutY ->
          val pct = ((cutY / sheet.pageHeight) * 100f).roundToInt().coerceIn(1, 99)
          val breakLabel = stringResource(R.string.qlottob_pagination_break_label, idx + 1, pct)
          Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          ) {
            Text(
              text = breakLabel,
              style = MaterialTheme.typography.labelLarge,
              modifier = Modifier.weight(1f),
            )
            val minY = (current.getOrNull(idx - 1) ?: 0f) + step
            val maxY = (current.getOrNull(idx + 1) ?: sheet.pageHeight) - step
            FluidBarAction(
              icon = FluidIcons.ExpandLess,
              contentDescription = "${stringResource(R.string.qlottob_pagination_move_up)} · $breakLabel$whose",
              onClick = {
                val moved = (cutY - step).coerceIn(minY, maxY)
                onUpdateBreaks(key, current.toMutableList().apply { set(idx, moved) })
              },
              enabled = minY <= maxY && cutY - step >= minY,
            )
            FluidBarAction(
              icon = FluidIcons.ExpandMore,
              contentDescription = "${stringResource(R.string.qlottob_pagination_move_down)} · $breakLabel$whose",
              onClick = {
                val moved = (cutY + step).coerceIn(minY, maxY)
                onUpdateBreaks(key, current.toMutableList().apply { set(idx, moved) })
              },
              enabled = minY <= maxY && cutY + step <= maxY,
            )
            FluidBarAction(
              icon = FluidIcons.Close,
              contentDescription = "${stringResource(R.string.qlottob_pagination_remove)} · $breakLabel$whose",
              onClick = {
                onUpdateBreaks(key, current.filterIndexed { i, _ -> i != idx })
              },
            )
          }
        }

        // A continuous sheet can be much taller than the last A4 in the PDF.
        // Add within a previewed page, never in the unused space beyond it.
        val longest = effectiveSlices.maxByOrNull { it.bottom - it.top }
        val midpoint = longest?.let { it.top + (it.bottom - it.top) / 2f }
        val canAdd = midpoint != null && midpoint > 1f && midpoint < sheet.pageHeight - 1f &&
          midpoint !in current && current.size < MAX_PRINT_PAGES - 1 && effectiveSlices.size < MAX_PRINT_PAGES
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
        ) {
          fun about(text: String) = if (whose.isEmpty()) Modifier else Modifier.semantics { contentDescription = text + whose }
          val add = stringResource(R.string.qlottob_pagination_add)
          val automatic = stringResource(R.string.qlottob_pagination_auto)
          FluidButton(
            text = add,
            modifier = about(add),
            onClick = {
              if (canAdd) onUpdateBreaks(key, (current + midpoint).sorted())
            },
            enabled = canAdd,
            style = FluidButtonStyle.Tinted,
            grip = FluidPressGrip.YieldsToScroll,
          )
          FluidButton(
            text = automatic,
            modifier = about(automatic),
            onClick = { onResetBreaks(key) },
            style = FluidButtonStyle.Plain,
            grip = FluidPressGrip.YieldsToScroll,
          )
        }
      }
    }
  }
}
