package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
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
import dev.pampa.pampanotes.core.quaderno.model.MissingMediaKind
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.missingMediaItems
import dev.pampa.pampanotes.quaderno.formatDiskBytes

@Composable
internal fun WaitingMedia(
  page: NotePage,
  missingMedia: Set<String>,
  noteMissingCount: Int = 0,
  onClick: (() -> Unit)? = null,
) {
  if (missingMedia.isEmpty()) return
  val pdf = page.pdf?.let { it.asset.sha256 in missingMedia } == true
  val images = page.images.count { it.asset.sha256 in missingMedia }
  val message = when {
    pdf && images > 0 -> pluralStringResource(R.plurals.qn_waiting_pdf_images, images, images)
    pdf -> stringResource(R.string.qn_waiting_pdf)
    images > 0 -> pluralStringResource(R.plurals.qn_waiting_images, images, images)
    noteMissingCount > 0 -> pluralStringResource(R.plurals.qlottof_missing_banner_note, noteMissingCount, noteMissingCount)
    else -> return
  }
  if (onClick == null) {
    Text(
      text = message,
      modifier = Modifier.padding(horizontal = FluidScreenDefaults.HorizontalPadding, vertical = 4.dp)
        .semantics { liveRegion = LiveRegionMode.Polite },
      style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurface,
    )
    return
  }
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = FluidMetrics.TouchTarget)
      .fluidPressable(onClick = onClick, role = Role.Button)
      .padding(horizontal = FluidScreenDefaults.HorizontalPadding, vertical = 6.dp)
      .testTag("qmissing:banner")
      .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    Icon(
      FluidIcons.Warning,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.error,
    )
    Column(Modifier.weight(1f)) {
      Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
      )
      if (pdf || images > 0) {
        Text(
          text = stringResource(R.string.qlottof_missing_banner_tap),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }
    Icon(
      FluidIcons.ChevronRight,
      contentDescription = null,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
  }
}

/**
 * Lotto F · Foglio di dettaglio azionabile per `NotebookDocument.missingMedia`:
 * elenca ogni allegato mancante (tipo, pagine/registrazioni impattate, peso atteso, SHA breve) con guida ripristino locale.
 */
@Composable
internal fun MissingMediaSheet(
  note: NotebookDocument,
  visible: Boolean,
  onDismiss: () -> Unit,
) {
  val items = remember(note.pages, note.recordings, note.originals, note.missingMedia) {
    note.missingMediaItems()
  }
  val title = stringResource(R.string.qlottof_missing_sheet_title, items.size)
  FluidGlassSheet(
    visible = visible && items.isNotEmpty(),
    onDismissRequest = onDismiss,
    paneTitle = title,
  ) {
    FluidSheetScaffold(
      title = title,
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_close),
          onClick = onDismiss,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      FluidInlineMessage(
        message = stringResource(R.string.qlottof_missing_recovery_hint),
        tone = FluidTone.Info,
      )
      FluidListGroup {
        items.forEachIndexed { idx, item ->
          if (idx > 0) FluidListDivider()
          val (icon, kindLabel) = when (item.kind) {
            MissingMediaKind.PDF -> FluidIcons.PictureAsPdf to stringResource(R.string.qlottof_missing_kind_pdf)
            MissingMediaKind.IMAGE -> FluidIcons.Image to stringResource(R.string.qlottof_missing_kind_image)
            MissingMediaKind.AUDIO -> FluidIcons.AudioFile to stringResource(R.string.qlottof_missing_kind_audio)
            MissingMediaKind.ORIGINAL -> FluidIcons.Description to stringResource(R.string.qlottof_missing_kind_original)
          }
          val location = when {
            item.pageNumbers.isNotEmpty() ->
              stringResource(R.string.qlottof_missing_pages_label, item.pageNumbers.joinToString(", "))
            item.recordingNames.isNotEmpty() -> item.recordingNames.joinToString(", ")
            else -> ""
          }
          val rowTitle = if (location.isBlank()) kindLabel else "$kindLabel · $location"
          val rowSubtitle = stringResource(
            R.string.qlottof_missing_sha_bytes,
            formatDiskBytes(item.expectedBytes),
            item.shortSha,
          )
          FluidListRow(
            title = rowTitle,
            subtitle = rowSubtitle,
            leading = { Icon(icon, contentDescription = null) },
            disclosure = false,
            modifier = Modifier.testTag("qmissing:item:${item.shortSha}"),
          )
        }
      }
    }
  }
}
