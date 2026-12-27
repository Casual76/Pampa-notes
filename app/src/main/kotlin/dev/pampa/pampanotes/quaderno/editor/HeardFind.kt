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
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.timeline.SpokenMoments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val FIND_DEBOUNCE_MS = 150L
/** After this the results of before say that others are being looked for. Sooner it would only flash at every letter. */
private const val FIND_SLOW_MS = 400L

/** Whether what is asked for with [query] takes long enough to be said. */
@Composable
internal fun rememberSlowSearch(fresh: Boolean, query: String, debounce: Long = FIND_DEBOUNCE_MS): Boolean {
  val slow by produceState(false, fresh, query) {
    value = false
    if (!fresh && query.isNotBlank()) {
      delay(debounce + FIND_SLOW_MS)
      value = true
    }
  }
  return slow
}

/** Sorted transcript anchors kept once per immutable version while searching. */
internal class SpokenMomentCache(
  private val build: (RecordingVersion) -> SpokenMoments = ::SpokenMoments,
) {
  /** Only the times: the words of the transcript stay in the note. */
  private class Entry(val anchors: List<TextAnchor>, val moments: SpokenMoments)
  private val entries = HashMap<String, Entry>()
  /** What was asked for before somebody emptied it does not come back in. */
  private var turn = 0

  fun of(version: RecordingVersion): SpokenMoments {
    val asked = synchronized(entries) {
      entries[version.id]?.takeIf { it.anchors == version.anchors }?.let { return it.moments }
      turn
    }
    val built = build(version)
    synchronized(entries) {
      entries[version.id]?.takeIf { it.anchors == version.anchors }?.let { return it.moments }
      if (asked == turn) entries[version.id] = Entry(version.anchors, built)
      return built
    }
  }

  fun retain(recordings: List<Recording>) {
    val active = recordings.mapNotNullTo(hashSetOf()) { it.currentVersion }
    synchronized(entries) { if (entries.keys.retainAll(active)) turn++ }
  }

  fun clear() = synchronized(entries) { turn++; entries.clear() }
}

private class HeardSearch(val noteId: String, val recordings: List<Recording>, val query: String, val set: HeardMatches)

/** The words which were said in the recordings of the note: each is shown with its minute, and is heard from there. */
@Composable
internal fun HeardResults(
  note: NotebookDocument,
  query: String,
  moments: SpokenMomentCache = remember(note.info.id) { SpokenMomentCache() },
  findHeard: (NotebookDocument, String, (RecordingVersion) -> SpokenMoments, () -> Unit) -> HeardMatches =
    { doc, term, lookup, check -> doc.findHeard(term, momentsOf = lookup, checkCancelled = check) },
  listen: (AudioAnchor) -> Unit,
) {
  var result by remember(note.info.id) { mutableStateOf<HeardSearch?>(null) }
  LaunchedEffect(note.info.id, query, note.recordings) {
    moments.retain(note.recordings)
    if (query.isBlank()) {
      result = null
      return@LaunchedEffect
    }
    val current = result
    if (current != null && current.noteId == note.info.id && current.query == query && current.recordings == note.recordings) {
      return@LaunchedEffect
    }
    if (current == null || current.noteId != note.info.id || current.query != query) {
      delay(FIND_DEBOUNCE_MS)
    }
    val matches = withContext(Dispatchers.Default) {
      val job = currentCoroutineContext()
      findHeard(note, query, moments::of) { job.ensureActive() }
    }
    result = HeardSearch(note.info.id, note.recordings, query, matches)
  }
  if (query.isBlank()) {
    Text(stringResource(R.string.qlottocs_find_hint), style = MaterialTheme.typography.bodyMedium)
    return
  }
  val shown = result?.takeIf { it.noteId == note.info.id }
  val sameRecordings = remember(shown, note.recordings) { shown != null && shown.recordings == note.recordings }
  val fresh = shown != null && shown.query == query && sameRecordings
  var selected by remember(note.info.id, shown?.query) { mutableIntStateOf(0) }
  val found = shown?.set
  val slow = rememberSlowSearch(fresh, query)
  if (found == null || slow) Text(stringResource(R.string.qn_working))
  if (found == null) return
  if (found.matches.isEmpty()) {
    if (!slow) Text(stringResource(R.string.qlottocs_find_none), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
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
      { if (fresh) selected = (index + found.matches.size - 1) % found.matches.size }, enabled = fresh && found.matches.size > 1)
    FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_find_next),
      { if (fresh) selected = (index + 1) % found.matches.size }, enabled = fresh && found.matches.size > 1)
  }
  if (hit.recording.title.isNotBlank()) Text(hit.recording.title, style = MaterialTheme.typography.labelMedium)
  SensitiveSelectionContainer(true, note.info.id) { Text(hit.snippet, style = MaterialTheme.typography.bodyMedium) }
  when {
    issue != null -> Text(stringResource(issue), style = MaterialTheme.typography.bodySmall)
    moment == null || minute == null -> Text(stringResource(R.string.qlottocs_find_no_minute), style = MaterialTheme.typography.bodySmall)
    else -> FluidButton(stringResource(R.string.qlottocs_listen_from, minute), { if (fresh) listen(moment) },
      enabled = fresh, fillWidth = true, modifier = Modifier.testTag("qfind:listen"))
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
