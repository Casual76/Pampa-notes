package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.ui.fluid.FluidBarAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.icons.ChevronLeft
import dev.antigravity.fluidengine.ui.fluid.icons.ChevronRight
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.HeardMatches
import dev.pampa.pampanotes.core.quaderno.editing.findHeard
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The words which were said in the recordings of the note: each is shown with its minute, and is heard from there. */
@Composable
internal fun HeardResults(note: NotebookDocument, query: String, listen: (AudioAnchor) -> Unit) {
  if (query.isBlank()) {
    Text(stringResource(R.string.qlottocs_find_hint), style = MaterialTheme.typography.bodyMedium)
    return
  }
  var selected by remember(query) { mutableIntStateOf(0) }
  var result by remember(query, note.recordings) { mutableStateOf<HeardMatches?>(null) }
  LaunchedEffect(query, note.recordings) {
    result = withContext(Dispatchers.Default) { note.findHeard(query) { ensureActive() } }
  }
  val found = result
  if (found == null) {
    Text(stringResource(R.string.qn_working))
    return
  }
  if (found.matches.isEmpty()) {
    Text(stringResource(R.string.qlottocs_find_none), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    return
  }
  val index = selected.coerceIn(found.matches.indices)
  val hit = found.matches[index]
  val moment = hit.at
  val part = moment?.let { at -> hit.recording.parts.firstOrNull { it.id == at.partId } }
  val issue = part?.playbackIssue(note)
  val minute = if (moment == null || part == null) null else elapsedLabel(note.heardTime(hit.recording, moment))
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Text(stringResource(R.string.qlottocs_find_count, index + 1, found.matches.size), style = MaterialTheme.typography.labelLarge,
      modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
    FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_find_prev),
      { selected = (index + found.matches.size - 1) % found.matches.size }, enabled = found.matches.size > 1)
    FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_find_next),
      { selected = (index + 1) % found.matches.size }, enabled = found.matches.size > 1)
  }
  if (hit.recording.title.isNotBlank()) Text(hit.recording.title, style = MaterialTheme.typography.labelMedium)
  SensitiveSelectionContainer(true, note.info.id) { Text(hit.snippet, style = MaterialTheme.typography.bodyMedium) }
  when {
    issue != null -> Text(stringResource(issue), style = MaterialTheme.typography.bodySmall)
    moment == null || minute == null -> Text(stringResource(R.string.qlottocs_find_no_minute), style = MaterialTheme.typography.bodySmall)
    else -> FluidButton(stringResource(R.string.qlottocs_listen_from, minute), { listen(moment) }, fillWidth = true, modifier = Modifier.testTag("qfind:listen"))
  }
  if (found.truncated) Text(stringResource(R.string.qlottobq_find_more), style = MaterialTheme.typography.bodySmall)
}

/** The minute of the recording as it is heard: its parts one after the other, without what was cut away. */
internal fun NotebookDocument.heardTime(recording: Recording, at: AudioAnchor): Long {
  var before = 0L
  for (part in recording.parts) {
    if (part.id == at.partId) return before + part.heardAt(at.startMs)
    before += part.effectiveDurationMs
  }
  return before
}

/** Nothing written, drawn or stuck on it: only what was recorded. */
internal fun NotebookDocument.isOnlyAVoice(): Boolean = recordings.any { it.parts.isNotEmpty() } && pages.all { page ->
  page.text.value.isBlank() && page.text.tables.isEmpty() && page.strokes.isEmpty() && page.images.isEmpty() && page.pdf == null
}
