package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_LINKS = 64

/** Exposed for verification without triggering composition or layout on playback ticks. */
internal val ActiveSpokenRange = SemanticsPropertyKey<IntRange?>("ActiveSpokenRange")

internal class TranscriptSheetHost(val scroll: ScrollState) {
  var manualScroll by mutableIntStateOf(0)
    private set
  private var programmatic = 0
  private var expectedScroll: Int? = null
  private val followActions = mutableStateMapOf<String, () -> Unit>()
  private val listeningParts = mutableStateMapOf<String, Set<String>>()

  val followAction: (() -> Unit)?
    get() = followActions.values.firstOrNull()

  val openPartIds: Set<String>
    get() = if (listeningParts.isEmpty()) emptySet() else listeningParts.values.flatten().toSet()

  fun setFollowAction(recordingId: String, action: (() -> Unit)?) {
    if (action == null) followActions.remove(recordingId) else followActions[recordingId] = action
  }

  fun setListeningParts(recordingId: String, parts: Set<String>?) {
    if (parts.isNullOrEmpty()) listeningParts.remove(recordingId) else listeningParts[recordingId] = parts
  }

  suspend fun runProgrammatic(block: suspend () -> Unit) {
    programmatic++
    try {
      block()
    } finally {
      expectedScroll = scroll.value
      programmatic--
    }
  }

  fun consumeExpectedScroll(value: Int): Boolean {
    val expected = expectedScroll ?: return false
    if (expected == value) {
      expectedScroll = null
      return true
    }
    return false
  }

  fun onManualScroll() {
    expectedScroll = null
    manualScroll++
  }

  val isProgrammatic get() = programmatic > 0
}

internal val LocalTranscriptSheetHost = compositionLocalOf<TranscriptSheetHost?> { null }

private data class TranscriptPlayControl(val playing: Boolean, val loading: Boolean)

@Composable
internal fun TranscriptSheetScaffold(
  title: String,
  noteId: String,
  player: NotebookPlayer,
  modifier: Modifier = Modifier,
  message: String? = null,
  content: @Composable ColumnScope.() -> Unit,
) {
  val scroll = rememberScrollState()
  val host = remember(scroll) { TranscriptSheetHost(scroll) }
  LaunchedEffect(host) {
    launch {
      host.scroll.interactionSource.interactions.collect { interaction ->
        if (interaction is DragInteraction.Start) host.onManualScroll()
      }
    }
    var lastValue = host.scroll.value
    var lastMax = host.scroll.maxValue
    snapshotFlow { host.scroll.value to host.scroll.maxValue }.collect { (value, max) ->
      val clampedByShrink = value == max && max < lastMax
      lastMax = max
      if (value != lastValue) {
        lastValue = value
        val expected = host.consumeExpectedScroll(value)
        if (!host.isProgrammatic && !expected && !clampedByShrink) host.onManualScroll()
      }
    }
  }
  val control by remember(player, host, noteId) {
    combine(player.state, snapshotFlow { host.openPartIds }) { p, openParts ->
      val partId = p.partId
      if (partId == null || p.failed || p.preview || (p.noteId != null && p.noteId != noteId) || partId !in openParts) {
        null
      } else {
        val end = p.trimEndMs.takeIf { it > 0L } ?: p.durationMs
        if (!p.playing && !p.wanted && end > 0L && p.positionMs >= end) null
        else TranscriptPlayControl(playing = p.playing, loading = p.loading)
      }
    }.distinctUntilChanged()
  }.collectAsStateWithLifecycle(initialValue = null)
  val followBack = host.followAction
  val showFooter = control != null || followBack != null
  FluidSheetScaffold(
    title = title,
    modifier = modifier,
    scrollable = false,
    actions = if (!showFooter) null else ({
      Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        control?.let { live ->
          FluidBarAction(
            if (live.playing) FluidIcons.Pause else FluidIcons.PlayArrow,
            stringResource(if (live.playing) R.string.qn_listen_pause else R.string.qn_listen_resume),
            if (live.playing) player::pause else player::resume,
            Modifier.testTag("qvoice:transcript-toggle"),
            enabled = !live.loading,
          )
        }
        followBack?.let { back ->
          FluidButton(
            text = stringResource(R.string.qlottodn_follow_voice),
            onClick = back,
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            modifier = Modifier.weight(1f).testTag("qvoice:follow-voice"),
          )
        }
      }
    }),
  ) {
    CompositionLocalProvider(LocalTranscriptSheetHost provides host) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .pointerInput(host) {
            awaitPointerEventScope {
              while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type == PointerEventType.Scroll) host.onManualScroll()
              }
            }
          }
          .verticalScroll(host.scroll),
        verticalArrangement = Arrangement.spacedBy(FluidSheetScaffoldDefaults.BodyGap),
      ) {
        if (!message.isNullOrBlank()) {
          Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        content()
      }
    }
  }
}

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
  private val playableParts = recording.parts.filterNot { it.id in hidden }
  val listeningPartIds: Set<String> = playableParts.mapTo(hashSetOf()) { it.id }
  private val index = TranscriptLinks(recording.copy(parts = playableParts), version, checkCancelled)
  val hasTimings: Boolean get() = index.hasTimings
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

  /** Whether [playback] is active on this recording (playing or paused mid-part, not ended or previewing). */
  fun isListening(noteId: String, playback: Playback): Boolean {
    val partId = playback.partId ?: return false
    if (playback.failed || playback.preview || !index.hasTimings) return false
    if (playback.noteId != null && playback.noteId != noteId) return false
    if (partId !in listeningPartIds) return false
    val end = playback.trimEndMs.takeIf { it > 0L } ?: playback.durationMs
    if (!playback.playing && !playback.wanted && end > 0L && playback.positionMs >= end) return false
    return true
  }

  fun activeRange(noteId: String, playback: Playback): IntRange? {
    if (!isListening(noteId, playback)) return null
    val partId = playback.partId ?: return null
    return index.activeRangeAt(partId, playback.positionMs)
  }

  fun earliestTimeMs(note: NotebookDocument, recording: Recording, range: IntRange): Long? =
    index.earliestIn(range)?.let { note.heardTime(recording, it) }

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
) = TranscriptText(note, recording, version, session, null, null, play)

@Composable
internal fun TranscriptText(
  note: NotebookDocument, recording: Recording, version: RecordingVersion,
  session: NotebookSession, target: VoiceSearchTarget?,
  playback: StateFlow<Playback>? = null,
  play: (AudioAnchor) -> Unit,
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
    var following by remember { mutableStateOf(target?.pending != true) }
    var followRequest by remember { mutableIntStateOf(0) }
    var plain by remember(target) { mutableStateOf(false) }
    // Keep the active range in a state read only during drawing and scroll effects, never in composition.
    val activeRangeState = remember(playback, sections, note.info.id) { mutableStateOf<IntRange?>(null) }
    var listeningHere by remember(playback, sections, note.info.id) { mutableStateOf(false) }
    LaunchedEffect(playback, sections, note.info.id) {
      if (playback == null || !sections.hasTimings) {
        listeningHere = false
        activeRangeState.value = null
        return@LaunchedEffect
      }
      playback.collect { p ->
        val live = sections.isListening(note.info.id, p)
        if (listeningHere != live) {
          listeningHere = live
          if (!live) following = target?.pending != true
        }
        val next = if (live) sections.activeRange(note.info.id, p) else null
        if (activeRangeState.value != next) activeRangeState.value = next
      }
    }
    val sheetHost = LocalTranscriptSheetHost.current
    DisposableEffect(sheetHost, recording.id, sections, listeningHere) {
      if (sheetHost != null) {
        sheetHost.setListeningParts(recording.id, if (listeningHere) sections.listeningPartIds else null)
      }
      onDispose {
        sheetHost?.setListeningParts(recording.id, null)
        sheetHost?.setFollowAction(recording.id, null)
      }
    }
    val showFollowButton = listeningHere && !following && !plain
    DisposableEffect(sheetHost, recording.id, showFollowButton) {
      if (sheetHost != null) {
        sheetHost.setFollowAction(recording.id, if (showFollowButton) ({
          target?.pending = false
          following = true
          followRequest++
        }) else null)
      }
      onDispose { sheetHost?.setFollowAction(recording.id, null) }
    }
    LaunchedEffect(sheetHost) {
      if (sheetHost == null) return@LaunchedEffect
      snapshotFlow { sheetHost.manualScroll }.drop(1).collect {
        if (listeningHere && !plain) following = false
      }
    }
    LaunchedEffect(sections, following, followRequest, plain) {
      if (!following || plain) return@LaunchedEffect
      snapshotFlow { activeRangeState.value }.collect { active ->
        if (active != null) {
          val dest = sections.pages.indexOfFirst { active.first in it }
          if (dest >= 0 && dest != section) section = dest
        }
      }
    }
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
      FluidButton(stringResource(R.string.qlottocs_listen_from, elapsedLabel(note.heardTime(recording, from))), {
        if (target?.current() == true) {
          target.pending = false
          following = true
          play(from)
        }
      }, style = FluidButtonStyle.Tinted, fillWidth = true, grip = FluidPressGrip.YieldsToScroll, modifier = Modifier.testTag("qvoice:listen-here"))
    }
    if (sheetHost == null && showFollowButton) {
      FluidButton(
        text = stringResource(R.string.qlottodn_follow_voice),
        onClick = {
          target?.pending = false
          following = true
          followRequest++
        },
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        grip = FluidPressGrip.YieldsToScroll,
        modifier = Modifier.testTag("qvoice:follow-voice"),
      )
    }
    if (sections.pages.size > 1) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.qn_transcript_section, page + 1, sections.pages.size), Modifier.weight(1f))
        FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_transcript_previous),
          { target?.pending = false; following = false; plain = false; section = page - 1 }, enabled = page > 0)
        FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_transcript_next),
          { target?.pending = false; following = false; plain = false; section = page + 1 }, enabled = page < sections.pages.lastIndex)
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
      val minute = remember(note, recording, sections, page) {
        sections.earliestTimeMs(note, recording, sections.plain(page))?.let(::elapsedLabel)
      }
      SpokenSection(
        noteId = note.info.id,
        text = version.text,
        section = page,
        index = sections,
        target = target,
        plain = plain,
        onPlainChange = { plain = it },
        minute = minute,
        activeRange = { activeRangeState.value },
        following = following,
        followRequest = followRequest,
        onManualScroll = { if (listeningHere && !plain) following = false },
        current = ::stillCurrent,
      ) {
        if (requested == null && hits.isEmpty()) {
          target?.pending = false
          following = true
          requested = it
        }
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
  target: VoiceSearchTarget?, plain: Boolean, onPlainChange: (Boolean) -> Unit,
  minute: String?, activeRange: () -> IntRange?, following: Boolean, followRequest: Int,
  onManualScroll: () -> Unit, current: () -> Boolean, choose: (Int) -> Unit,
) {
  val page = index.pages[section]
  val ranges = remember(index, page) { index.ranges(page) }
  val tap by rememberUpdatedState(choose)
  var list by remember(target) { mutableStateOf(false) }
  if (plain) {
    SelectTranscript(noteId, text.substring(index.plain(section)), minute, current) { onPlainChange(false) }
    return
  }
  if (ranges.isNotEmpty()) {
    if (!list) Text(stringResource(R.string.qn_transcript_hear), style = MaterialTheme.typography.bodySmall)
    FluidButton(stringResource(if (list) R.string.qn_transcript_words else R.string.qn_transcript_points),
      { list = !list }, style = FluidButtonStyle.Plain, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  }
  val host = LocalTranscriptSheetHost.current
  if (list) {
    val requesters = remember(ranges) { List(ranges.size) { BringIntoViewRequester() } }
    val activePoint by remember(ranges) {
      derivedStateOf {
        val active = activeRange() ?: return@derivedStateOf -1
        ranges.indexOfFirst { active.first <= it.last && active.last >= it.first }
      }
    }
    LaunchedEffect(following, followRequest, activePoint, requesters) {
      if (!following || activePoint !in requesters.indices) return@LaunchedEffect
      val targetRequester = requesters[activePoint]
      if (host != null) host.runProgrammatic { targetRequester.bringIntoView() }
      else targetRequester.bringIntoView()
    }
    FluidListGroup(if (host == null) Modifier.detectVerticalScroll(onManualScroll) else Modifier) {
      ranges.forEachIndexed { order, range ->
        FluidListRow(
          title = text.substring(range), titleMaxLines = 2,
          subtitle = stringResource(R.string.qn_transcript_point, order + 1),
          leading = { Icon(FluidIcons.PlayArrow, stringResource(R.string.qn_listen_here)) },
          selected = order == activePoint,
          modifier = Modifier.bringIntoViewRequester(requesters[order]),
          onClick = { tap(range.first) },
        )
      }
    }
  } else {
    val ink = MaterialTheme.colorScheme.primary
    val activeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f)
    val highlighted = remember(index, page, ink) {
      val underline = TextLinkStyles(SpanStyle(color = ink, textDecoration = TextDecoration.Underline))
      AnnotatedString.Builder(text.substring(page)).apply {
        for (range in ranges) {
          val action = LinkAnnotation.Clickable("anchor.${range.first}", underline) { tap(range.first) }
          addLink(action, range.first - page.first, range.last + 1 - page.first)
        }
      }.toAnnotatedString()
    }
    val activeRequester = remember(page) { BringIntoViewRequester() }
    var textLayout by remember(page, index) { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(following, followRequest, page, index) {
      if (!following) return@LaunchedEffect
      snapshotFlow { activeRange() to textLayout }.collect { (active, layout) ->
        if (active == null || layout == null) return@collect
        if (active.last < page.first || active.first > page.last) return@collect
        val start = maxOf(0, active.first - page.first)
        val end = minOf(layout.layoutInput.text.length, active.last + 1 - page.first)
        if (start >= end) return@collect
        val box = layout.getPathForRange(start, end).getBounds()
          .let { if (it.isEmpty) layout.getBoundingBox(start) else it }
        val lineHeight = (box.bottom - box.top).coerceAtLeast(1f)
        val padded = Rect(
          left = box.left,
          top = (box.top - lineHeight).coerceAtLeast(0f),
          right = box.right,
          bottom = (box.bottom + lineHeight).coerceAtMost(layout.size.height.toFloat()),
        )
        if (host != null) host.runProgrammatic { activeRequester.bringIntoView(padded) }
        else activeRequester.bringIntoView(padded)
      }
    }
    val liveModifier = Modifier
      .bringIntoViewRequester(activeRequester)
      .then(if (host == null) Modifier.detectVerticalScroll(onManualScroll) else Modifier)
      .semantics {
        val active = activeRange()
        this[ActiveSpokenRange] = if (active != null && active.last >= page.first && active.first <= page.last) {
          maxOf(0, active.first - page.first)..minOf(page.last - page.first, active.last - page.first)
        } else null
      }
      .drawBehind {
        val active = activeRange() ?: return@drawBehind
        val layout = textLayout ?: return@drawBehind
        if (active.last < page.first || active.first > page.last) return@drawBehind
        val start = maxOf(0, active.first - page.first)
        val end = minOf(layout.layoutInput.text.length, active.last + 1 - page.first)
        if (start >= end) return@drawBehind
        drawPath(layout.getPathForRange(start, end), activeColor)
      }
    if (ranges.isNotEmpty()) FluidButton(stringResource(R.string.qn_transcript_select), { onPlainChange(true) },
      style = FluidButtonStyle.Plain, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
    SensitiveSelectionContainer(sensitive = true, noteId = noteId) {
      VoiceResultText(highlighted, MaterialTheme.typography.bodyLarge, target, page.first,
        modifier = liveModifier, onLayout = { textLayout = it })
    }
  }
}

private fun Modifier.detectVerticalScroll(onScroll: () -> Unit): Modifier = pointerInput(onScroll) {
  val slop = viewConfiguration.touchSlop
  awaitPointerEventScope {
    var downY = Float.NaN
    var triggered = false
    while (true) {
      val event = awaitPointerEvent(PointerEventPass.Initial)
      when (event.type) {
        PointerEventType.Scroll -> onScroll()
        PointerEventType.Press -> {
          downY = event.changes.firstOrNull()?.position?.y ?: Float.NaN
          triggered = false
        }
        PointerEventType.Move -> {
          val y = event.changes.firstOrNull()?.position?.y ?: Float.NaN
          if (!triggered && !downY.isNaN() && !y.isNaN() && kotlin.math.abs(y - downY) > slop) {
            triggered = true
            onScroll()
          }
        }
        PointerEventType.Release -> {
          downY = Float.NaN
          triggered = false
        }
        else -> Unit
      }
    }
  }
}

/** Display everything that will be copied, including consecutive groups of
 * links. The user's ordinary selection never competes with playback here. */
@Composable
private fun SelectTranscript(
  noteId: String, text: String, minute: String?, current: () -> Boolean, back: () -> Unit,
) {
  val copy = noteTextCopy(noteId, sensitive = true)
  var result by remember(text) { mutableIntStateOf(0) }
  FluidButton(stringResource(R.string.qn_transcript_return), back, style = FluidButtonStyle.Plain,
    fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  SensitiveSelectionContainer(sensitive = true, noteId = noteId) { Text(text, style = MaterialTheme.typography.bodyLarge) }
  FluidButton(stringResource(R.string.qn_transcript_copy), {
    val copied = current() && copy(text)
    result = if (copied) R.string.qn_transcript_copied else R.string.qn_clipboard_failed
  }, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
  if (minute != null && text.isNotBlank()) {
    FluidButton(
      text = stringResource(R.string.qlottodn_copy_with_time),
      onClick = {
        val copied = current() && copy("[$minute] ${text.trim()}")
        result = if (copied) R.string.qlottodn_copied_with_time else R.string.qn_clipboard_failed
      },
      style = FluidButtonStyle.Tinted,
      fillWidth = true,
      grip = FluidPressGrip.YieldsToScroll,
      modifier = Modifier.testTag("qvoice:copy-timed"),
    )
  }
  if (result != 0) Text(stringResource(result), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}
