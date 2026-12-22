package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.storage.NoteDetailsSummary
import dev.pampa.pampanotes.ui.common.Formats
import java.text.DateFormat
import java.util.Date

/**
 * Lotto E (`ESPERIENZA.md:26`) · Scheda proprietà e statistiche di una nota (peso su disco, pagine, parole, tratti,
 * nastri, immagini, registrazioni, media in attesa, date, percorso cartella e tag).
 * D54 fail-closed: per note protette non sbloccate mostra solo metadati sicuri e nasconde conteggi e tag.
 */
@Composable
internal fun NoteDetailsSheet(
  summary: NoteDetailsSummary?,
  folderName: String,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlottoe_details_title)
  FluidGlassSheet(
    visible = summary != null,
    onDismissRequest = onDismiss,
    paneTitle = title,
  ) {
    val item = summary ?: return@FluidGlassSheet
    val locale = fluidFormatLocale()
    val createdLabel = remember(locale, item.info.createdAt) {
      DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(item.info.createdAt))
    }
    val updatedLabel = remember(locale, item.info.updatedAt) {
      DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).format(Date(item.info.updatedAt))
    }
    val noteTitle = item.info.title.ifBlank { stringResource(R.string.qlibrary_untitled) }
    FluidSheetScaffold(
      title = title,
      message = noteTitle,
      actions = {
        FluidButton(stringResource(R.string.qn_close), onDismiss, style = FluidButtonStyle.Plain, fillWidth = true)
      },
    ) {
      if (item.contentProtected) {
        FluidInlineMessage(
          message = stringResource(R.string.qlottoe_details_protected_note),
          tone = FluidTone.Info,
          modifier = Modifier.testTag("qdetails:protected"),
        )
      }
      FluidListGroup(modifier = Modifier.testTag("qdetails:list")) {
        DetailRow(stringResource(R.string.qlottoe_details_folder), folderName)
        FluidListDivider()
        DetailRow(stringResource(R.string.qlottoe_details_size), formatDiskBytes(item.fileBytes))
        if (!item.contentProtected) {
          FluidListDivider()
          val pageValue = if (item.paginated) item.pageCount.toString()
            else stringResource(R.string.qlottoe_details_continuous)
          DetailRow(stringResource(R.string.qlottoe_details_pages), pageValue)
          FluidListDivider()
          DetailRow(stringResource(R.string.qlottoe_details_words), item.wordCount.toString())
          FluidListDivider()
          DetailRow(stringResource(R.string.qlottoe_details_strokes), item.strokeCount.toString())
          if (item.tapeCount > 0) {
            FluidListDivider()
            DetailRow(stringResource(R.string.qlottoe_details_tapes), item.tapeCount.toString())
          }
          FluidListDivider()
          DetailRow(stringResource(R.string.qlottoe_details_images), item.imageCount.toString())
          FluidListDivider()
          val recValue = if (item.recordingCount == 0) "0"
            else "${item.recordingCount} · ${Formats.duration(item.recordingDurationMs)}"
          DetailRow(stringResource(R.string.qlottoe_details_recordings), recValue)
          FluidListDivider()
          DetailRow(
            stringResource(R.string.qlottoe_details_pdf),
            stringResource(if (item.hasPdf) R.string.qlottoe_details_yes else R.string.qlottoe_details_no),
          )
          if (item.missingMediaCount > 0) {
            FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.qlottoe_details_missing_media),
              subtitle = "",
              disclosure = false,
              badge = { FluidStatusBadge(item.missingMediaCount.toString(), tone = FluidTone.Danger) },
            )
          }
        }
        FluidListDivider()
        DetailRow(stringResource(R.string.qlottoe_details_created), createdLabel)
        FluidListDivider()
        DetailRow(stringResource(R.string.qlottoe_details_updated), updatedLabel)
      }
      if (!item.contentProtected && item.info.tags.isNotEmpty()) {
        FluidSectionHeader(
          stringResource(R.string.qlottoe_details_tags),
          modifier = Modifier.semantics { heading() },
        )
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
        ) {
          for (tag in item.info.tags.sorted()) {
            FluidStatusBadge(tag, tone = FluidTone.Primary)
          }
        }
      }
    }
  }
}

/** A number stays at the end of the row; a folder, a date or large text goes under its name, where it can wrap. */
@Composable
private fun DetailRow(label: String, value: String) {
  val below = value.length > 14 || LocalDensity.current.fontScale > 1.3f
  FluidListRow(
    title = label,
    subtitle = if (below) value else "",
    disclosure = false,
    badge = if (below) null else ({
      Text(
        text = value,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }),
  )
}

internal fun formatDiskBytes(bytes: Long): String = when {
  bytes < 1024L -> "$bytes B"
  bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KiB", bytes / 1024.0)
  else -> String.format(java.util.Locale.US, "%.2f MiB", bytes / (1024.0 * 1024.0))
}
