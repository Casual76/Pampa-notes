package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.transcription.TranscriptParagraphs
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.playback.Rest

private val REST_MINUTES = listOf(15, 30, 45, 60)

/** What is chosen once for a whole lesson: whether its long silences are heard, and when the voice stops by itself. */
@Composable
internal fun ListeningOptions(
  visible: Boolean, status: Playback, severalParts: Boolean, passSilences: Boolean, onPassSilences: (Boolean) -> Unit,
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
      FluidListGroup {
        @Composable fun row(text: String, chosen: Boolean, tag: String, minutes: Int?) = FluidListRow(
          title = text, subtitle = "", selected = chosen, disclosure = false,
          badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
          modifier = Modifier.testTag("qlisten:rest:$tag"), onClick = { onRest(minutes); onDismiss() },
        )
        val rest = status.rest
        row(stringResource(R.string.qlottocs_rest_never), rest == Rest.Never, "never", null)
        for (minutes in REST_MINUTES) {
          FluidListDivider()
          row(stringResource(R.string.qlottocs_rest_after, minutes), (rest as? Rest.Later)?.minutes == minutes, "$minutes", minutes)
        }
        if (severalParts) {
          FluidListDivider()
          row(stringResource(R.string.qlottocs_rest_part), rest == Rest.AfterThisPart, "part", 0)
        }
      }
    }
  }
}

/** «16 min», and «25 s» when it is less than one. */
internal fun silenceLabel(milliseconds: Long): String =
  if (milliseconds < 60_000L) "${(milliseconds + 500) / 1000} s" else TranscriptParagraphs.silenceDuration(milliseconds)
