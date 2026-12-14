package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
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
) {
  val side = referenceShortSide(current, notePages)
  val same = stringResource(R.string.qpage_same)
  val choices = pageFormatChoices.map { (format, orientation, label) ->
    stringResource(label) to pageSize(format, orientation, side)
  }
  if (!visible) return
  // Le scelte chiamano solo la loro: chi riceve la dimensione chiude da sé (una conferma chiuderebbe prima di scegliere).
  FluidAlert(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.qpage_format),
    actions = buildList {
      if (current != null) add(FluidAlertAction(same, { onPick(PageSize(current.width, current.height)) }))
      choices.forEach { (label, size) -> add(FluidAlertAction(label, { onPick(size) })) }
      add(FluidAlertAction(stringResource(R.string.qn_cancel), onDismiss))
    },
  )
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
