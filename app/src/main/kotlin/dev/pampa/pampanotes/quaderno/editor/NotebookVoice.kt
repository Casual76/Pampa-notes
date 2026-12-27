package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.pampa.pampanotes.core.quaderno.timeline.listeningVoices
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformDraft
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerState
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptDiff
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptDiffKind
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptDiffResult
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptFormatter
import dev.pampa.pampanotes.quaderno.noteTextCopy
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.computer.said
import dev.pampa.pampanotes.quaderno.playback.ListeningPlace
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.playback.Rest
import dev.pampa.pampanotes.quaderno.terminal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun elapsedLabel(milliseconds: Long): String {
  val total = milliseconds.coerceAtLeast(0L) / 1000
  fun digits(value: Long) = value.toString().padStart(2, '0')
  val hours = total / 3600
  val clock = digits(total / 60 % 60) + ":" + digits(total % 60)
  return if (hours > 0) "$hours:$clock" else clock
}

/** The time which the player shows there: when the beginning is trimmed, every mark comes earlier. */
internal fun RecordingPart.heardAt(milliseconds: Long): Long =
  if (isTrimmed) milliseconds.coerceIn(effectiveStartMs, effectiveEndMs) - effectiveStartMs else milliseconds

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
  readingOnly: Boolean = false,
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
  val context = LocalContext.current
  val minutes by produceState<Long?>(null, recording) {
    value = null
    while (recording) {
      value = withContext(Dispatchers.IO) { NotebookCapture.minutesLeft(context) }.takeIf { it < 60 }
      delay(10_000)
    }
  }
  // Between the request and the microphone there is a moment without either.
  val waiting by produceState(false, live.partId, part) {
    value = false
    if (live.partId != part) {
      delay(1_000)
      value = true
    }
  }
  val label = when {
    recording -> R.string.qn_recording
    paused && live.interrupted -> R.string.qn_record_interrupted
    paused -> R.string.qn_record_paused
    waiting -> R.string.qn_record_waiting
    else -> R.string.qn_working
  }
  // Il contenitore tiene tutta la riga: «Segna» nasce dalla pausa e «Riprova» prende il posto di chi se ne va.
  val glass = rememberFluidGlassNamespace()
  FluidGlassContainer(Modifier.fillMaxWidth()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = FluidScreenDefaults.HorizontalPadding),
      verticalAlignment = Alignment.CenterVertically) {
      Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
        Text(elapsedLabel(elapsed), style = MaterialTheme.typography.titleSmall,
          color = if (recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        // A phone has room for one of the two: «Interrotta» alone would not say that it goes on by itself.
        if (!paused || !live.waiting) Text(stringResource(label), style = MaterialTheme.typography.labelLarge)
        // Not an alert: it would take the next stroke, and stay after «Riprendi» in the notification.
        if (paused && live.interrupted) {
          val text = when {
            live.waiting -> R.string.qn_record_waits
            live.busy -> R.string.qn_record_busy
            else -> R.string.qn_record_taken
          }
          Text(stringResource(text), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (recording && live.awayMs > 0) {
          Text(stringResource(R.string.qn_record_went_on, elapsedLabel(live.awayMs)), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        minutes?.takeIf { it < 15 }?.let {
          Text(when {
            it < 0L -> stringResource(R.string.qlottocx_no_room)
            it == 0L -> stringResource(R.string.qlottocx_last_minute)
            else -> stringResource(R.string.qn_record_left, it.toInt())
          }, color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (draft.bookmarks.isNotEmpty()) {
          Text(stringResource(R.string.qn_record_marks, draft.bookmarks.size), style = MaterialTheme.typography.labelMedium)
        }
        // Enough for now, not for a whole lesson. Rounded, not to count down under the eyes of who is writing.
        minutes?.takeIf { it >= 15 }?.let {
          Text(stringResource(R.string.qn_record_room, (it / 5 * 5).toInt()), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium)
        }
      }
      if (recording || paused) {
        if (!readingOnly) FluidBarAction(FluidIcons.Star, stringResource(R.string.qn_record_mark), {
          session.mark(part, NotebookCapture.elapsedMs())
        }, Modifier.fluidGlassId("mark", glass))
        FluidBarAction(if (recording) FluidIcons.Pause else FluidIcons.PlayArrow,
          stringResource(if (recording) R.string.qn_record_pause else R.string.qn_record_resume), {
            finishText()
            if (recording) NotebookCapture.pause(part) else NotebookCapture.resume(part)
          }, Modifier.fluidGlassId("toggle", glass))
        // Last before «Termina», where «Pausa» is while recording: the voice can come back under a finger which is coming down.
        if (paused && live.waiting) FluidBarAction(FluidIcons.Pause, stringResource(R.string.qn_record_stay), {
          finishText()
          NotebookCapture.pause(part)
        }, Modifier.fluidGlassId("stay", glass))
        FluidBarAction(FluidIcons.Stop, stringResource(R.string.qn_record_finish), {
          finishText()
          NotebookCapture.finish(part)
        }, Modifier.fluidGlassId("stop", glass))
      } else if (live.partId != part || live.terminal) {
        FluidBarAction(FluidIcons.Replay, stringResource(R.string.qn_record_retry), recover,
          Modifier.fluidGlassId("retry", glass))
      }
    }
  }
}

@Composable
internal fun PlaybackBar(
  player: NotebookPlayer,
  status: Playback,
  follow: Boolean,
  onFollow: () -> Unit,
  onAddBookmark: ((String, Long) -> Unit)? = null,
  bookmarks: List<Bookmark> = emptyList(),
  onJumpBookmark: ((AudioAnchor) -> Unit)? = null,
  /** One row, for a window as low as a phone in landscape: the speed and the marks go in a menu. */
  compact: Boolean = false,
  /** What is chosen once for a whole lesson. */
  onOptions: (() -> Unit)? = null,
) {
  val part = status.partId ?: return
  var drag by remember(part) { mutableStateOf<Float?>(null) }
  val minTime = status.trimStartMs.coerceAtLeast(0L)
  val maxTime = status.trimEndMs.coerceAtLeast(minTime + 1L)
  val time = (drag?.toLong() ?: status.positionMs).coerceIn(minTime, maxTime)
  val shownElapsed = (time - minTime).coerceAtLeast(0L)
  val shownTotal = (maxTime - minTime).coerceAtLeast(1L)
  val partBookmarks = remember(bookmarks, part, minTime, maxTime) {
    bookmarks.filter { it.audio.partId == part && it.audio.startMs in minTime..maxTime }.sortedBy { it.audio.startMs }
  }
  val prevBookmark = partBookmarks.lastOrNull { it.audio.startMs < time - 1_500L }
  val nextBookmark = partBookmarks.firstOrNull { it.audio.startMs > time + 500L }
  val glass = rememberFluidGlassNamespace()
  fun id(name: String) = Modifier.fluidGlassId(name, glass)
  val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
  val numbers = remember(locale) { java.text.NumberFormat.getNumberInstance(locale) }
  val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
  fun rate(value: Float): String {
    val label = "${numbers.format(value)}×"
    return if (rtl) "\u2066$label\u2069" else label
  }
  val speed = if (status.speedUnconfirmed) "—" else remember(status.speed, locale, rtl) { rate(status.speed) }
  val speeds = {
    NotebookPlayer.SPEEDS.map { value ->
      FluidContextAction(label = rate(value), selected = !status.speedUnconfirmed && value == status.speed) { player.setSpeed(value) }
    }
  }
  val slider: @Composable (Modifier) -> Unit = { modifier ->
    if (status.loading) Spacer(modifier) else FluidSlider(
      value = time.coerceIn(minTime, maxTime).toFloat(),
      onValueChange = { drag = it },
      modifier = modifier,
      valueRange = minTime.toFloat()..maxTime.toFloat(),
      onValueChangeFinished = { drag?.let { player.seek(it.toLong()) }; drag = null },
      contentDescription = stringResource(R.string.qn_listen_position),
      stateDescription = stringResource(R.string.qn_listen_time, elapsedLabel(shownElapsed), elapsedLabel(shownTotal)),
    )
  }
  val low = compact && !status.failed
  // That the voice will stop by itself is said by its button.
  val restLeft = minutesLeft(status.rest)
  val optionsLabel = stringResource(R.string.qlottocs_options) + when (status.rest) {
    Rest.Never -> ""
    Rest.AfterThisPart -> " · " + stringResource(R.string.qlottocs_rest_part)
    is Rest.Later -> " · " + stringResource(R.string.qlottocs_rest_in, restLeft)
  }
  val optionsIcon = if (status.rest == Rest.Never) FluidIcons.Tune else FluidIcons.Bedtime
  val jumpTo = onJumpBookmark?.takeIf { partBookmarks.isNotEmpty() }
  Column(Modifier.fillMaxWidth().padding(horizontal = FluidScreenDefaults.HorizontalPadding)) {
    // Due contenitori, sopra e sotto il cursore: la maniglia di vetro del cursore non è un pezzo di nessuno dei due.
    FluidGlassContainer(Modifier.fillMaxWidth()) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (status.failed) {
          Text(
            stringResource(R.string.qn_listen_failed),
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
          )
        } else {
          FluidBarAction(if (status.playing) FluidIcons.Pause else FluidIcons.PlayArrow,
            stringResource(if (status.playing) R.string.qn_listen_pause else R.string.qn_listen_resume),
            if (status.playing) player::pause else player::resume, id("toggle"), enabled = !status.loading)
          FluidBarAction(FluidIcons.Replay, stringResource(R.string.qn_listen_earlier), {
            player.seek((time - 10_000).coerceAtLeast(minTime))
          }, id("back10"), enabled = !status.loading)
          FluidBarAction(FluidIcons.SkipNext, stringResource(R.string.qlottoe_playback_forward_10s), {
            player.seek((time + 10_000).coerceAtMost(maxTime))
          }, id("forward10").testTag("qvoice:playback-forward10"), enabled = !status.loading)
          val skipped = if (status.skippedMs > 0L) stringResource(R.string.qlottocs_skipped, silenceLabel(status.skippedMs)) else null
          // As short as the time it takes the place of, for the few seconds in which it is there.
          Text(if (skipped != null) "+" + silenceLabel(status.skippedMs) else if (status.loading) stringResource(R.string.qn_working) else elapsedLabel(shownElapsed),
            (if (low && !status.loading) Modifier.padding(horizontal = FluidMetrics.GlassSpacing)
            else if (low) Modifier.weight(1f).padding(horizontal = FluidMetrics.GlassSpacing)
            else Modifier.weight(1f).horizontalScroll(rememberScrollState())).semantics { if (skipped != null) contentDescription = skipped },
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
          // While it loads there is no place to go to, and its words are longer than a time.
          if (low && !status.loading) slider(Modifier.weight(1f))
          FluidBarAction(if (follow) FluidIcons.MyLocation else FluidIcons.LocationSearching,
            stringResource(if (follow) R.string.qn_listen_free else R.string.qn_listen_follow), onFollow,
            id("follow").semantics { selected = follow })
          if (low) {
            val words = listOf(R.string.qlottoe_playback_prev_bookmark, R.string.qlottoe_playback_next_bookmark, R.string.qlottoc_bookmark_add)
              .map { stringResource(it) }
            FluidBarAction(FluidIcons.MoreHoriz, stringResource(R.string.qlottobv_listen_more, speed), {},
              id("more").testTag("qvoice:playback-more"), opensOn = FluidMenuOpensOn.Tap, enabled = !status.loading, actions = {
                buildList {
                  if (onAddBookmark != null) add(FluidContextAction(words[2], icon = FluidIcons.Star) { onAddBookmark(part, time) })
                  if (jumpTo != null) {
                    add(FluidContextAction(words[0], icon = FluidIcons.ChevronLeft, enabled = prevBookmark != null) { prevBookmark?.let { jumpTo(it.audio) } })
                    add(FluidContextAction(words[1], icon = FluidIcons.ChevronRight, enabled = nextBookmark != null) { nextBookmark?.let { jumpTo(it.audio) } })
                  }
                  if (onOptions != null) add(FluidContextAction(optionsLabel, icon = optionsIcon, onClick = onOptions))
                  addAll(speeds())
                }
              })
          }
        }
        FluidBarAction(FluidIcons.Close, stringResource(R.string.qn_listen_stop), player::stop, id("close"))
      }
    }
    if (!status.failed) {
      if (!low) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
        slider(Modifier.weight(1f))
        Text(speed, style = MaterialTheme.typography.labelLarge, modifier = Modifier.semantics {
          this[androidx.compose.ui.semantics.SemanticsProperties.HideFromAccessibility] = Unit
        })
        FluidBarAction(FluidIcons.Speed, stringResource(R.string.qn_listen_speed, speed), {},
          opensOn = FluidMenuOpensOn.Tap, actions = speeds)
        if (onOptions != null) FluidBarAction(optionsIcon, optionsLabel, onOptions, Modifier.testTag("qvoice:playback-options"), enabled = !status.loading)
      }
      // La stella sta in mezzo e non si muove: al primo segno le due frecce nascono da lei, una per lato.
      if (!low) FluidGlassContainer(Modifier.fillMaxWidth()) {
        if (!status.loading) Row(
          Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing, Alignment.CenterHorizontally),
        ) {
          val jump = jumpTo
          if (jump != null) FluidBarAction(
            FluidIcons.ChevronLeft,
            stringResource(R.string.qlottoe_playback_prev_bookmark),
            { prevBookmark?.let { jump(it.audio) } },
            id("previous").testTag("qvoice:playback-prev-bm"),
            enabled = prevBookmark != null,
          )
          if (onAddBookmark != null) FluidBarAction(
            FluidIcons.Star,
            stringResource(R.string.qlottoc_bookmark_add),
            { onAddBookmark(part, time) },
            id("add").testTag("qvoice:playback-bookmark"),
          )
          if (jump != null) FluidBarAction(
            FluidIcons.ChevronRight,
            stringResource(R.string.qlottoe_playback_next_bookmark),
            { nextBookmark?.let { jump(it.audio) } },
            id("next").testTag("qvoice:playback-next-bm"),
            enabled = nextBookmark != null,
          )
        }
      }
      if (status.waiting) Text(stringResource(R.string.qlisten_waiting), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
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

/** Lotto F (Q7) · Stato onesto per-registrazione nella coda locale durevole (`TranscriptionLedger`). */
internal enum class LocalQueueBadge {
  QUEUED,
  CHARGING,
  WAITING_MEDIA,
  FAILED,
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
  leftAt: (Recording) -> ListeningPlace? = { null },
  playLinked: (AudioAnchor) -> Unit = play,
  correction: VoiceEditing = remember(note.info.id) { VoiceEditing() },
  readingOnly: Boolean = false,
  onAppendPart: ((String) -> Unit)? = null,
  onMoveRecording: ((String, String) -> Unit)? = null,
  moveCandidates: List<NoteInfo> = emptyList(),
  moveFolders: Map<String, String> = emptyMap(),
  onShareAudio: ((recordingId: String, partId: String) -> Unit)? = null,
  onShareTranscript: ((recordingId: String, versionId: String?, format: TranscriptExportFormat) -> Unit)? = null,
  loadWaveform: WaveformLoader? = null,
  queueStatuses: Map<String, LocalQueueBadge> = emptyMap(),
  /** What the computer at home is doing, when there is one. */
  computer: StateFlow<ComputerState>? = null,
) {
  val title = stringResource(R.string.qn_voice)
  var showLinks by remember(visible) { mutableStateOf(false) }
  var editing by correction::recordingId
  val target = correction.searchTarget?.validated(note, session, visible)
  FluidGlassModalPortal(visible = visible, onDismissRequest = {
    if (correction.source == null) {
      correction.close()
      onDismiss()
    } else if (!correction.saving) correction.closeRequest++
  },
    presentation = FluidGlassModalPresentation.Sheet, paneTitle = title, content = editorSheetContent {
    val picked = note.recordings.firstOrNull { it.id == editing }
    // One step at a time: back from a recording or from the links returns to the list, and a name being typed stays.
    FluidBackHandler(enabled = visible && !readingOnly && picked != null) { editing = null }
    FluidBackHandler(enabled = visible && (readingOnly || picked == null) && showLinks) { showLinks = false }
    if (!readingOnly && picked != null) {
      VoiceDetails(
        note = note,
        recording = picked,
        close = { correction.nameDrafts.remove(picked.id); editing = null },
        session = session,
        player = player,
        correction = correction,
        play = { onDismiss(); play(it) },
        playLinked = playLinked,
        onAppendPart = onAppendPart?.let { append -> { onDismiss(); append(picked.id) } },
        onMoveRecording = onMoveRecording?.let { move -> { targetId -> onDismiss(); move(picked.id, targetId) } },
        moveCandidates = moveCandidates,
        moveFolders = moveFolders,
        onShareAudio = onShareAudio?.let { share -> { partId -> onDismiss(); share(picked.id, partId) } },
        onShareTranscript = onShareTranscript?.let { share -> { vid, fmt -> onDismiss(); share(picked.id, vid, fmt) } },
        loadWaveform = loadWaveform,
      )
    } else if (showLinks) {
      ListeningPoints(note, { showLinks = false }, { onDismiss(); playLinked(it) })
    } else TranscriptSheetScaffold(
      title = title,
      noteId = note.info.id,
      player = player,
      modifier = target?.observeInput() ?: Modifier,
      message = stringResource(if (note.recordings.isEmpty()) R.string.qn_no_recordings else R.string.qn_listen_hint),
    ) {
      val context = LocalContext.current
      val listeningLead = remember(context) { ListeningLead(context) }
      if (!readingOnly) FluidButton(stringResource(R.string.qn_record), { onDismiss(); onRecord() }, fillWidth = true)
      if (!readingOnly && onTranscribe != null && note.recordings.any { it.canTranscribe }) {
        FluidButton(stringResource(R.string.qn_transcribe_all), { onDismiss(); onTranscribe() },
          style = FluidButtonStyle.Plain, fillWidth = true)
      }
      val linked = remember(note.pages) {
        note.pages.any { page -> page.text.anchors.isNotEmpty() || page.strokes.any { it.audio != null } }
      }
      if (linked) FluidButton(
        stringResource(R.string.qn_listen_points),
        { showLinks = true },
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
      )
      ListeningLeadSetting()
      note.recordings.forEachIndexed { order, recording ->
        key(recording.id) {
          val name = recording.title.ifBlank { stringResource(R.string.qn_record_name, order + 1) }
          val version = recording.versions.firstOrNull { it.id == recording.currentVersion }
          val result = target?.takeIf { it.mark.recordingId == recording.id }
          val transcript = result?.takeIf { it.mark.versionId != null }
          val titleResult = result?.takeIf { it.mark.versionId == null && it.mark.bookmarkId == null }
          val queueBadge = queueStatuses[recording.id]
          val expand = correction.expandedTranscriptId == recording.id &&
            (correction.searchMark == null || transcript != null)
          var showTranscript by rememberSaveable(recording.id) { mutableStateOf(expand) }
          LaunchedEffect(expand, transcript) {
            if (expand && transcript?.pending != false) showTranscript = true
          }
          FluidListGroup {
            var rowCount = 0
            val left = leftAt(recording)
            if (left != null) {
              rowCount++
              val part = recording.parts.firstOrNull { it.id == left.partId }
              FluidListRow(
                title = stringResource(R.string.qlottocw_resume_from, elapsedLabel(left.heardMs)),
                // With more than one of them, which one.
                subtitle = if (note.recordings.size > 1) name else "", subtitleMaxLines = 1,
                leading = { Icon(FluidIcons.PlayArrow, null) },
                onClick = {
                  val start = if (part != null) listeningLead.resumeStartMs(left, part) else left.positionMs
                  onDismiss()
                  play(AudioAnchor(left.partId, start, left.positionMs))
                },
                modifier = Modifier.testTag("qvoice:resume"),
              )
            }
            recording.parts.forEachIndexed { index, part ->
              if (rowCount++ > 0) FluidListDivider()
              val duration = elapsedLabel(part.effectiveDurationMs)
              val issue = part.playbackIssue(note)
              val trimSuffix = if (part.isTrimmed) " · ${stringResource(R.string.qlottof_trim_badge)}" else ""
              VoiceResultRow(
                target = titleResult.takeIf { index == 0 },
                title = name,
                subtitle = if (issue != null) stringResource(issue) else if (recording.parts.size == 1) "$duration$trimSuffix" else
                  stringResource(R.string.qn_part_name, index + 1, recording.parts.size) + " · $duration$trimSuffix",
                leading = { Icon(if (issue != null) FluidIcons.Info else FluidIcons.PlayArrow,
                  if (issue != null) null else stringResource(R.string.qn_listen)) },
                badge = if (index == 0 && queueBadge != null) ({
                  val (res, tone) = when (queueBadge) {
                    LocalQueueBadge.QUEUED -> R.string.qlottof_q7_badge_queued to FluidTone.Info
                    LocalQueueBadge.CHARGING -> R.string.qlottof_q7_badge_charging to FluidTone.Info
                    LocalQueueBadge.WAITING_MEDIA -> R.string.qlottof_q7_badge_media to FluidTone.Warning
                    LocalQueueBadge.FAILED -> R.string.qlottof_q7_badge_failed to FluidTone.Danger
                  }
                  val hearing = computer?.collectAsState()?.value
                  FluidStatusBadge(tone = if (queueBadge == LocalQueueBadge.QUEUED && (hearing == ComputerState.Refused || hearing == ComputerState.NoRoom)) FluidTone.Warning else tone, label = when {
                    hearing is ComputerState.Working && hearing.hearing.recordingId == recording.id && hearing.hearing.noteId == note.info.id ->
                      said(LocalContext.current, hearing)
                    hearing == ComputerState.Refused && queueBadge == LocalQueueBadge.QUEUED -> stringResource(R.string.qlottocr_waits_code)
                    hearing == ComputerState.NoRoom && queueBadge == LocalQueueBadge.QUEUED -> stringResource(R.string.qlottocr_no_room_short)
                    hearing != null && queueBadge == LocalQueueBadge.QUEUED -> stringResource(R.string.qlottocr_waits)
                    else -> stringResource(res)
                  })
                }) else null,
                onClick = if (issue != null) null else ({ onDismiss(); play(AudioAnchor(part.id, part.effectiveStartMs)) }),
              )
            }
            recording.bookmarks.forEachIndexed { index, mark ->
              if (rowCount++ > 0) FluidListDivider()
              val part = recording.parts.firstOrNull { it.id == mark.audio.partId }
              val issue = part?.playbackIssue(note)
              VoiceResultRow(
                target = result?.takeIf { it.mark.bookmarkId == mark.id },
                title = mark.label.ifBlank { stringResource(R.string.qn_record_mark_label, index + 1) },
                subtitle = if (issue == null) elapsedLabel(part?.heardAt(mark.audio.startMs) ?: mark.audio.startMs)
                  else stringResource(issue),
                leading = { Icon(FluidIcons.Star, null) },
                onClick = if (issue != null) null else ({ onDismiss(); play(mark.audio) }),
              )
            }
            if (version != null) {
              if (rowCount++ > 0) FluidListDivider()
              VoiceResultRow(
                target = titleResult.takeIf { recording.parts.isEmpty() },
                title = if (recording.parts.isEmpty()) name else stringResource(R.string.qn_transcript),
                subtitle = if (recording.parts.isEmpty()) stringResource(R.string.qn_listen_no_audio) else version.model,
                leading = { Icon(FluidIcons.Description, null) },
                onClick = { showTranscript = !showTranscript },
              )
            }
          }
          if (showTranscript && version != null) {
            TranscriptText(note, recording, version, session, transcript, player.state, play = playLinked)
          }
          if (!readingOnly) FluidButton(
            stringResource(R.string.qn_voice_options),
            { editing = recording.id },
            style = FluidButtonStyle.Plain,
            fillWidth = true,
            grip = FluidPressGrip.YieldsToScroll,
          )
        }
      }
    }
  })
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

/** Its owner is the ViewModel for this one open note. No text goes into a Bundle. */
internal class VoiceEditing(private val editing: () -> Unit = {}) {
  var visible by mutableStateOf(false)
  var recordingId by mutableStateOf<String?>(null)
  /** L5 · Trascrizione da aprire subito nel pannello voce dopo un salto dalla ricerca globale N5. */
  var expandedTranscriptId by mutableStateOf<String?>(null)
  internal var searchTarget by mutableStateOf<VoiceSearchTarget?>(null)
    private set
  var searchMark: VoiceSearchMark?
    get() = searchTarget?.mark
    set(value) { searchTarget = value?.let { VoiceSearchTarget(it, this) } }
  var source by mutableStateOf<RecordingVersion?>(null)
  var closeRequest by mutableIntStateOf(0)
  var saving by mutableStateOf(false)
  var error by mutableStateOf(false)
  var saved by mutableStateOf<String?>(null)
  /** H2 · Bozze nome registrazione e segnalibri in memoria (mai nel Bundle SavedInstanceState). */
  val nameDrafts = mutableMapOf<String, String>()
  val bookmarkDrafts = mutableMapOf<String, String>()
  /** Observed as what it holds: a page which is being drawn keeps its own, and never reads one born after it. */
  var memory by mutableStateOf(TranscriptDraftState())
    private set

  fun start(value: RecordingVersion) {
    editing()
    memory = TranscriptDraftState()
    source = value
    error = false
    saved = null
  }

  fun leave() {
    source = null
    memory = TranscriptDraftState()
  }

  fun clearSensitiveDrafts() {
    searchMark = null
    expandedTranscriptId = null
    nameDrafts.clear()
    bookmarkDrafts.clear()
    source = null
    memory = TranscriptDraftState()
    saved = null
  }

  fun close() {
    if (source != null) {
      if (!saving) closeRequest++
      return
    }
    visible = false
    recordingId = null
    expandedTranscriptId = null
    searchMark = null
    nameDrafts.clear()
    bookmarkDrafts.clear()
    saved = null
  }
}

@Composable
private fun VoiceDetails(
  note: NotebookDocument,
  recording: Recording,
  close: () -> Unit,
  session: NotebookSession,
  player: NotebookPlayer,
  correction: VoiceEditing,
  play: (AudioAnchor) -> Unit,
  playLinked: (AudioAnchor) -> Unit,
  onAppendPart: (() -> Unit)? = null,
  onMoveRecording: ((String) -> Unit)? = null,
  moveCandidates: List<NoteInfo> = emptyList(),
  moveFolders: Map<String, String> = emptyMap(),
  onShareAudio: ((partId: String) -> Unit)? = null,
  onShareTranscript: ((versionId: String?, format: TranscriptExportFormat) -> Unit)? = null,
  loadWaveform: WaveformLoader? = null,
) {
  var name by remember(recording.id) { mutableStateOf(correction.nameDrafts[recording.id] ?: recording.title) }
  LaunchedEffect(recording.id, name) { correction.nameDrafts[recording.id] = name }
  var remove by remember(recording.id) { mutableStateOf(false) }
  var pickingMoveTarget by remember(recording.id) { mutableStateOf(false) }
  var editingBookmarkId by remember(recording.id) { mutableStateOf<String?>(null) }
  var choice by remember(recording.id) { mutableStateOf(recording.currentVersion) }
  var compareWithCurrent by remember(recording.id, choice) { mutableStateOf(false) }
  var trimOpen by remember(recording.id) { mutableStateOf(false) }
  var copiedNotice by remember(recording.id, choice) { mutableStateOf(false) }
  val work = rememberCoroutineScope()
  val original = correction.source
  if (original != null) {
    fun applyEdit(edit: suspend () -> Boolean) {
      if (correction.saving || correction.source !== original) return
      correction.saving = true
      correction.error = false
      work.launch {
        try {
          if (edit()) {
            val fresh = session.state.value.document.recordings.singleOrNull { it.id == recording.id }
            choice = fresh?.currentVersion
            correction.leave()
            correction.saved = if (session.flush()) choice else null
          } else correction.error = true
        } finally { correction.saving = false }
      }
    }
    TranscriptEditPanel(original, correction.saving, correction::leave,
      replace = { start, end, text -> applyEdit { session.correctWords(recording.id, original, start, end, text) } },
      rename = { part, from, to -> applyEdit { session.correctSpeaker(recording.id, original, part, from, to) } },
      closeRequest = correction.closeRequest, refused = correction.error, memory = correction.memory,
      partIds = remember(recording.parts) { recording.parts.map { it.id } })
    return
  }
  if (pickingMoveTarget) {
    FluidBackHandler { pickingMoveTarget = false }
    val allowedTargets = remember(moveCandidates, note.info.id, note.info.locked) {
      moveCandidates.filter { candidate ->
        candidate.id != note.info.id &&
          candidate.trashedAt == null &&
          DocumentKind.isSupported(candidate.kind) &&
          (!note.info.locked || candidate.locked)
      }
    }
    MoveTargets(allowedTargets, moveFolders, pick = { target ->
      player.stop()
      pickingMoveTarget = false
      correction.nameDrafts.remove(recording.id)
      close()
      onMoveRecording?.invoke(target.id)
    }, cancel = { pickingMoveTarget = false })
    return
  }
  if (remove) {
    FluidBackHandler { remove = false }
    FluidSheetScaffold(title = stringResource(R.string.qn_voice_confirm),
      message = stringResource(R.string.qn_voice_detail)) {
      FluidButton(stringResource(R.string.qn_voice_remove), {
        player.stop()
        correction.nameDrafts.remove(recording.id)
        session.removeRecording(recording.id)
        close()
      }, style = FluidButtonStyle.Destructive, fillWidth = true)
      FluidButton(stringResource(R.string.qn_cancel), { remove = false }, style = FluidButtonStyle.Plain, fillWidth = true)
    }
    return
  }
  TranscriptSheetScaffold(title = stringResource(R.string.qn_voice_options), noteId = note.info.id, player = player) {
    FluidTextField(value = name, onValueChange = { if (it.length <= 512) name = it },
      label = stringResource(R.string.qn_voice_title), modifier = Modifier.fillMaxWidth())
    FluidButton(stringResource(R.string.qn_voice_save), {
      correction.nameDrafts.remove(recording.id)
      session.renameRecording(recording.id, name)
      close()
    }, enabled = name.isNotBlank() && name.trim() != recording.title, fillWidth = true)
    if (onAppendPart != null && note.draft == null) {
      FluidButton(
        text = stringResource(R.string.qlottoc_voice_append_part),
        onClick = {
          close()
          onAppendPart()
        },
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.testTag("qvoice:append-part"),
      )
    }
    if (onMoveRecording != null && note.draft == null) {
      FluidButton(
        text = stringResource(R.string.qlottoc_voice_move),
        onClick = { pickingMoveTarget = true },
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        modifier = Modifier.testTag("qvoice:move-recording"),
      )
    }
    // Lotto F (Q7) · Condivisione audio pulito (D54 fail-closed: nascosta su note bloccate o con bozza attiva).
    if (!note.info.locked && note.draft == null && onShareAudio != null && recording.parts.isNotEmpty()) {
      if (recording.parts.size == 1) {
        val part = recording.parts.single()
        FluidButton(
          text = stringResource(R.string.qlottof_share_audio),
          onClick = { onShareAudio(part.id) },
          enabled = part.playbackIssue(note) == null,
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
          grip = FluidPressGrip.YieldsToScroll,
          modifier = Modifier.testTag("qvoice:share-audio"),
        )
      } else {
        FluidListGroup {
          recording.parts.forEachIndexed { idx, part ->
            if (idx > 0) FluidListDivider()
            val issue = part.playbackIssue(note)
            FluidListRow(
              title = stringResource(R.string.qlottof_share_audio_part, idx + 1),
              subtitle = if (issue != null) stringResource(issue) else elapsedLabel(part.effectiveDurationMs),
              leading = { Icon(FluidIcons.AudioFile, contentDescription = null) },
              badge = if (issue == null) ({ Icon(FluidIcons.Share, contentDescription = null) }) else null,
              onClick = if (issue == null) ({ onShareAudio(part.id) }) else null,
              disclosure = false,
            )
          }
        }
      }
    }
    // Lotto F (T24) · Ritaglio audio non distruttivo con forma d'onda, FluidRangeSlider, Anteprima, Applica e Ripristina 1-Undo.
    val trimmableParts = remember(recording.parts, note.missingMedia) {
      recording.parts.filter { it.playbackIssue(note) == null && it.durationMs >= 1_000L }
    }
    if (note.draft == null && trimmableParts.isNotEmpty()) {
      FluidButton(
        text = stringResource(if (trimOpen) R.string.qlottof_trim_close else R.string.qlottof_trim_open),
        onClick = { trimOpen = !trimOpen },
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qvoice:trim-toggle"),
      )
      if (trimOpen) {
        FluidInlineMessage(message = stringResource(R.string.qlottof_trim_hint), tone = FluidTone.Info)
        trimmableParts.forEachIndexed { idx, part ->
          key(part.id) {
            AudioPartTrimEditor(
              note = note,
              recordingId = recording.id,
              part = part,
              partLabel = if (trimmableParts.size > 1) stringResource(R.string.qn_part_name, idx + 1, trimmableParts.size) else null,
              session = session,
              player = player,
              loadWaveform = loadWaveform,
            )
          }
        }
      }
    }
    // Q7 · Gestione completa segnalibri (aggiungi, rinomina, elimina con Undo/Redo; bloccata durante bozza attiva)
    if (recording.parts.isNotEmpty() || recording.bookmarks.isNotEmpty()) {
      Text(
        stringResource(R.string.qlottoc_bookmarks_title, recording.bookmarks.size),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.semantics { heading() },
      )
      if (recording.parts.isNotEmpty() && note.draft == null) {
        FluidButton(
          text = stringResource(R.string.qlottoc_bookmark_add),
          onClick = {
            // Read when it is asked for: the player says where it is seven times a second.
            val playback = player.state.value
            val activePart = playback.partId?.let { pid -> recording.parts.firstOrNull { it.id == pid } }
            val targetPart = activePart ?: recording.parts.first()
            val targetTime = if (activePart != null) playback.positionMs.coerceIn(0L, targetPart.durationMs)
              else targetPart.effectiveStartMs
            session.addBookmark(recording.id, targetPart.id, targetTime, "")
          },
          style = FluidButtonStyle.Plain,
          fillWidth = true,
          grip = FluidPressGrip.YieldsToScroll,
          modifier = Modifier.testTag("qvoice:bookmark-add"),
        )
      }
      if (recording.bookmarks.isNotEmpty()) {
        FluidListGroup {
          recording.bookmarks.forEachIndexed { idx, mark ->
            if (idx > 0) FluidListDivider()
            key(mark.id) {
              val bookmarkDisplayTitle = mark.label.ifBlank { stringResource(R.string.qn_record_mark_label, idx + 1) }
              if (editingBookmarkId == mark.id && note.draft == null) {
                var bmDraft by remember(mark.id) { mutableStateOf(correction.bookmarkDrafts[mark.id] ?: mark.label) }
                LaunchedEffect(mark.id, bmDraft) { correction.bookmarkDrafts[mark.id] = bmDraft }
                Column(Modifier.fillMaxWidth().padding(FluidMetrics.GlassSpacing), verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing)) {
                  FluidTextField(
                    value = bmDraft,
                    onValueChange = { if (it.length <= 200) bmDraft = it },
                    label = stringResource(R.string.qlottoc_bookmark_label_hint),
                    modifier = Modifier.fillMaxWidth().testTag("qvoice:bookmark-input:${mark.id}"),
                  )
                  @OptIn(ExperimentalLayoutApi::class)
                  FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
                    verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
                  ) {
                    FluidButton(
                      text = stringResource(R.string.qlottoc_bookmark_save),
                      onClick = {
                        session.renameBookmark(recording.id, mark.id, bmDraft)
                        correction.bookmarkDrafts.remove(mark.id)
                        editingBookmarkId = null
                      },
                      grip = FluidPressGrip.YieldsToScroll,
                      modifier = Modifier.testTag("qvoice:bookmark-save:${mark.id}"),
                    )
                    FluidButton(
                      text = stringResource(R.string.qn_cancel),
                      onClick = {
                        correction.bookmarkDrafts.remove(mark.id)
                        editingBookmarkId = null
                      },
                      style = FluidButtonStyle.Plain,
                      grip = FluidPressGrip.YieldsToScroll,
                    )
                  }
                }
              } else {
                val part = recording.parts.firstOrNull { it.id == mark.audio.partId }
                val issue = part?.playbackIssue(note)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                  Box(Modifier.weight(1f)) {
                    FluidListRow(
                      title = bookmarkDisplayTitle,
                      subtitle = if (issue == null) elapsedLabel(part?.heardAt(mark.audio.startMs) ?: mark.audio.startMs)
                        else stringResource(issue),
                      leading = { Icon(FluidIcons.Star, null) },
                      disclosure = false,
                      onClick = if (issue == null) ({ play(mark.audio) }) else null,
                    )
                  }
                  if (note.draft == null) {
                    FluidBarAction(
                      FluidIcons.Edit,
                      "${stringResource(R.string.qlottoc_bookmark_rename)} · $bookmarkDisplayTitle",
                      { editingBookmarkId = mark.id },
                      modifier = Modifier.testTag("qvoice:bookmark-rename:${mark.id}"),
                    )
                    FluidBarAction(
                      FluidIcons.Delete,
                      "${stringResource(R.string.qlottoc_bookmark_delete)} · $bookmarkDisplayTitle",
                      {
                        correction.bookmarkDrafts.remove(mark.id)
                        session.removeBookmark(recording.id, mark.id)
                      },
                      modifier = Modifier.testTag("qvoice:bookmark-delete:${mark.id}"),
                    )
                  }
                }
              }
            }
          }
        }
      }
    }
    if (recording.versions.isNotEmpty()) {
      Text(
        stringResource(R.string.qn_transcripts),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.semantics { heading() },
      )
      FluidListGroup {
        recording.versions.forEachIndexed { index, version ->
          if (index > 0) FluidListDivider()
          FluidListRow(
            title = version.model.ifBlank { stringResource(R.string.qn_voice_version, index + 1) },
            subtitle = if (recording.currentVersion == version.id) stringResource(R.string.qn_voice_current)
              else version.text.take(72).trimEnd { it.isHighSurrogate() },
            selected = choice == version.id,
            disclosure = false,
            badge = if (choice == version.id) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
            onClick = { choice = version.id },
          )
        }
      }
      recording.versions.firstOrNull { it.id == choice }?.let { version ->
        val currentVersion = recording.versions.firstOrNull { it.id == recording.currentVersion }
        if (version.id == recording.currentVersion) {
          if (correction.saved == version.id) Text(stringResource(R.string.qn_transcript_corrected),
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.semantics {
              this[androidx.compose.ui.semantics.SemanticsProperties.LiveRegion] = androidx.compose.ui.semantics.LiveRegionMode.Polite
            })
          FluidButton(stringResource(R.string.qn_transcript_edit), { correction.start(version) },
            enabled = !correction.saving, style = FluidButtonStyle.Tinted, fillWidth = true)
        } else {
          FluidButton(stringResource(R.string.qn_voice_use), {
            session.selectTranscript(recording.id, version.id)
            close()
          }, fillWidth = true)
          if (currentVersion != null) {
            FluidButton(
              text = stringResource(
                if (compareWithCurrent) R.string.qlottoc_transcript_hide_compare else R.string.qlottoc_transcript_compare,
              ),
              onClick = { compareWithCurrent = !compareWithCurrent },
              style = FluidButtonStyle.Tinted,
              fillWidth = true,
              modifier = Modifier.testTag("qvoice:diff-toggle"),
            )
            if (compareWithCurrent) {
              TranscriptVersionDiffView(currentVersion.text, version.text)
            }
          }
        }
        if (!note.info.locked && version.text.isNotBlank()) {
          @OptIn(ExperimentalLayoutApi::class)
          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
            verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
          ) {
            val fallbackTitle = stringResource(R.string.qlottof_transcript_fallback_title)
            val copy = noteTextCopy(note.info.id, sensitive = true)
            FluidButton(
              text = stringResource(R.string.qlottof_copy_transcript),
              onClick = {
                val formatted = TranscriptFormatter.format(
                  recording,
                  version,
                  TranscriptExportFormat.PLAIN_TEXT,
                  fallbackTitle = fallbackTitle,
                )
                copiedNotice = copy(formatted)
              },
              style = FluidButtonStyle.Plain,
              grip = FluidPressGrip.YieldsToScroll,
              modifier = Modifier.testTag("qvoice:copy-transcript"),
            )
            if (onShareTranscript != null) {
              FluidButton(
                text = stringResource(R.string.qlottof_share_transcript_txt),
                onClick = { onShareTranscript(version.id, TranscriptExportFormat.PLAIN_TEXT) },
                style = FluidButtonStyle.Plain,
                grip = FluidPressGrip.YieldsToScroll,
                modifier = Modifier.testTag("qvoice:share-transcript-txt"),
              )
              FluidButton(
                text = stringResource(R.string.qlottof_share_transcript_md),
                onClick = { onShareTranscript(version.id, TranscriptExportFormat.MARKDOWN) },
                style = FluidButtonStyle.Plain,
                grip = FluidPressGrip.YieldsToScroll,
                modifier = Modifier.testTag("qvoice:share-transcript-md"),
              )
            }
          }
          if (copiedNotice) {
            Text(
              text = stringResource(R.string.qlottof_copied_transcript),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
          }
        }
        if (!compareWithCurrent || version.id == recording.currentVersion) {
          TranscriptText(note, recording, version, session, null, player.state, autoFollow = false, play = playLinked)
        }
      }
    }
    FluidButton(stringResource(R.string.qn_voice_remove), { remove = true },
      style = FluidButtonStyle.Destructive, fillWidth = true)
    FluidButton(stringResource(R.string.qn_voice), close, style = FluidButtonStyle.Plain, fillWidth = true)
  }
}

internal typealias WaveformLoader = suspend (RecordingPart, (WaveformDraft) -> Unit) -> List<Float>

@Composable
private fun AudioPartTrimEditor(
  note: NotebookDocument,
  recordingId: String,
  part: RecordingPart,
  partLabel: String?,
  session: NotebookSession,
  player: NotebookPlayer,
  loadWaveform: WaveformLoader?,
) {
  val durationF = part.durationMs.coerceAtLeast(1L).toFloat()
  val minWindowF = minOf(500L, part.durationMs).toFloat()
  var range by remember(part.id, part.durationMs, part.trimStartMs, part.trimEndMs) {
    mutableStateOf(part.effectiveStartMs.toFloat()..part.effectiveEndMs.toFloat())
  }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val available = !part.needsReview && part.asset.sha256 !in note.missingMedia
  // Ogni richiesta ha uno stato proprio. Un vecchio decoder può terminare dopo il suo successore.
  val waveform by key(lifecycle, session, part.id, part.asset.sha256, part.durationMs, note.info.locked, available) {
    produceState<WaveformDraft?>(null) {
      if (!available || loadWaveform == null) return@produceState
      lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        try {
          val final = loadWaveform(part) { value = it }
          value = WaveformDraft(final, decoded = final.size, sampled = false, complete = true)
          kotlinx.coroutines.awaitCancellation()
        } finally {
          value = null
        }
      }
    }
  }
  val peaks = waveform?.peaks.orEmpty()
  val decoded = waveform?.decoded ?: 0
  val partial = waveform?.complete == false
  val startMs = range.start.toLong().coerceIn(0L, part.durationMs)
  val endMs = range.endInclusive.toLong().coerceIn(startMs, part.durationMs)
  val activeColor = MaterialTheme.colorScheme.primary
  val dimmedColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f)

  FluidGlassContainer {
    Column(
      modifier = Modifier.fillMaxWidth().padding(FluidMetrics.GlassSpacing),
      verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    ) {
      if (partLabel != null) {
        Text(partLabel, style = MaterialTheme.typography.labelLarge)
      }
      Text(
        text = stringResource(
          R.string.qlottof_trim_range,
          elapsedLabel(startMs),
          elapsedLabel(endMs),
          elapsedLabel((endMs - startMs).coerceAtLeast(0L)),
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      if (partial) {
        Text(
          stringResource(if (waveform?.sampled == true && decoded < peaks.size) R.string.qn_waveform_estimated else R.string.qn_waveform_partial),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      if (!available || loadWaveform == null || waveform != null && peaks.isEmpty()) {
        Text(stringResource(R.string.qn_waveform_missing), style = MaterialTheme.typography.bodySmall)
      } else if (waveform == null) {
        Box(Modifier.fillMaxWidth().heightIn(min = FluidMetrics.TouchTarget), contentAlignment = Alignment.Center) {
          Text(stringResource(R.string.qn_working), style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
      } else Canvas(Modifier.fillMaxWidth().height(FluidMetrics.TouchTarget)) {
        if (peaks.isEmpty()) return@Canvas
        val count = peaks.size
        val step = size.width / count
        val barWidth = (step * 0.62f).coerceAtLeast(2f)
        val startFrac = (range.start / durationF).coerceIn(0f, 1f)
        val endFrac = (range.endInclusive / durationF).coerceIn(startFrac, 1f)
        for (i in 0 until count) {
          if (peaks[i] <= 0f) continue
          val frac = (i + 0.5f) / count
          val h = (peaks[i] * size.height).coerceAtLeast(4f)
          val x = i * step + (step - barWidth) / 2f
          val y = (size.height - h) / 2f
          drawRoundRect(
            color = when {
              frac !in startFrac..endFrac -> dimmedColor
              i >= decoded -> activeColor.copy(alpha = 0.5f)
              else -> activeColor
            },
            topLeft = Offset(x, y),
            size = Size(barWidth, h),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
          )
        }
      }
      DisposableEffect(part.id) {
        // It was only a try: closing the cut ends it, and is not a lesson which goes on.
        onDispose { if (player.previewing == part.id) player.stop() }
      }
      FluidRangeSlider(
        value = range,
        onValueChange = { range = it },
        valueRange = 0f..durationF,
        minDistance = minWindowF,
        startContentDescription = stringResource(R.string.qlottof_trim_start_cd, elapsedLabel(startMs)),
        endContentDescription = stringResource(R.string.qlottof_trim_end_cd, elapsedLabel(endMs)),
        modifier = Modifier.fillMaxWidth().testTag("qvoice:trim-slider:${part.id}"),
      )
      @OptIn(ExperimentalLayoutApi::class)
      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
      ) {
        FluidButton(
          text = stringResource(R.string.qlottof_trim_preview),
          onClick = {
            // A button already under the finger still answers when the note has closed: no voice for a page which left.
            if (session.closed) return@FluidButton
            // M1 · Passa una copia leggera con i limiti correnti delle maniglie (anche non ancora applicati).
            val previewPart = part.copy(
              trimStartMs = startMs,
              trimEndMs = endMs.takeIf { it < part.durationMs },
            )
            val previewNote = note.copy(
              recordings = note.recordings.map { rec ->
                // Only what is being cut: at its end there is nothing after it.
                if (rec.id != recordingId) rec else rec.copy(parts = listOf(previewPart))
              },
            )
            player.play(previewNote, part.id, startMs, preview = true)
          },
          style = FluidButtonStyle.Plain,
          grip = FluidPressGrip.YieldsToScroll,
          modifier = Modifier.testTag("qvoice:trim-preview:${part.id}"),
        )
        FluidButton(
          text = stringResource(R.string.qlottof_trim_apply),
          onClick = {
            player.stop()
            session.trimRecordingPart(recordingId, part.id, startMs, endMs.takeIf { it < part.durationMs })
          },
          enabled = startMs != part.effectiveStartMs || endMs != part.effectiveEndMs,
          style = FluidButtonStyle.Tinted,
          grip = FluidPressGrip.YieldsToScroll,
          modifier = Modifier.testTag("qvoice:trim-apply:${part.id}"),
        )
        if (part.isTrimmed) {
          FluidButton(
            text = stringResource(R.string.qlottof_trim_reset),
            onClick = {
              player.stop()
              session.resetRecordingTrim(recordingId, part.id)
            },
            style = FluidButtonStyle.Plain,
            grip = FluidPressGrip.YieldsToScroll,
            modifier = Modifier.testTag("qvoice:trim-reset:${part.id}"),
          )
        }
      }
    }
  }
}

@Composable
private fun TranscriptVersionDiffView(currentText: String, candidateText: String) {
  val diff by produceState<TranscriptDiffResult?>(null, currentText, candidateText) {
    value = withContext(Dispatchers.Default) { TranscriptDiff.compare(currentText, candidateText) }
  }
  val result = diff ?: return
  val errorColor = MaterialTheme.colorScheme.error
  val primaryColor = MaterialTheme.colorScheme.primary
  Column(
    modifier = Modifier.fillMaxWidth().testTag("qvoice:diff-view"),
    verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    Text(
      text = when {
        !result.hasChanges && !result.truncated -> stringResource(R.string.qlottoc_transcript_diff_same)
        result.truncated && result.addedWords == 0 && result.removedWords == 0 ->
          stringResource(R.string.qlottoc_transcript_diff_truncated)
        else -> stringResource(R.string.qlottoc_transcript_diff_summary, result.addedWords, result.removedWords)
      },
      style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (result.truncated && (result.addedWords > 0 || result.removedWords > 0)) {
      Text(
        text = stringResource(R.string.qlottoc_transcript_diff_truncated),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    if (result.hasChanges) {
      val styled = remember(result, errorColor, primaryColor) {
        buildAnnotatedString {
          result.chunks.forEach { chunk ->
            when (chunk.kind) {
              TranscriptDiffKind.EQUAL -> append(chunk.text)
              TranscriptDiffKind.REMOVED -> withStyle(
                SpanStyle(color = errorColor, textDecoration = TextDecoration.LineThrough),
              ) { append("−${chunk.text}") }
              TranscriptDiffKind.ADDED -> withStyle(
                SpanStyle(color = primaryColor, fontWeight = FontWeight.SemiBold),
              ) { append("+${chunk.text}") }
            }
          }
        }
      }
      Text(styled, style = MaterialTheme.typography.bodyMedium)
    }
  }
}

@Composable
private fun ListeningPoints(note: NotebookDocument, close: () -> Unit, play: (AudioAnchor) -> Unit) {
  val voices = remember(note.pages, note.recordings) { note.listeningVoices() }
  FluidSheetScaffold(
    title = stringResource(R.string.qn_listen_links), scrollable = false,
    actions = { FluidButton(stringResource(R.string.qn_voice), close, fillWidth = true) },
  ) {
    LazyColumn(Modifier.fillMaxWidth()) {
      for (voice in voices) {
        val part = voice.part
        val recording = voice.recording
        // The same word at the same minute of two recordings is not the same moment.
        if (voices.size > 1) item {
          val named = when {
            recording == null -> stringResource(R.string.qlottocm_voice_gone)
            recording.title.isBlank() -> stringResource(R.string.qn_record_name, voice.order)
            voice.sameName > 0 -> stringResource(R.string.qlottocm_voice_number, recording.title.trim(), voice.sameName)
            else -> recording.title
          }
          FluidSectionHeader(if (recording != null && recording.parts.size > 1) stringResource(R.string.qlottocm_voice_part, named, voice.number) else named,
            modifier = Modifier.semantics { heading() })
        }
        items(voice.points) { point ->
          val issue = if (part == null) R.string.qn_media_waiting else part.playbackIssue(note)
          FluidListRow(
            title = point.text?.ifBlank { stringResource(R.string.qn_listen_text) }
              ?: pluralStringResource(R.plurals.qlottocm_by_hand, point.strokes, point.strokes),
            titleMaxLines = 2,
            subtitle = if (issue != null) stringResource(issue) else
              stringResource(R.string.qn_listen_location, point.page + 1,
                elapsedLabel(part?.heardAt(point.anchor.startMs) ?: point.anchor.startMs)),
            leading = { if (issue == null) Icon(FluidIcons.PlayArrow, stringResource(R.string.qn_listen_here))
              else Icon(FluidIcons.Info, null) },
            onClick = if (issue == null) ({ play(point.anchor) }) else null,
          )
        }
      }
    }
  }
}

/** The moments which can still be heard. Two which were cut away begin at the same point: they are one choice. */
internal fun NotebookDocument.reachable(moments: List<AudioAnchor>): List<AudioAnchor> {
  if (moments.size < 2) return moments
  val parts = recordings.flatMap { it.parts }.associateBy { it.id }
  return moments.distinctBy { it.partId to (parts[it.partId]?.heardAt(it.startMs) ?: it.startMs) }
}

@Composable
internal fun JumpToAudio(note: NotebookDocument, hits: List<AudioAnchor>, close: () -> Unit, play: (AudioAnchor) -> Unit) {
  if (hits.isEmpty()) return
  val title = stringResource(R.string.qn_listen_multiple)
  val choices = remember(hits, note.recordings) { note.reachable(hits) }
  val parts = remember(note.recordings) { note.recordings.flatMap { it.parts }.associateBy { it.id } }
  fun heard(anchor: AudioAnchor) = parts[anchor.partId]?.heardAt(anchor.startMs) ?: anchor.startMs
  // Two moments which would show the same second, in the time of the kept part, also say the milliseconds.
  val coincident = remember(choices, parts) { choices.groupingBy { it.partId to heard(it) / 1000 }.eachCount() }
  val destinations = remember(note.recordings) {
    buildMap {
      note.recordings.forEachIndexed { index, recording ->
        recording.parts.forEachIndexed { part, item -> put(item.id, index to part) }
      }
    }
  }
  val locale = LocalResources.current.configuration.locales[0]
  val separator = remember(locale) { java.text.DecimalFormatSymbols.getInstance(locale).decimalSeparator }
  FluidGlassModalPortal(visible = true, onDismissRequest = close, presentation = FluidGlassModalPresentation.Sheet,
    paneTitle = title) {
    FluidSheetScaffold(title = title, scrollable = false) {
      LazyColumn(Modifier.fillMaxWidth()) {
        fluidGroupedItems(choices, animateItems = false) { anchor ->
          val (index, part) = destinations[anchor.partId] ?: return@fluidGroupedItems
          val recording = note.recordings[index]
          val issue = recording.parts[part].playbackIssue(note)
          val label = recording.title.ifBlank { stringResource(R.string.qn_record_name, index + 1) }
          val target = heard(anchor)
          val time = if (coincident.getValue(anchor.partId to target / 1000) > 1)
            elapsedLabel(target) + separator + (target % 1000).toString().padStart(3, '0')
          else elapsedLabel(target)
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

/** One row with everything in it: six buttons, the time, and a cursor which can still be taken. Larger words want a larger row. */
internal fun playbackFitsOneRow(width: Dp, fontScale: Float) = width >= 560.dp * fontScale.coerceIn(1f, 1.3f)
