package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.editor.TapeStudy

internal val NotebookTools.clearLabel: Int
  get() = when {
    eraseTapeOnly && eraseHighlighterOnly -> R.string.qtools_clear_both
    eraseTapeOnly -> R.string.qtools_clear_tape
    eraseHighlighterOnly -> R.string.qtools_clear_marks
    else -> R.string.qtools_clear_ink
  }

@Composable
internal fun TapeOptions(
  tools: NotebookTools, onTools: (NotebookTools) -> Unit, study: TapeStudy?, close: () -> Unit,
) {
  Text(stringResource(R.string.qtools_tape_tip), style = MaterialTheme.typography.bodyMedium)
  FluidListGroup {
    FluidToggleRow(
      title = stringResource(R.string.qtools_tape_straight), checked = tools.tapeStraight,
      onCheckedChange = { onTools(tools.copy(tapeStraight = it)) },
    )
  }
  if (study != null && study.count > 0) {
    val opened = study.revealed.size
    val canReveal = opened < study.count
    Text(stringResource(R.string.qtools_tape_progress, opened, study.count),
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
    FluidButton(stringResource(R.string.qtools_tape_show), { study.next(); close() },
      enabled = canReveal, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
    FluidButton(stringResource(R.string.qtools_tape_show_all), { study.revealAll(); close() },
      style = FluidButtonStyle.Tinted, enabled = canReveal, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
    FluidButton(stringResource(R.string.qtools_tape_cover_all), { study.coverAll(); close() },
      style = FluidButtonStyle.Tinted, enabled = opened > 0, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  }
  Text(stringResource(R.string.qtools_tape_privacy), style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant)
}
