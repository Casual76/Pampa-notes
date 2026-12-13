package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidConfirmationDialog
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.DEFAULT_SHORT_SIDE
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageFormat
import dev.pampa.pampanotes.core.quaderno.model.PageOrientation
import dev.pampa.pampanotes.core.quaderno.model.PageSize
import dev.pampa.pampanotes.core.quaderno.model.PaperSpacing
import dev.pampa.pampanotes.core.quaderno.model.pageSize
import dev.pampa.pampanotes.core.quaderno.model.shortSide

/** N2a · Le scelte del formato, nell'ordine in cui si offrono. */
internal val pageFormatChoices = listOf(
  Triple(PageFormat.A4, PageOrientation.PORTRAIT, R.string.qpage_a4_portrait),
  Triple(PageFormat.A4, PageOrientation.LANDSCAPE, R.string.qpage_a4_landscape),
  Triple(PageFormat.LETTER, PageOrientation.PORTRAIT, R.string.qpage_letter_portrait),
  Triple(PageFormat.LETTER, PageOrientation.LANDSCAPE, R.string.qpage_letter_landscape),
)

/**
 * N2a · Il formato della pagina nuova. Con [current] (dalla griglia di una nota) la prima scelta è «Come questa
 * pagina» e i formati seguono la scala della nota (un A4 in un PDF da 595 punti è un A4 di quel PDF); senza (una nota
 * nuova a pagine) si parte dal lato di sempre.
 */
@Composable
internal fun PageFormatDialog(
  visible: Boolean,
  current: NotePage?,
  onPick: (PageSize) -> Unit,
  onDismiss: () -> Unit,
) {
  val side = current?.shortSide ?: DEFAULT_SHORT_SIDE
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
