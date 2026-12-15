package dev.pampa.pampanotes.quaderno.output

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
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
import dev.pampa.pampanotes.quaderno.NotebookFormat
import kotlin.math.ceil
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
) {
  val multiple = ids.size > 1
  val supportsJoin = format == NotebookFormat.PN || format == NotebookFormat.PDF
  val effectiveSeparate = if (!multiple) false else if (!supportsJoin) true else separate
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
        FluidButton(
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
          FluidListRow(
            title = stringResource(
              R.string.qlottob_export_stats,
              preflight.noteCount,
              preflight.pageCount,
              preflight.estimatedOutputPages,
            ),
            subtitle = stringResource(
              R.string.qlottob_export_materials,
              preflight.imageCount,
              preflight.pdfPageCount,
              preflight.recordingCount,
            ),
            disclosure = false,
          )
        }

        if (preflight.hasUnverifiedConversion) {
          FluidInlineMessage(message = stringResource(R.string.qn_delivery_incomplete), tone = FluidTone.Warning)
        }
        if (preflight.willRasterizePdf) {
          FluidInlineMessage(message = stringResource(R.string.qlottob_export_raster_pdf), tone = FluidTone.Info)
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
            message = stringResource(R.string.qlottob_export_missing_audio_info, preflight.missingOptionalAudioCount),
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
          val splitLabel = stringResource(R.string.qlottob_export_oversized_split)
          val fitLabel = stringResource(R.string.qlottob_export_oversized_fit)
          FluidInlineMessage(
            message = stringResource(R.string.qlottob_export_oversized_notice, preflight.oversizedElements.size),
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
 * Calcola le pagine risultanti tenendo conto dei tagli automatici sui segmenti più lunghi di un A4,
 * impone il limite [MAX_PRINT_PAGES] e fornisce etichette TalkBack numerate per ciascun taglio.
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
        val current = manualBreaks[key] ?: manualBreaks[sheet.pageId] ?: sheet.autoBreaks
        val step = (sheet.a4Capacity * 0.05f).coerceAtLeast(24f)
        val noteLabel = sheet.noteTitle.ifBlank { stringResource(R.string.note_untitled) }
        Text(
          noteLabel,
          style = MaterialTheme.typography.titleSmall,
          modifier = Modifier.semantics { heading() },
        )

        // Elenco pagine risultanti effettive (inclusi i sub-tagli automatici se un segmento supera a4Capacity).
        val effectiveSlices = previewEffectiveRanges(sheet.pageHeight, sheet.a4Capacity, current)
        FluidListGroup {
          for (i in effectiveSlices.indices) {
            if (i > 0) FluidListDivider()
            val (fromY, toY) = effectiveSlices[i]
            FluidListRow(
              title = stringResource(
                R.string.qlottob_pagination_page_row,
                i + 1,
                fromY.roundToInt(),
                toY.roundToInt(),
              ),
              subtitle = "",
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
              contentDescription = "${stringResource(R.string.qlottob_pagination_move_up)} · $breakLabel",
              onClick = {
                val moved = (cutY - step).coerceIn(minY, maxY)
                onUpdateBreaks(key, current.toMutableList().apply { set(idx, moved) })
              },
              enabled = cutY - step >= minY,
            )
            FluidBarAction(
              icon = FluidIcons.ExpandMore,
              contentDescription = "${stringResource(R.string.qlottob_pagination_move_down)} · $breakLabel",
              onClick = {
                val moved = (cutY + step).coerceIn(minY, maxY)
                onUpdateBreaks(key, current.toMutableList().apply { set(idx, moved) })
              },
              enabled = cutY + step <= maxY,
            )
            FluidBarAction(
              icon = FluidIcons.Close,
              contentDescription = "${stringResource(R.string.qlottob_pagination_remove)} · $breakLabel",
              onClick = {
                onUpdateBreaks(key, current.filterIndexed { i, _ -> i != idx })
              },
            )
          }
        }

        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
        ) {
          FluidButton(
            text = stringResource(R.string.qlottob_pagination_add),
            onClick = {
              val bounds = listOf(0f) + current.sorted() + listOf(sheet.pageHeight)
              var bestIdx = 0
              var bestSpan = 0f
              for (i in 0 until bounds.lastIndex) {
                val span = bounds[i + 1] - bounds[i]
                if (span > bestSpan) {
                  bestSpan = span
                  bestIdx = i
                }
              }
              val mid = (bounds[bestIdx] + bounds[bestIdx + 1]) / 2f
              if (mid > 1f && mid < sheet.pageHeight - 1f && effectiveSlices.size < MAX_PRINT_PAGES) {
                onUpdateBreaks(key, (current + mid).sorted())
              }
            },
            enabled = current.size < MAX_PRINT_PAGES - 1 && effectiveSlices.size < MAX_PRINT_PAGES,
            style = FluidButtonStyle.Tinted,
            grip = FluidPressGrip.YieldsToScroll,
          )
          FluidButton(
            text = stringResource(R.string.qlottob_pagination_auto),
            onClick = { onResetBreaks(key) },
            style = FluidButtonStyle.Plain,
            grip = FluidPressGrip.YieldsToScroll,
          )
        }
      }
    }
  }
}

private fun previewEffectiveRanges(
  pageHeight: Float,
  capacity: Float,
  manualBreaks: List<Float>,
): List<Pair<Float, Float>> {
  val clean = manualBreaks.filter { it.isFinite() && it > 1f && it < pageHeight - 1f }.sorted().distinct()
  val checkpoints = clean + pageHeight
  val out = mutableListOf<Pair<Float, Float>>()
  var top = 0f
  for (end in checkpoints) {
    if (end <= top + 0.5f) continue
    val span = end - top
    if (span <= capacity + 0.5f) {
      out += top to end
      top = end
    } else {
      val subPages = ceil((span / capacity).toDouble()).toInt().coerceAtLeast(1)
      val subStep = span / subPages
      repeat(subPages) { idx ->
        if (out.size >= MAX_PRINT_PAGES) return out
        val subEnd = if (idx == subPages - 1) end else minOf(top + subStep, end)
        out += top to subEnd
        top = subEnd
      }
    }
    if (out.size >= MAX_PRINT_PAGES) break
  }
  return out
}
