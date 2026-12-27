package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationDialog
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageFormat
import dev.pampa.pampanotes.core.quaderno.model.PageOrientation
import dev.pampa.pampanotes.core.quaderno.model.PageSize
import dev.pampa.pampanotes.core.quaderno.model.PaperSpacing
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.PaperTint
import dev.pampa.pampanotes.core.quaderno.model.pageSize
import dev.pampa.pampanotes.core.quaderno.model.referenceShortSide

/** N2a / N6b · Le scelte del formato, nell'ordine in cui si offrono (A4, A5, Letter, Quadrata). */
internal val pageFormatChoices = listOf(
  Triple(PageFormat.A4, PageOrientation.PORTRAIT, R.string.qpage_a4_portrait),
  Triple(PageFormat.A4, PageOrientation.LANDSCAPE, R.string.qpage_a4_landscape),
  Triple(PageFormat.A5, PageOrientation.PORTRAIT, R.string.qpage_a5_portrait),
  Triple(PageFormat.A5, PageOrientation.LANDSCAPE, R.string.qpage_a5_landscape),
  Triple(PageFormat.LETTER, PageOrientation.PORTRAIT, R.string.qpage_letter_portrait),
  Triple(PageFormat.LETTER, PageOrientation.LANDSCAPE, R.string.qpage_letter_landscape),
  Triple(PageFormat.SQUARE, PageOrientation.PORTRAIT, R.string.qpage_square),
)

/**
 * N2a / N6b · Il formato della pagina nuova. Con [current] (dalla griglia di una nota) la prima scelta è «Come questa
 * pagina» e i formati seguono la scala di riferimento della nota (su un PDF da 595 pt un A4 è 595×842 e un A5 è
 * 421×596; su una pagina A5 standard risale ad A4=1080 per non rimpicciolire ulteriormente).
 */
@Composable
internal fun PageFormatDialog(
  visible: Boolean,
  current: NotePage?,
  onPick: (PageSize) -> Unit,
  onDismiss: () -> Unit,
  notePages: List<NotePage> = emptyList(),
  /** Last format picked for a new paged note; highlighted without changing the order. */
  lastUsed: Pair<PageFormat, PageOrientation>? = null,
) {
  val title = stringResource(R.string.qpage_format)
  val side = referenceShortSide(current, notePages)
  val same = stringResource(R.string.qpage_same)
  val lastUsedLabel = stringResource(R.string.qlottodq_last_used)
  val choices = pageFormatChoices.map { (format, orientation, label) ->
    Triple(format to orientation, stringResource(label), pageSize(format, orientation, side))
  }
  // T16 · Foglio scorrevole con FluidListGroup: mai tagliato a 200% di carattere o in orizzontale.
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(
      title = title,
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = onDismiss,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      FluidListGroup {
        var rowIndex = 0
        if (current != null) {
          FluidListRow(
            title = same,
            subtitle = "",
            disclosure = false,
            onClick = { onPick(PageSize(current.width, current.height)) },
          )
          rowIndex++
        }
        for ((choice, label, size) in choices) {
          if (rowIndex++ > 0) FluidListDivider()
          val remembered = current == null && lastUsed == choice
          FluidListRow(
            title = label,
            subtitle = if (remembered) lastUsedLabel else "",
            selected = remembered,
            disclosure = false,
            badge = if (remembered) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = { onPick(size) },
          )
        }
      }
    }
  }
}

internal fun spacingLabel(spacing: Int): Int = when (spacing) {
  75 -> R.string.qpage_spacing_75
  125 -> R.string.qpage_spacing_125
  150 -> R.string.qpage_spacing_150
  else -> R.string.qpage_spacing_100
}

/** N2a · Il passo delle righe, dei quadretti e dei puntini: quattro scelte, quella di serie in seconda posizione. */
@Composable
internal fun PaperSpacingDialog(visible: Boolean, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
  FluidConfirmationDialog(
    visible = visible,
    onDismissRequest = onDismiss,
    title = stringResource(R.string.qpage_spacing),
    actions = PaperSpacing.STEPS.map { step -> FluidAlertAction(stringResource(spacingLabel(step)), { onPick(step) }) },
  )
}

internal fun PaperTint.labelRes(): Int = when (this) {
  PaperTint.WHITE -> R.string.qn6b_tint_white
  PaperTint.CREAM -> R.string.qn6b_tint_cream
  PaperTint.SAGE -> R.string.qn6b_tint_sage
  PaperTint.SKY -> R.string.qn6b_tint_sky
  PaperTint.SAND -> R.string.qn6b_tint_sand
  PaperTint.GRAY -> R.string.qn6b_tint_gray
}

/** N6b · Selettore della tinta dello sfondo carta per la pagina aperta (nascosto sui PDF). */
@Composable
internal fun PaperTintSheet(
  visible: Boolean,
  current: PaperTint,
  dark: Boolean,
  onPick: (PaperTint) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qn6b_paper_tint)
  val outline = MaterialTheme.colorScheme.outline
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(title = title) {
      FluidListGroup {
        PaperTint.entries.forEachIndexed { index, tint ->
          if (index > 0) FluidListDivider()
          val chosen = current == tint
          FluidListRow(
            title = stringResource(tint.labelRes()),
            subtitle = "",
            selected = chosen,
            disclosure = false,
            leadingTile = false,
            leading = {
              Box(
                Modifier
                  .size(24.dp)
                  .clip(CircleShape)
                  .background(Color(tint.backgroundArgb(dark)))
                  .border(1.dp, outline.copy(alpha = 0.6f), CircleShape),
              )
            },
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = {
              onPick(tint)
              onDismiss()
            },
          )
        }
      }
    }
  }
}

internal fun PaperTemplate.labelRes(): Int = when (this) {
  PaperTemplate.STANDARD -> R.string.qlotto4_template_standard
  PaperTemplate.CORNELL -> R.string.qlotto4_template_cornell
  PaperTemplate.STAFF -> R.string.qlotto4_template_staff
  PaperTemplate.ISOMETRIC -> R.string.qlotto4_template_isometric
  PaperTemplate.WIDE_MARGIN -> R.string.qlotto4_template_wide_margin
}

internal fun PaperTemplate.detailRes(): Int? = when (this) {
  PaperTemplate.STANDARD -> null
  PaperTemplate.CORNELL -> R.string.qlotto4_template_cornell_detail
  PaperTemplate.STAFF -> R.string.qlotto4_template_staff_detail
  PaperTemplate.ISOMETRIC -> R.string.qlotto4_template_isometric_detail
  PaperTemplate.WIDE_MARGIN -> R.string.qlotto4_template_wide_margin_detail
}

/** Lotto 4 (NUCLEO §1.3) · Selettore dei modelli speciali di carta da studio (Cornell, Pentagramma, Isometrica, Margine doppio). */
@Composable
internal fun PaperTemplateSheet(
  visible: Boolean,
  current: PaperTemplate,
  onPick: (PaperTemplate) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlotto4_paper_template)
  val lineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
  val marginColor = MaterialTheme.colorScheme.error.copy(alpha = 0.65f)
  val surfaceBg = MaterialTheme.colorScheme.surfaceContainerLowest
  val outline = MaterialTheme.colorScheme.outlineVariant
  val previewShape = RoundedCornerShape(6.dp)
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(title = title) {
      FluidListGroup {
        PaperTemplate.entries.forEachIndexed { index, template ->
          if (index > 0) FluidListDivider()
          val chosen = current == template
          FluidListRow(
            title = stringResource(template.labelRes()),
            subtitle = template.detailRes()?.let { stringResource(it) }.orEmpty(),
            selected = chosen,
            disclosure = false,
            leadingTile = false,
            leading = {
              Canvas(
                Modifier
                  .size(width = 24.dp, height = 30.dp)
                  .background(surfaceBg, previewShape)
                  .border(0.75.dp, outline, previewShape)
                  .clip(previewShape),
              ) {
                val stroke = 0.9.dp.toPx()
                val inset = 2.dp.toPx()
                val staffInset = 2.5.dp.toPx()
                when (template) {
                  PaperTemplate.STANDARD -> {
                    for (i in 1..4) {
                      val y = size.height * i / 5f
                      drawLine(lineColor.copy(alpha = 0.28f), Offset(inset, y), Offset(size.width - inset, y), stroke)
                    }
                  }
                  PaperTemplate.CORNELL -> {
                    val topY = size.height * 0.22f
                    val botY = size.height * 0.78f
                    val cueX = size.width * 0.30f
                    drawLine(lineColor, Offset(0f, topY), Offset(size.width, topY), stroke)
                    drawLine(lineColor, Offset(0f, botY), Offset(size.width, botY), stroke)
                    drawLine(marginColor, Offset(cueX, topY), Offset(cueX, botY), stroke)
                    for (i in 1..3) {
                      val y = topY + (botY - topY) * i / 4f
                      drawLine(lineColor.copy(alpha = 0.3f), Offset(cueX + inset, y), Offset(size.width - inset, y), stroke * 0.75f)
                    }
                  }
                  PaperTemplate.STAFF -> {
                    for (block in 0..1) {
                      val base = size.height * (0.20f + block * 0.42f)
                      val gap = size.height * 0.055f
                      for (l in 0..4) {
                        val y = base + l * gap
                        drawLine(lineColor, Offset(staffInset, y), Offset(size.width - staffInset, y), stroke * 0.75f)
                      }
                    }
                  }
                  PaperTemplate.ISOMETRIC -> {
                    val step = size.width / 3f
                    for (i in 1..2) {
                      val x = i * step
                      drawLine(lineColor.copy(alpha = 0.45f), Offset(x, 0f), Offset(x, size.height), stroke * 0.7f)
                    }
                    for (k in -2..3) {
                      val y0 = k * step * 1.15f
                      drawLine(lineColor.copy(alpha = 0.45f), Offset(0f, y0), Offset(size.width, y0 + size.width * 0.58f), stroke * 0.7f)
                      drawLine(lineColor.copy(alpha = 0.45f), Offset(0f, y0 + size.width * 0.58f), Offset(size.width, y0), stroke * 0.7f)
                    }
                  }
                  PaperTemplate.WIDE_MARGIN -> {
                    for (i in 1..5) {
                      val y = size.height * i / 6f
                      drawLine(lineColor.copy(alpha = 0.35f), Offset(inset, y), Offset(size.width - inset, y), stroke * 0.75f)
                    }
                    val mx = size.width * 0.24f
                    drawLine(marginColor, Offset(mx, 0f), Offset(mx, size.height), stroke * 0.85f)
                    drawLine(marginColor, Offset(mx + 2.2.dp.toPx(), 0f), Offset(mx + 2.2.dp.toPx(), size.height), stroke * 0.85f)
                  }
                }
              }
            },
            badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = {
              onPick(template)
              onDismiss()
            },
          )
        }
      }
    }
  }
}
