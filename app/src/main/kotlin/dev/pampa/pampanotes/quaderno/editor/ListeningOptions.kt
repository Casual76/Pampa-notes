package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.transcription.TranscriptParagraphs
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.playback.Rest
import kotlinx.coroutines.delay

private val REST_MINUTES = listOf(15, 30, 45, 60)

/** What is chosen once for a whole lesson: whether its long silences are heard, and when the voice stops by itself. */
@Composable
internal fun ListeningOptions(
  visible: Boolean, status: Playback, passSilences: Boolean, onPassSilences: (Boolean) -> Unit,
  onRest: (Int?) -> Unit, onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qlottocs_options)
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(title = title) {
      FluidListGroup {
        FluidToggleRow(stringResource(R.string.qlottocs_silences), passSilences, onPassSilences,
          subtitle = stringResource(if (status.silences) R.string.qlottocs_silences_detail else R.string.qlottocs_silences_none),
          modifier = Modifier.testTag("qlisten:silences"))
      }
      FluidSectionHeader(stringResource(R.string.qlottocs_rest))
      FluidListGroup(Modifier.selectableGroup()) {
        val rest = status.rest
        val left = minutesLeft(rest)
        @Composable fun row(text: String, chosen: Boolean, tag: String, minutes: Int?) = FluidChoiceRow(
          text, chosen, { onRest(minutes); onDismiss() }, Modifier.testTag("qlisten:rest:$tag"),
          subtitle = if (chosen && left > 0) stringResource(R.string.qlottocs_rest_in, left) else "",
        )
        row(stringResource(R.string.qlottocs_rest_never), rest == Rest.Never, "never", null)
        for (minutes in REST_MINUTES) {
          FluidListDivider()
          row(stringResource(R.string.qlottocs_rest_after, minutes), (rest as? Rest.Later)?.minutes == minutes, "$minutes", minutes)
        }
        if (status.followed) {
          FluidListDivider()
          row(stringResource(R.string.qlottocs_rest_part), rest == Rest.AfterThisPart, "part", 0)
        }
      }
    }
  }
}

/** The minutes go by also when the voice is paused. */
@Composable
internal fun minutesLeft(rest: Rest): Int {
  var left by remember(rest) { mutableIntStateOf((rest as? Rest.Later)?.minutesLeft() ?: 0) }
  LaunchedEffect(rest) {
    while (rest is Rest.Later) {
      delay(5_000)
      left = rest.minutesLeft()
    }
  }
  return left
}

/** «16 min», and «25 s» when it is less than one. */
internal fun silenceLabel(milliseconds: Long): String =
  if (milliseconds < 59_500L) "${(milliseconds + 500) / 1000} s" else TranscriptParagraphs.silenceDuration(milliseconds)
