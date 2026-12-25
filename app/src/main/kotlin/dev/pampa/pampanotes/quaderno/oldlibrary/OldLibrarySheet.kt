package dev.pampa.pampanotes.quaderno.oldlibrary

import android.text.format.Formatter
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.transcription.TranscriptParagraphs
import java.text.DateFormat
import java.util.Date

/** What the backup of the app which came before holds, and what of it would come here. Nothing has been written yet. */
@Composable
internal fun OldLibrarySheet(review: OldLibraryReview, onBring: (audio: Boolean) -> Unit, onDismiss: () -> Unit) {
  val context = LocalContext.current
  val locale = LocalConfiguration.current.locales[0]
  val title = stringResource(R.string.qlottocu_title)
  val voices = review.audioBytes > 0
  var audio by rememberSaveable(review.madeAt) { mutableStateOf(voices) }
  val counts = review.counts(audio)
  FluidGlassSheet(visible = true, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(
      title = title,
      message = stringResource(R.string.qlottocu_made, remember(review, locale) { DateFormat.getDateInstance(DateFormat.LONG, locale).format(Date(review.madeAt)) }),
      actions = {
        if (counts.coming > 0) {
          FluidButton(pluralStringResource(R.plurals.qlottocu_bring, counts.coming, counts.coming), { onBring(audio) }, Modifier.testTag("qold:bring"),
            enabled = counts.shortOf == 0L, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
          FluidButton(stringResource(R.string.qn_cancel), onDismiss, fillWidth = true, style = FluidButtonStyle.Plain, grip = FluidPressGrip.YieldsToScroll)
        } else FluidButton(stringResource(R.string.qn_close), onDismiss, fillWidth = true)
      },
    ) {
      Text(listOfNotNull(
        pluralStringResource(R.plurals.qlottocu_folders, review.folders, review.folders),
        if (review.recordings == 0) null else pluralStringResource(R.plurals.qlottocu_recordings, review.recordings, review.recordings,
          TranscriptParagraphs.silenceDuration(review.recordedMs)),
      ).joinToString(" · "), Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
      if (counts.coming == 0) Text(stringResource(R.string.qlottocu_nothing), style = MaterialTheme.typography.titleMedium)
      val rows = listOf(
        Triple(R.string.qlottocu_new, null, counts.fresh), Triple(R.string.qlottocu_changed, R.string.qlottocu_changed_detail, counts.changed),
        Triple(R.string.qlottocu_beside, R.string.qlottocu_beside_detail, counts.beside), Triple(R.string.qlottocu_here, null, counts.here),
      ).filter { it.third > 0 }
      if (rows.isNotEmpty()) FluidListGroup {
        rows.forEachIndexed { index, (name, detail, count) ->
          if (index > 0) FluidListDivider()
          FluidListRow(title = stringResource(name), subtitle = detail?.let { stringResource(it) }.orEmpty(), badge = { FluidStatusBadge(count.toString(), tone = FluidTone.Neutral) }, disclosure = false)
        }
      }
      if (review.recordings > 0 && (counts.coming > 0 || review.whole.coming > 0)) FluidListGroup {
        FluidToggleRow(stringResource(R.string.qlottocu_audio), audio, { audio = it }, enabled = voices,
          subtitle = if (voices) stringResource(R.string.qlottocu_audio_size, Formatter.formatShortFileSize(context, review.audioBytes)) else stringResource(R.string.qlottocu_audio_none),
          modifier = Modifier.testTag("qold:audio"))
      }
      if (counts.shortOf > 0L) FluidInlineMessage(message = stringResource(R.string.qlottocu_no_room, Formatter.formatShortFileSize(context, counts.shortOf)), tone = FluidTone.Danger)
      if (counts.coming > 0) {
        Missing(if (audio) counts.missingAudio else 0, counts.missingFiles)
        Text(stringResource(R.string.qlottocu_left), style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}

@Composable
internal fun OldLibraryResultSheet(result: OldLibraryResult, onDismiss: () -> Unit) {
  val title = stringResource(R.string.qlottocu_title)
  val arrived = result.fresh + result.changed + result.beside
  FluidGlassSheet(visible = true, onDismissRequest = onDismiss, paneTitle = title) {
    FluidSheetScaffold(title = title, message = pluralStringResource(R.plurals.qlottocu_done, arrived, arrived),
      actions = { FluidButton(stringResource(R.string.qn_close), onDismiss, Modifier.testTag("qold:close"), fillWidth = true) }) {
      Missing(result.missingAudio, result.missingFiles)
      if (result.unreadable > 0) FluidInlineMessage(message = pluralStringResource(R.plurals.qlottocu_unreadable, result.unreadable, result.unreadable), tone = FluidTone.Info)
      if (result.failures.isNotEmpty()) {
        FluidSectionHeader(stringResource(R.string.qlottocu_not_come))
        FluidListGroup {
          result.failures.forEachIndexed { index, failure ->
            if (index > 0) FluidListDivider()
            FluidListRow(title = failure.name, subtitle = stringResource(failure.reason), disclosure = false)
          }
        }
      }
    }
  }
}

@Composable
private fun Missing(audio: Int, files: Int) {
  if (audio > 0) FluidInlineMessage(message = pluralStringResource(R.plurals.qlottocu_missing_audio, audio, audio), tone = FluidTone.Info)
  if (files > 0) FluidInlineMessage(message = pluralStringResource(R.plurals.qlottocu_missing_files, files, files), tone = FluidTone.Info)
}
