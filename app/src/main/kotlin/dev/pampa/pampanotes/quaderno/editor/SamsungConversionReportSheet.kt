package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Image
import dev.antigravity.fluidengine.ui.fluid.icons.PictureAsPdf
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.ConversionNotice
import dev.pampa.pampanotes.quaderno.conversionMessage

/**
 * Q6 (`DOCUMENTO.md` §10) · Foglio azionabile per il report di conversione Samsung Notes:
 * - mostra l'elenco per pagina delle immagini mancanti / elementi saltati con salto diretto «Vai a pagina N»;
 * - consente di ritentare la conversione in modo non distruttivo dal file `.sdocx` privato (quando presente e nota non bloccata);
 * - consente di allegare subito un'immagine o un PDF di riferimento alla nota.
 */
@Composable
internal fun SamsungConversionReportSheet(
  visible: Boolean,
  notice: ConversionNotice,
  hasSource: Boolean,
  readingOnly: Boolean,
  locked: Boolean,
  /** Where a page of the file is now, from zero. */
  placeOf: (Int) -> Int?,
  onGoToPage: (Int) -> Unit,
  onRetryConversion: (() -> Unit)? = null,
  onAttachImage: (() -> Unit)? = null,
  onAttachPdf: (() -> Unit)? = null,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlottoc_samsung_report_title)
  FluidGlassSheet(
    visible = visible,
    onDismissRequest = onDismiss,
    paneTitle = title,
  ) {
    FluidSheetScaffold(
      title = title,
      message = conversionMessage(notice, hasSource = hasSource),
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_close),
          onClick = onDismiss,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      val actionablePages = notice.pages
      if (actionablePages.isNotEmpty()) {
        FluidListGroup {
          actionablePages.forEachIndexed { idx, issue ->
            if (idx > 0) FluidListDivider()
            // The number is the one of the file. Here the page can be somewhere else, or have been taken away.
            val place = placeOf(issue.pageIndex)
            val goPageLabel = stringResource(R.string.qlottoc_samsung_go_page, (place ?: issue.pageIndex) + 1)
            val now = when (place) {
              null -> stringResource(R.string.qlottocl_page_gone)
              issue.pageIndex -> null
              else -> stringResource(R.string.qlottocl_page_now, place + 1)
            }
            val detailText = if (issue.missingImages == 0 && issue.skippedObjects == 0) {
              stringResource(R.string.qn_times_unconfirmed)
            } else {
              listOf(
                pluralStringResource(R.plurals.qlottoc_samsung_missing_images, issue.missingImages, issue.missingImages),
                pluralStringResource(R.plurals.qlottoc_samsung_skipped_objects, issue.skippedObjects, issue.skippedObjects),
              ).joinToString(" · ")
            }
            FluidListRow(
              title = stringResource(R.string.qlottoc_samsung_page_row, issue.pageIndex + 1),
              subtitle = listOfNotNull(detailText, now).joinToString("\n"),
              leading = { Icon(FluidIcons.Description, contentDescription = null) },
              onClick = if (place == null) null else ({
                onDismiss()
                onGoToPage(issue.pageIndex)
              }),
              modifier = Modifier
                .testTag("qsamsung:page:${issue.pageIndex}")
                .then(if (place == null) Modifier else Modifier.semantics { onClick(label = goPageLabel, action = null) }),
            )
          }
        }
      }

      if (!readingOnly && !locked && onRetryConversion != null) {
        if (hasSource) {
          FluidButton(
            text = stringResource(R.string.qlottoc_samsung_retry),
            onClick = {
              onDismiss()
              onRetryConversion()
            },
            style = FluidButtonStyle.Tinted,
            leading = { Icon(FluidIcons.Refresh, contentDescription = null) },
            fillWidth = true,
            modifier = Modifier.testTag("qsamsung:retry"),
          )
        } else {
          FluidInlineMessage(
            message = stringResource(R.string.qlottoc_samsung_retry_unavailable),
            tone = FluidTone.Info,
          )
        }
      }

      if (!readingOnly && onAttachImage != null) {
        FluidButton(
          text = stringResource(R.string.qlottoc_samsung_attach_image),
          onClick = {
            onDismiss()
            onAttachImage()
          },
          style = FluidButtonStyle.Plain,
          leading = { Icon(FluidIcons.Image, contentDescription = null) },
          fillWidth = true,
          modifier = Modifier.testTag("qsamsung:attach-image"),
        )
      }

      if (!readingOnly && !locked && onAttachPdf != null) {
        FluidButton(
          text = stringResource(R.string.qlottoc_samsung_attach_pdf),
          onClick = {
            onDismiss()
            onAttachPdf()
          },
          style = FluidButtonStyle.Plain,
          leading = { Icon(FluidIcons.PictureAsPdf, contentDescription = null) },
          fillWidth = true,
          modifier = Modifier.testTag("qsamsung:attach-pdf"),
        )
      }
    }
  }
}
