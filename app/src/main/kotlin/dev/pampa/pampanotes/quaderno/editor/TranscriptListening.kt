package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.heardAt
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.timeline.TranscriptLinks
import dev.pampa.pampanotes.core.quaderno.timeline.SpokenMoments
import dev.pampa.pampanotes.quaderno.noteTextCopy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_LINKS = 64

/** Bound both text layout and the number of individually focusable links.
 * All ranges are absolute in the original UTF-16 text. */
internal class SpokenPassages(
  recording: Recording,
  private val version: RecordingVersion,
  missing: Set<String> = emptySet(),
  checkCancelled: () -> Unit = {},
) {
  private val hidden = recording.parts.filter { it.needsReview || it.asset.sha256 in missing }
    .associateBy { it.id }
  private val unavailable = if (hidden.isEmpty() || version.id != recording.currentVersion) emptyList() else
    version.anchors.filter { it.audio.partId in hidden }
  val needsReview = unavailable.any { hidden.getValue(it.audio.partId).needsReview }
  val waiting = unavailable.any { hidden.getValue(it.audio.partId).asset.sha256 in missing }
  private val index = TranscriptLinks(recording.copy(parts = recording.parts.filterNot { it.id in hidden }),
    version, checkCancelled)
  private val complete = mutableListOf<IntRange>()
  val pages = buildList {
    val text = version.text
    val links = index.ranges(0, text.length)
    val characters = Characters(text)
    var start = 0
    var word = 0
    while (start < text.length) {
      checkCancelled()
      var end = start
      var lines = 0
      while (end < text.length && end - start < 3072 && lines < 80) {
        if (text[end] == '\n') lines++
        end++
      }
      end = characters.floor(end).takeIf { it > start } ?: characters.ceiling(start + 1)
      // Prefer an earlier cut over two short links to the same word. A single
      // very long interval can still cover several sections.
      val first = word
      while (word < links.size && links[word].last < end) word++
      val crossing = links.getOrNull(word)
      if (crossing != null && crossing.first in start + 1 until end) end = crossing.first
      val whole = start until end
      var next = first + MAX_LINKS
      while (next < links.size && links[next].first < end) {
        val boundary = links[next].first
        add(start until boundary)
        complete.add(whole)
        start = boundary
        next += MAX_LINKS
      }
      add(start until end)
      complete.add(whole)
      start = end
    }
  }

  fun plain(page: Int) = complete[page]
  fun ranges(page: IntRange) = index.ranges(page.first, page.last + 1).filterNot {
    version.text.substring(it).isBlank()
  }

  fun at(offset: Int): List<AudioAnchor> {
    val links = index.at(offset)
    if (links.isEmpty() || unavailable.isEmpty()) return links
    // Include overlapping unavailable times as disabled choices. They can
    // explain ambiguity, but never give the player access to that track.
    return links + unavailable.mapNotNull { if (offset in it.start until it.end) it.audio else null }
  }
}

@Composable
internal fun TranscriptText(
  note: NotebookDocument, recording: Recording, version: RecordingVersion,
  session: NotebookSession, play: (AudioAnchor) -> Unit,
) = TranscriptText(note, recording, version, session, null, play)

@Composable
internal fun TranscriptText(
  note: NotebookDocument, recording: Recording, version: RecordingVersion,
  session: NotebookSession, target: VoiceSearchTarget?, play: (AudioAnchor) -> Unit,
) = key(recording.id, version.id) {
  val contents by produceState<SpokenPassages?>(null, recording, version, note.missingMedia, note.draft != null) {
    value = null
    value = withContext(Dispatchers.Default) {
      val source = if (note.draft == null) recording else recording.copy(parts = emptyList())
      SpokenPassages(source, version, note.missingMedia) { ensureActive() }
    }
  }
  val sections = contents
  if (sections == null) {
    Text(stringResource(R.string.qn_working))
  } else if (sections.pages.isNotEmpty()) {
    if (sections.needsReview) Text(stringResource(R.string.qn_part_check), style = MaterialTheme.typography.bodySmall)
    if (sections.waiting) Text(stringResource(R.string.qn_media_waiting), style = MaterialTheme.typography.bodySmall)
    var section by rememberSaveable { mutableIntStateOf(0) }
    // A dense group of links can create several pages inside a single plain selection.
    val mark = target?.mark
    val destination = remember(mark, sections) {
      if (mark == null) -1 else sections.pages.indexOfFirst { mark.start in it }
    }
    val page = if (destination >= 0 && target?.pending == true && target.current()) {
      SideEffect { section = destination }
      destination
    } else section.coerceIn(sections.pages.indices)
    // Whoever looked for this word in the library wants to hear it, and not only to read it.
    val moment by produceState<AudioAnchor?>(null, mark, version, recording.parts, note.draft != null) {
      value = if (mark == null || note.draft != null) null else withContext(Dispatchers.Default) { recording.heardAt(SpokenMoments(version), mark.start) }
    }
    val heard = moment?.let { at -> recording.parts.firstOrNull { it.id == at.partId } }
    val from = moment
    if (from != null && heard != null && heard.playbackIssue(note) == null) {
      FluidButton(stringResource(R.string.qlottocs_listen_from, elapsedLabel(note.heardTime(recording, from))), { if (target?.current() == true) play(from) },
        style = FluidButtonStyle.Tinted, fillWidth = true, grip = FluidPressGrip.YieldsToScroll, modifier = Modifier.testTag("qvoice:listen-here"))
    }
    if (sections.pages.size > 1) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.qn_transcript_section, page + 1, sections.pages.size), Modifier.weight(1f))
        FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_transcript_previous),
          { target?.pending = false; section = page - 1 }, enabled = page > 0)
        FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_transcript_next),
          { target?.pending = false; section = page + 1 }, enabled = page < sections.pages.lastIndex)
      }
    }
    key(page, sections) {
      fun stillCurrent(): Boolean {
        val current = session.state.value.document
        if (current.info.id != note.info.id || current.draft != null || current.info.trashedAt != null) return false
        val live = current.recordings.firstOrNull { it.id == recording.id } ?: return false
        if (live.currentVersion != version.id || live.versions.firstOrNull { it.id == version.id } != version) return false
        return live.parts == recording.parts && current.missingMedia == note.missingMedia
      }
      fun available(anchor: AudioAnchor): Boolean {
        val part = recording.parts.firstOrNull { it.id == anchor.partId } ?: return false
        return stillCurrent() && part.playbackIssue(note) == null
      }
      var requested by remember { mutableStateOf<Int?>(null) }
      var hits by remember { mutableStateOf(emptyList<AudioAnchor>()) }
      val onPlay by rememberUpdatedState(play)
      LaunchedEffect(requested) {
        val offset = requested ?: return@LaunchedEffect
        val choices = note.reachable(withContext(Dispatchers.Default) { sections.at(offset) })
        requested = null
        if (!stillCurrent()) return@LaunchedEffect
        if (choices.size > 1) hits = choices
        else choices.singleOrNull()?.takeIf(::available)?.let { onPlay(it) }
      }
      SpokenSection(note.info.id, version.text, page, sections, target, ::stillCurrent) {
        if (requested == null && hits.isEmpty()) requested = it
      }
      JumpToAudio(note, hits, { hits = emptyList() }) { anchor ->
        if (available(anchor)) onPlay(anchor)
      }
    }
  }
}

@Composable
private fun SpokenSection(
  noteId: String, text: String, section: Int, index: SpokenPassages,
  target: VoiceSearchTarget?, current: () -> Boolean, choose: (Int) -> Unit,
) {
  val page = index.pages[section]
  val ranges = remember(index, page) { index.ranges(page) }
  val tap by rememberUpdatedState(choose)
  var list by remember(target) { mutableStateOf(false) }
  var plain by remember(target) { mutableStateOf(false) }
  if (plain) {
    SelectTranscript(noteId, text.substring(index.plain(section)), current) { plain = false }
    return
  }
  if (ranges.isNotEmpty()) {
    if (!list) Text(stringResource(R.string.qn_transcript_hear), style = MaterialTheme.typography.bodySmall)
    FluidButton(stringResource(if (list) R.string.qn_transcript_words else R.string.qn_transcript_points),
      { list = !list }, style = FluidButtonStyle.Plain, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  }
  if (list) {
    FluidListGroup {
      ranges.forEachIndexed { order, range ->
        FluidListRow(
          title = text.substring(range), titleMaxLines = 2,
          subtitle = stringResource(R.string.qn_transcript_point, order + 1),
          leading = { Icon(FluidIcons.PlayArrow, stringResource(R.string.qn_listen_here)) },
          onClick = { tap(range.first) },
        )
      }
    }
  } else {
    val ink = MaterialTheme.colorScheme.primary
    val highlighted = remember(index, page, ink) {
      val underline = TextLinkStyles(SpanStyle(color = ink, textDecoration = TextDecoration.Underline))
      AnnotatedString.Builder(text.substring(page)).apply {
        for (range in ranges) {
          val action = LinkAnnotation.Clickable("anchor.${range.first}", underline) { tap(range.first) }
          addLink(action, range.first - page.first, range.last + 1 - page.first)
        }
      }.toAnnotatedString()
    }
    if (ranges.isNotEmpty()) FluidButton(stringResource(R.string.qn_transcript_select), { plain = true },
      style = FluidButtonStyle.Plain, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
    SensitiveSelectionContainer(sensitive = true, noteId = noteId) {
      VoiceResultText(highlighted, MaterialTheme.typography.bodyLarge, target, page.first)
    }
  }
}

/** Display everything that will be copied, including consecutive groups of
 * links. The user's ordinary selection never competes with playback here. */
@Composable
private fun SelectTranscript(noteId: String, text: String, current: () -> Boolean, back: () -> Unit) {
  val copy = noteTextCopy(noteId, sensitive = true)
  var result by remember(text) { mutableIntStateOf(0) }
  FluidButton(stringResource(R.string.qn_transcript_return), back, style = FluidButtonStyle.Plain,
    fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  SensitiveSelectionContainer(sensitive = true, noteId = noteId) { Text(text, style = MaterialTheme.typography.bodyLarge) }
  FluidButton(stringResource(R.string.qn_transcript_copy), {
    val copied = current() && copy(text)
    result = if (copied) R.string.qn_transcript_copied else R.string.qn_clipboard_failed
  }, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  if (result != 0) Text(stringResource(result), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}
