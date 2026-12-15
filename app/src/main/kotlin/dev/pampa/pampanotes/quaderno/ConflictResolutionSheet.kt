package dev.pampa.pampanotes.quaderno

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.pampa.pampanotes.R

/**
 * Q9c (`SYNC.md`) · Foglio esplicito di risoluzione conflitto:
 * - «Mantieni versione di questa sessione» (sovrascrive la versione su disco con il lavoro corrente),
 * - «Tieni entrambe» (crea una copia separata del lavoro corrente e ricarica la versione su disco),
 * - «Carica la versione aggiornata su disco» (scarta le modifiche correnti non salvate).
 */
@Composable
internal fun ConflictResolutionSheet(
  visible: Boolean,
  noteTitle: String,
  onKeepLocal: () -> Unit,
  onKeepBoth: () -> Unit,
  onUseDisk: () -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlottob_conflict_title)
  FluidGlassSheet(
    visible = visible,
    onDismissRequest = onDismiss,
    paneTitle = title,
  ) {
    val safeTitle = noteTitle.trim().let { if (it.length > 48) it.take(47).trimEnd { c -> c.isHighSurrogate() } + "…" else it }
    FluidSheetScaffold(
      title = if (safeTitle.isEmpty()) title else "$title · $safeTitle",
      message = stringResource(R.string.qlottob_conflict_message),
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = onDismiss,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      FluidButton(
        text = stringResource(R.string.qlottob_conflict_keep_both),
        onClick = onKeepBoth,
        fillWidth = true,
        modifier = Modifier.testTag("qconflict:keep_both"),
      )
      FluidButton(
        text = stringResource(R.string.qlottob_conflict_keep_local),
        onClick = onKeepLocal,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.testTag("qconflict:keep_local"),
      )
      FluidButton(
        text = stringResource(R.string.qlottob_conflict_use_disk),
        onClick = onUseDisk,
        style = FluidButtonStyle.Destructive,
        fillWidth = true,
        modifier = Modifier.testTag("qconflict:use_disk"),
      )
    }
  }
}
