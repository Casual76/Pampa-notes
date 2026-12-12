package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.terminal
import kotlinx.coroutines.delay

internal fun elapsedLabel(milliseconds: Long): String {
  val total = milliseconds.coerceAtLeast(0L) / 1000
  fun digits(value: Long) = value.toString().padStart(2, '0')
  val hours = total / 3600
  val clock = digits(total / 60 % 60) + ":" + digits(total % 60)
  return if (hours > 0) "$hours:$clock" else clock
}

internal fun RecordingPart.playbackIssue(note: NotebookDocument): Int? = when {
  needsReview -> R.string.qn_part_check
  asset.sha256 in note.missingMedia -> R.string.qn_media_waiting
  else -> null
}

@Composable
internal fun RecordingBar(
  session: NotebookSession,
  draft: CaptureDraft,
  finishText: () -> Unit,
  recover: () -> Unit,
) {
  val live by NotebookCapture.state.collectAsStateWithLifecycle()
  val part = draft.partId
  val recording = live.partId == part && live.phase == MicPhase.RECORDING
  val paused = live.partId == part && live.phase == MicPhase.PAUSED
  var elapsed by remember(part) { mutableLongStateOf(0L) }
  LaunchedEffect(live, part) {
    if (live.partId == part) elapsed = NotebookCapture.elapsedMs()
    while (recording) {
      delay(250)
      elapsed = NotebookCapture.elapsedMs()
    }
  }
  val label = when {
    recording -> R.string.qn_recording
    paused && live.interrupted -> R.string.qn_record_interrupted
    paused -> R.string.qn_record_paused
    else -> R.string.qn_working
  }
  Row(Modifier.fillMaxWidth().padding(horizontal = FluidScreenDefaults.HorizontalPadding),
    verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
      verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
      Text(elapsedLabel(elapsed), style = MaterialTheme.typography.titleSmall,
        color = if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
      Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
      if (draft.bookmarks.isNotEmpty()) {
        Text(stringResource(R.string.qn_record_marks, draft.bookmarks.size), style = MaterialTheme.typography.labelMedium)
      }
    }
    if (recording || paused) {
      FluidBarAction(FluidIcons.Star, stringResource(R.string.qn_record_mark), {
        session.mark(part, NotebookCapture.elapsedMs())
      })
      FluidBarAction(if (recording) FluidIcons.Pause else FluidIcons.PlayArrow,
        stringResource(if (recording) R.string.qn_record_pause else R.string.qn_record_resume), {
          finishText()
          if (recording) NotebookCapture.pause(part) else NotebookCapture.resume(part)
        })
      FluidBarAction(FluidIcons.Stop, stringResource(R.string.qn_record_finish), {
        finishText()
        NotebookCapture.finish(part)
      })
    } else if (live.partId != part || live.terminal) {
      FluidBarAction(FluidIcons.Replay, stringResource(R.string.qn_record_retry), recover)
    }
  }
}

@Composable
internal fun PlaybackBar(
  player: NotebookPlayer,
  status: Playback,
  follow: Boolean,
  onFollow: () -> Unit,
) {
  val part = status.partId ?: return
  var drag by remember(part) { mutableStateOf<Float?>(null) }
  val time = drag?.toLong() ?: status.positionMs
  val total = status.durationMs.coerceAtLeast(1L)
  Column(Modifier.fillMaxWidth().padding(horizontal = FluidScreenDefaults.HorizontalPadding)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      if (status.failed) {
        Text(stringResource(R.string.qn_listen_failed), Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
      } else {
        FluidBarAction(if (status.playing) FluidIcons.Pause else FluidIcons.PlayArrow,
          stringResource(if (status.playing) R.string.qn_listen_pause else R.string.qn_listen_resume),
          player::toggle, enabled = !status.loading)
        FluidBarAction(FluidIcons.Replay, stringResource(R.string.qn_listen_earlier), {
          player.seek((time - 10_000).coerceAtLeast(0L))
        }, enabled = !status.loading)
        Text(if (status.loading) stringResource(R.string.qn_working) else elapsedLabel(time),
          Modifier.weight(1f).horizontalScroll(rememberScrollState()), style = MaterialTheme.typography.labelLarge)
        FluidBarAction(if (follow) FluidIcons.MyLocation else FluidIcons.LocationSearching,
          stringResource(if (follow) R.string.qn_listen_free else R.string.qn_listen_follow), onFollow,
          modifier = Modifier.semantics { selected = follow })
      }
      FluidBarAction(FluidIcons.Close, stringResource(R.string.qn_listen_stop), player::stop)
    }
    if (!status.failed) {
      val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
      val numbers = remember(locale) { java.text.NumberFormat.getNumberInstance(locale) }
      val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
      fun rate(value: Float): String {
        val label = "${numbers.format(value)}×"
        return if (rtl) "\u2066$label\u2069" else label
      }
      val speed = if (status.speedUnconfirmed) "—" else remember(status.speed, locale, rtl) { rate(status.speed) }
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
        if (status.loading) Spacer(Modifier.weight(1f)) else FluidSlider(
          value = time.coerceIn(0L, total).toFloat(),
          onValueChange = { drag = it },
          modifier = Modifier.weight(1f),
          valueRange = 0f..total.toFloat(),
          onValueChangeFinished = { drag?.let { player.seek(it.toLong()) }; drag = null },
          contentDescription = stringResource(R.string.qn_listen_position),
          stateDescription = stringResource(R.string.qn_listen_time, elapsedLabel(time), elapsedLabel(total)),
        )
        Text(speed, style = MaterialTheme.typography.labelLarge, modifier = Modifier.semantics {
          this[androidx.compose.ui.semantics.SemanticsProperties.HideFromAccessibility] = Unit
        })
        FluidBarAction(FluidIcons.Speed, stringResource(R.string.qn_listen_speed, speed), {},
          opensOn = FluidMenuOpensOn.Tap, actions = {
            NotebookPlayer.SPEEDS.map { value ->
              FluidContextAction(label = rate(value), selected = !status.speedUnconfirmed && value == status.speed) {
                player.setSpeed(value)
              }
            }
          })
      }
      if (status.speedUnavailable) {
        Text(if (status.speedUnconfirmed) stringResource(R.string.qn_speed_unconfirmed)
          else stringResource(R.string.qn_listen_speed_unavailable, speed),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface,
          modifier = Modifier.semantics {
            this[androidx.compose.ui.semantics.SemanticsProperties.LiveRegion] = androidx.compose.ui.semantics.LiveRegionMode.Polite
          })
      }
    }
  }
}

@Composable
internal fun VoicePanel(
  note: NotebookDocument,
  session: NotebookSession,
  player: NotebookPlayer,
  visible: Boolean,
  onDismiss: () -> Unit,
  onRecord: () -> Unit,
  play: (AudioAnchor) -> Unit,
  onTranscribe: (() -> Unit)?,
  playLinked: (AudioAnchor) -> Unit = play,
) {
  val title = stringResource(R.string.qn_voice)
  var showLinks by remember(visible) { mutableStateOf(false) }
  var editing by remember(visible) { mutableStateOf<String?>(null) }
  FluidGlassModalPortal(visible = visible, onDismissRequest = onDismiss,
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title) {
    val picked = note.recordings.firstOrNull { it.id == editing }
    if (picked != null) {
      VoiceDetails(picked, { editing = null }, session, player)
    } else if (showLinks) {
      ListeningPoints(note, { showLinks = false }, { onDismiss(); playLinked(it) })
    } else FluidSheetScaffold(title = title, message = stringResource(
      if (note.recordings.isEmpty()) R.string.qn_no_recordings else R.string.qn_listen_hint)) {
      FluidButton(stringResource(R.string.qn_record), { onDismiss(); onRecord() }, fillWidth = true)
      if (onTranscribe != null && note.recordings.any { it.canTranscribe }) {
        FluidButton(stringResource(R.string.qn_transcribe_all), { onDismiss(); onTranscribe() },
          style = FluidButtonStyle.Plain, fillWidth = true)
      }
      val linked = remember(note.pages) {
        note.pages.any { page -> page.text.anchors.isNotEmpty() || page.strokes.any { it.audio != null } }
      }
      if (linked) FluidButton(stringResource(R.string.qn_listen_points), { showLinks = true }, fillWidth = true)
      ListeningLeadSetting()
      note.recordings.forEachIndexed { order, recording ->
        key(recording.id) {
          val name = recording.title.ifBlank { stringResource(R.string.qn_record_name, order + 1) }
          val version = recording.versions.firstOrNull { it.id == recording.currentVersion }
          var showTranscript by rememberSaveable { mutableStateOf(false) }
          FluidListGroup {
            recording.parts.forEachIndexed { index, part ->
              val duration = elapsedLabel(part.durationMs)
              val issue = part.playbackIssue(note)
              FluidListRow(
                title = name,
                subtitle = if (issue != null) stringResource(issue) else if (recording.parts.size == 1) duration else
                  stringResource(R.string.qn_part_name, index + 1, recording.parts.size) + " · " + duration,
                leading = { Icon(if (issue != null) FluidIcons.Info else FluidIcons.PlayArrow,
                  if (issue != null) null else stringResource(R.string.qn_listen)) },
                onClick = if (issue != null) null else ({ onDismiss(); play(AudioAnchor(part.id, 0)) }),
              )
            }
            recording.bookmarks.forEachIndexed { index, mark ->
              val issue = recording.parts.firstOrNull { it.id == mark.audio.partId }?.playbackIssue(note)
              FluidListRow(
                title = mark.label.ifBlank { stringResource(R.string.qn_record_mark_label, index + 1) },
                subtitle = if (issue == null) elapsedLabel(mark.audio.startMs) else stringResource(issue),
                leading = { Icon(FluidIcons.Star, null) },
                onClick = if (issue != null) null else ({ onDismiss(); play(mark.audio) }),
              )
            }
            if (version != null) {
              FluidListRow(
                title = if (recording.parts.isEmpty()) name else stringResource(R.string.qn_transcript),
                subtitle = if (recording.parts.isEmpty()) stringResource(R.string.qn_listen_no_audio) else version.model,
                leading = { Icon(FluidIcons.Description, null) },
                onClick = { showTranscript = !showTranscript },
              )
            }
          }
          if (showTranscript && version != null) {
            SelectionContainer { Text(version.text, style = MaterialTheme.typography.bodyLarge) }
          }
          FluidButton(stringResource(R.string.qn_voice_options), { editing = recording.id }, style = FluidButtonStyle.Plain)
        }
      }
    }
  }
}

@Composable
private fun ListeningLeadSetting() {
  val context = LocalContext.current
  val lead = remember(context) { ListeningLead(context) }
  var seconds by remember(lead) { mutableIntStateOf(lead.seconds) }
  val title = stringResource(R.string.qn_listening_lead)
  val resources = LocalResources.current
  val duration: FluidScrubberFormat = { value, _ ->
    val count = value.toInt()
    if (count == 0) resources.getString(R.string.qn_listening_exact)
    else resources.getQuantityString(R.plurals.qn_listening_earlier, count, count)
  }
  Column(Modifier.fillMaxWidth()) {
    Text(title, Modifier.semantics { hideFromAccessibility() }, style = MaterialTheme.typography.labelLarge)
    FluidScrubber(
      position = seconds.toFloat(),
      onSeek = {
        seconds = it.toInt()
        lead.seconds = seconds
      },
      valueRange = 0f..ListeningLead.MAX_SECONDS.toFloat(),
      step = 1f,
      contentDescription = title,
      startLabel = duration,
      valueDescription = duration,
      stepBackLabel = stringResource(R.string.qn_listening_less),
      stepForwardLabel = stringResource(R.string.qn_listening_more),
    )
  }
}

@Composable
private fun VoiceDetails(recording: Recording, close: () -> Unit, session: NotebookSession, player: NotebookPlayer) {
  var name by rememberSaveable(recording.id) { mutableStateOf(recording.title) }
  var remove by rememberSaveable(recording.id) { mutableStateOf(false) }
  var choice by rememberSaveable(recording.id) { mutableStateOf(recording.currentVersion) }
  if (remove) {
    FluidSheetScaffold(title = stringResource(R.string.qn_voice_confirm),
      message = stringResource(R.string.qn_voice_detail)) {
      FluidButton(stringResource(R.string.qn_voice_remove), {
        player.stop()
        session.removeRecording(recording.id)
        close()
      }, style = FluidButtonStyle.Destructive, fillWidth = true)
      FluidButton(stringResource(R.string.qn_cancel), { remove = false }, style = FluidButtonStyle.Plain, fillWidth = true)
    }
    return
  }
  FluidSheetScaffold(title = stringResource(R.string.qn_voice_options)) {
    FluidTextField(value = name, onValueChange = { if (it.length <= 512) name = it },
      label = stringResource(R.string.qn_voice_title), modifier = Modifier.fillMaxWidth())
    FluidButton(stringResource(R.string.qn_voice_save), {
      session.renameRecording(recording.id, name)
      close()
    }, enabled = name.isNotBlank() && name.trim() != recording.title, fillWidth = true)
    if (recording.versions.isNotEmpty()) {
      Text(stringResource(R.string.qn_transcripts), style = MaterialTheme.typography.titleSmall)
      FluidListGroup {
        recording.versions.forEachIndexed { index, version ->
          FluidListRow(
            title = version.model.ifBlank { stringResource(R.string.qn_voice_version, index + 1) },
            subtitle = if (recording.currentVersion == version.id) stringResource(R.string.qn_voice_current)
              else version.text.take(72).trimEnd { it.isHighSurrogate() },
            selected = choice == version.id,
            onClick = { choice = version.id },
          )
        }
      }
      recording.versions.firstOrNull { it.id == choice }?.let { version ->
        SelectionContainer { Text(version.text, style = MaterialTheme.typography.bodyLarge) }
        if (version.id != recording.currentVersion) {
          FluidButton(stringResource(R.string.qn_voice_use), {
            session.selectTranscript(recording.id, version.id)
            close()
          }, fillWidth = true)
        }
      }
    }
    FluidButton(stringResource(R.string.qn_voice_remove), { remove = true },
      style = FluidButtonStyle.Destructive, fillWidth = true)
    FluidButton(stringResource(R.string.qn_voice), close, style = FluidButtonStyle.Plain, fillWidth = true)
  }
}

private data class LinkedMark(val page: Int, val anchor: AudioAnchor, val text: String?, val stroke: Int)

@Composable
private fun ListeningPoints(note: NotebookDocument, close: () -> Unit, play: (AudioAnchor) -> Unit) {
  val parts = remember(note.recordings) { note.recordings.flatMap { it.parts }.associateBy { it.id } }
  val marks = remember(note.pages, note.recordings) {
    val sequence = note.recordings.flatMap { it.parts }.mapIndexed { index, part -> part.id to index }.toMap()
    buildList {
      for ((pageNumber, page) in note.pages.withIndex()) {
        for ((index, stroke) in page.strokes.withIndex()) {
          val audio = stroke.audio ?: continue
          add(LinkedMark(pageNumber + 1, audio, null, index + 1))
        }
        for (range in page.text.anchors) {
          val text = page.text.value.substring(range.start, minOf(range.start + 72, range.end)).trimEnd { it.isHighSurrogate() }
          add(LinkedMark(pageNumber + 1, range.audio, text, 0))
        }
      }
    }.sortedWith(compareBy({ sequence[it.anchor.partId] }, { it.anchor.startMs }, { it.page }))
  }
  FluidSheetScaffold(
    title = stringResource(R.string.qn_listen_links), scrollable = false,
    actions = { FluidButton(stringResource(R.string.qn_voice), close, fillWidth = true) },
  ) {
    LazyColumn(Modifier.fillMaxWidth()) {
      itemsIndexed(marks) { _, mark ->
        val label = mark.text?.ifBlank { stringResource(R.string.qn_listen_text) }
          ?: stringResource(R.string.qn_listen_stroke, mark.stroke)
        val part = parts[mark.anchor.partId]
        val issue = if (part == null) R.string.qn_media_waiting else part.playbackIssue(note)
        FluidListRow(
          title = label, titleMaxLines = 2,
          subtitle = if (issue != null) stringResource(issue) else
            stringResource(R.string.qn_listen_location, mark.page, elapsedLabel(mark.anchor.startMs)),
          leading = { if (issue == null) Icon(FluidIcons.PlayArrow, stringResource(R.string.qn_listen_here))
            else Icon(FluidIcons.Info, null) },
          onClick = if (issue == null) ({ play(mark.anchor) }) else null,
        )
      }
    }
  }
}

@Composable
internal fun JumpToAudio(note: NotebookDocument, hits: List<AudioAnchor>, close: () -> Unit, play: (AudioAnchor) -> Unit) {
  if (hits.isEmpty()) return
  val title = stringResource(R.string.qn_listen_multiple)
  val choices = remember(hits) { hits.distinctBy { it.partId to it.startMs } }
  val coincident = remember(choices) { choices.groupingBy { it.partId to it.startMs / 1000 }.eachCount() }
  val locale = LocalResources.current.configuration.locales[0]
  val separator = remember(locale) { java.text.DecimalFormatSymbols.getInstance(locale).decimalSeparator }
  FluidGlassModalPortal(visible = true, onDismissRequest = close, presentation = FluidGlassModalPresentation.Sheet,
    paneTitle = title) {
    FluidSheetScaffold(title = title) {
      FluidListGroup {
        for (anchor in choices) {
          val index = note.recordings.indexOfFirst { item -> item.parts.any { it.id == anchor.partId } }
          val recording = note.recordings.getOrNull(index) ?: continue
          val part = recording.parts.indexOfFirst { it.id == anchor.partId }
          val issue = recording.parts[part].playbackIssue(note)
          val label = recording.title.ifBlank { stringResource(R.string.qn_record_name, index + 1) }
          val time = if (coincident.getValue(anchor.partId to anchor.startMs / 1000) > 1)
            elapsedLabel(anchor.startMs) + separator + (anchor.startMs % 1000).toString().padStart(3, '0')
          else elapsedLabel(anchor.startMs)
          FluidListRow(
            title = label,
            subtitle = if (issue != null) stringResource(issue) else
              stringResource(R.string.qn_part_name, part + 1, recording.parts.size) + " · " + time,
            onClick = if (issue == null) ({ close(); play(anchor) }) else null,
          )
        }
      }
    }
  }
}
