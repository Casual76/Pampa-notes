package dev.pampa.pampanotes.quaderno.editor

import android.icu.text.BreakIterator
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PASSAGE_SIZE = 768
private const val QUERY_LIMIT = 128
private const val MAX_PASSAGE = 1024
private const val DRAFT_LIMIT = 2048
private const val NAME_LIMIT = 256

/** The worker locates the neighbouring graphemes too. Typing never walks the full transcript. */
internal class TranscriptPassage(
  val number: Int,
  val start: Int,
  val end: Int,
  val selection: TextRange,
  private val left: Int,
  private val right: Int,
) {
  fun change(text: String, draft: String): TranscriptChange? {
    val context = text.substring(left, right)
    val local = transcriptChange(context, start - left, end - left, draft) ?: return null
    return TranscriptChange(left + local.start, left + local.end, local.replacement)
  }
}

internal data class TranscriptChange(val start: Int, val end: Int, val replacement: String)

internal class Characters(private val text: String) {
  private val iterator by lazy(LazyThreadSafetyMode.NONE) {
    BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(this@Characters.text) }
  }

  fun boundary(at: Int): Boolean {
    if (at == 0 || at == text.length) return true
    val before = text[at - 1]
    val next = text[at]
    if (before.isLineBreak() || next.isLineBreak()) return before != '\r' || next != '\n'
    if (before.code < 128 && next.code < 128) return true
    // Android 8's ICU predates several emoji bases, skin tones and ZWJ sequences.
    if (next.isLowSurrogate() || before == '\u200D' || next == '\u200D') return false
    val point = text.codePointAt(at)
    return point !in 0x1F3FB..0x1F3FF && point !in 0xE0020..0xE007F && iterator.isBoundary(at)
  }

  fun floor(at: Int): Int {
    var i = at
    while (!boundary(i)) i = iterator.preceding(i)
    return i
  }

  fun ceiling(at: Int): Int {
    var i = at
    while (!boundary(i)) i = iterator.following(i)
    return i
  }
}

private fun Char.isLineBreak() = this == '\n' || this == '\r' || this == '\u2028' || this == '\u2029'

private fun String.safeText(multiline: Boolean): Boolean {
  var visible = false
  var i = 0
  while (i < length) {
    val cp = codePointAt(i)
    if (cp in 0xD800..0xDFFF || cp in 0x202A..0x202E || cp in 0x2066..0x2069) return false
    if (Character.isISOControl(cp) || this[i].isLineBreak()) {
      if (!multiline || !(this[i].isLineBreak() || this[i] == '\t')) return false
    } else if (!this[i].isWhitespace() && cp !in 0x1F3FB..0x1F3FF) {
      when (Character.getType(cp).toByte()) {
        Character.FORMAT, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> Unit
        else -> visible = true
      }
    }
    i += Character.charCount(cp)
  }
  return visible
}

/** Store only offsets. A match crossing a soft wrap belongs to the preceding passage. */
internal fun transcriptPassages(
  text: String,
  query: String = "",
  checkCancelled: () -> Unit = {},
): List<TranscriptPassage> = buildList {
  val boundaries = Characters(text)
  val needle = query.trim()
  var number = 0
  var start = 0
  while (start < text.length) {
    checkCancelled()
    if (text[start].isLineBreak()) {
      start++
      continue
    }
    var end = start
    var wordBreak = start
    while (end < text.length && end - start < PASSAGE_SIZE && !text[end].isLineBreak()) {
      if (text[end].isWhitespace()) wordBreak = end + 1
      end++
    }
    if (end < text.length && !text[end].isLineBreak() && wordBreak - start >= PASSAGE_SIZE / 2) {
      end = wordBreak
    }
    end = boundaries.floor(end)
    if (end <= start) {
      // A single oversized grapheme cannot safely be offered as multiple editable fields.
      start = boundaries.ceiling(start + 1)
      continue
    }
    if ((start until end).any { !text[it].isWhitespace() }) {
      number++
      val hit = if (needle.isEmpty()) start else (start until end).firstOrNull {
        text.regionMatches(it, needle, 0, needle.length, ignoreCase = true)
      }
      if (hit != null) {
        val first = boundaries.floor(hit)
        val last = boundaries.ceiling(hit + needle.length)
        val stop = maxOf(end, last)
        val left = if (start == 0) 0 else boundaries.floor(start - 1)
        val right = if (stop == text.length) stop else boundaries.ceiling(stop + 1)
        if (stop - start <= MAX_PASSAGE && right - left <= 3 * MAX_PASSAGE) {
          add(TranscriptPassage(number, start, stop, TextRange(first - start, last - start), left, right))
        }
      }
    }
    start = end
  }
}

/** Trim equal UTF-16 runs only at boundaries shared by the old and new graphemes. Include the
 * neighbours in the check so a pasted accent, joiner or line break cannot absorb text outside. */
internal fun transcriptChange(text: String, start: Int, end: Int, draft: String): TranscriptChange? {
  if (start !in 0 until end || end > text.length || end - start > DRAFT_LIMIT ||
    draft.length > DRAFT_LIMIT || !draft.safeText(multiline = true)) return null
  val old = text.substring(start, end)
  if (old == draft || !old.safeText(multiline = true)) return null
  val source = Characters(text)
  if (!source.boundary(start) || !source.boundary(end)) return null
  val edited = Characters(text.replaceRange(start, end, draft))
  val newEnd = start + draft.length
  if (!edited.boundary(start) || !edited.boundary(newEnd)) return null

  val left = old.commonPrefixWith(draft).length
  val right = old.commonSuffixWith(draft).length
  // The result of deleting either occurrence in "no no" is identical. In
  // overlapping matches retain only the unambiguous edges. No speaker or
  // timestamp should be attributed to an arbitrarily chosen occurrence.
  val ambiguous = (left + right - minOf(old.length, draft.length)).coerceAtLeast(0)
  var prefix = left - ambiguous
  while (!source.boundary(start + prefix) || !edited.boundary(start + prefix)) prefix--
  var suffix = right - ambiguous
  while (!source.boundary(end - suffix) || !edited.boundary(newEnd - suffix)) suffix--
  return TranscriptChange(start + prefix, end - suffix, draft.substring(prefix, draft.length - suffix))
}

internal class Draft(
  val original: String, val passage: TranscriptPassage? = null, val occurrences: Int = 0,
  val partId: String? = null, val partNumber: Int? = null,
) {
  var value by mutableStateOf(TextFieldValue(original, passage?.selection ?: TextRange(0, original.length)))
  var tooLong by mutableStateOf(false)
  var submitted by mutableStateOf(false)
  val dirty get() = value.text != original
}

/** Kept by the editor's ViewModel, never by the saved-state registry. */
internal class TranscriptDraftState {
  var speakers by mutableStateOf(false)
  var query by mutableStateOf("")
  var editing by mutableStateOf<Draft?>(null)
  var discard by mutableStateOf(false)
}

/** Outside taps and sheet drags arrive through the host's monotonically increasing request. */
@Composable
internal fun TranscriptEditPanel(
  version: RecordingVersion,
  busy: Boolean,
  back: () -> Unit,
  replace: (Int, Int, String) -> Unit,
  rename: (partId: String, old: String, new: String) -> Unit,
  closeRequest: Int = 0,
  refused: Boolean = false,
  memory: TranscriptDraftState = remember(version.id) { TranscriptDraftState() },
  partIds: List<String> = emptyList(),
) = key(version.id) {
  var speakers by memory::speakers
  var query by memory::query
  val list = remember { LazyListState() }
  val term = query
  var results by remember(term) { mutableStateOf<List<TranscriptPassage>?>(null) }
  LaunchedEffect(term) {
    results = withContext(Dispatchers.Default) { transcriptPassages(version.text, term) { ensureActive() } }
  }
  var editing by memory::editing
  var discard by memory::discard
  val draft = editing
  val leave = {
    if (!busy) when {
      discard -> discard = false
      editing?.dirty == true -> discard = true
      editing != null -> editing = null
      speakers -> speakers = false
      else -> back()
    }
  }
  FluidBackHandler(onBack = leave)
  var handled by remember { mutableIntStateOf(closeRequest) }
  LaunchedEffect(closeRequest) {
    if (handled != closeRequest) {
      handled = closeRequest
      leave()
    }
  }
  val focus = remember(draft, discard, speakers) { FocusRequester() }
  LaunchedEffect(focus) { focus.requestFocus() }
  val title = stringResource(when {
    discard -> R.string.qn_transcript_discard_title
    speakers -> R.string.qn_transcript_rename
    else -> R.string.qn_transcript_edit
  })
  val sheet = Modifier.dismissPageSheetOnEscape(leave).semantics { paneTitle = title }
  val backButton: @Composable () -> Unit = {
    FluidButton(stringResource(R.string.qn_transcript_back), leave, style = FluidButtonStyle.Plain,
      enabled = !busy, fillWidth = true)
  }
  when {
    discard -> FluidSheetScaffold(title, sheet) {
      FluidButton(stringResource(R.string.qn_transcript_keep), leave, Modifier.focusRequester(focus),
        fillWidth = true, enabled = !busy)
      FluidButton(stringResource(R.string.qn_transcript_discard), {
        discard = false
        editing = null
      }, style = FluidButtonStyle.Destructive, fillWidth = true, enabled = !busy)
    }
    draft != null -> FluidSheetScaffold(title, sheet) {
      DraftEditor(version.text, draft, busy, refused, focus, replace, rename)
      backButton()
    }
    else -> FluidSheetScaffold(title, sheet, scrollable = false, actions = { backButton() }) {
      val modifier = Modifier.fillMaxWidth().focusRequester(focus).focusable()
      if (speakers) {
        SpeakerRows(version, modifier, busy, partIds) { editing = it }
      } else {
        PassageRows(version, modifier, list, results, query, { query = it }, busy, { speakers = true }) { editing = it }
      }
    }
  }
}

@Composable
private fun PassageRows(
  version: RecordingVersion,
  modifier: Modifier,
  list: LazyListState,
  results: List<TranscriptPassage>?,
  query: String,
  search: (String) -> Unit,
  busy: Boolean,
  showSpeakers: () -> Unit,
  pick: (Draft) -> Unit,
) {
  val scope = rememberCoroutineScope()
  LazyColumn(modifier.onKeyEvent {
    if (it.type != KeyEventType.KeyDown) return@onKeyEvent false
    val layout = list.layoutInfo
    val height = layout.viewportSize.height.toFloat()
    when (it.key) {
      Key.MoveHome -> scope.launch { list.scrollToItem(0) }
      Key.MoveEnd -> scope.launch { list.scrollToItem((layout.totalItemsCount - 1).coerceAtLeast(0)) }
      Key.PageUp -> scope.launch { list.scrollBy(-height) }
      Key.PageDown -> scope.launch { list.scrollBy(height) }
      else -> return@onKeyEvent false
    }
    true
  }, state = list) {
    item {
      FluidSearchField(query, { if (!busy && it.length <= QUERY_LIMIT) search(it) },
        modifier = Modifier.fillMaxWidth().padding(bottom = FluidMetrics.GlassSpacing),
        autoFocus = false, placeholder = stringResource(R.string.qn_transcript_search))
    }
    if (query.isBlank() && version.voices.isNotEmpty()) item {
      FluidButton(stringResource(R.string.qn_transcript_rename), showSpeakers,
        Modifier.padding(bottom = FluidMetrics.GlassSpacing), fillWidth = true,
        enabled = !busy, style = FluidButtonStyle.Tinted, grip = FluidPressGrip.YieldsToScroll)
    }
    if (results.isNullOrEmpty()) item {
      Text(stringResource(when {
        results == null -> R.string.qn_working
        query.isBlank() -> R.string.qn_transcript_empty
        else -> R.string.qn_transcript_no_match
      }), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    } else fluidGroupedItems(results, key = { it.start }, animateItems = false) { passage ->
      val original = remember(passage) { version.text.substring(passage.start, passage.end) }
      // maxLines clips visually only. Bound the text TalkBack receives as well.
      val preview = remember(passage) {
        val characters = Characters(original)
        val hit = passage.selection.start
        val from = if (hit < 24) 0 else characters.floor(hit - 12)
        val to = characters.floor(minOf(original.length, from + 96))
        buildString {
          if (from != 0) append('…')
          append(original, from, to)
          if (to != original.length) append('…')
        }
      }
      FluidListRow(title = preview, titleMaxLines = 3,
        subtitle = stringResource(R.string.qn_transcript_passage, passage.number),
        onClick = if (busy) null else ({ pick(Draft(original, passage)) }))
    }
  }
}

private class Speaker(val id: String, val name: String, val position: Int?, val count: Int)

@Composable
private fun SpeakerRows(
  version: RecordingVersion, modifier: Modifier, busy: Boolean, partIds: List<String>, pick: (Draft) -> Unit,
) {
  var speakers by remember { mutableStateOf<List<Speaker>?>(null) }
  LaunchedEffect(partIds) {
    speakers = withContext(Dispatchers.Default) {
      val counts = version.voices.groupingBy { ensureActive(); it.partId to it.label }.eachCount()
      val order = partIds.ifEmpty { counts.keys.map { it.first }.distinct() }.withIndex().associate { it.value to it.index }
      counts.map { (identity, count) ->
        val (part, name) = identity
        val position = if (order.size > 1) order.getValue(part) + 1 else null
        Speaker(part, name, position, count)
      }
    }
  }
  LazyColumn(modifier) {
    if (speakers == null) item { Text(stringResource(R.string.qn_working)) }
    fluidGroupedItems(speakers.orEmpty(), animateItems = false) { speaker ->
      val part = speaker.position?.let { stringResource(R.string.qn_speaker_part, it) + " · " }.orEmpty()
      FluidListRow(speaker.name, part + pluralStringResource(R.plurals.qn_transcript_occurrences,
        speaker.count, speaker.count),
        onClick = if (busy) null else ({ pick(Draft(speaker.name, occurrences = speaker.count,
          partId = speaker.id, partNumber = speaker.position)) }))
    }
  }
}

@Composable
private fun DraftEditor(
  text: String,
  draft: Draft,
  busy: Boolean,
  refused: Boolean,
  focus: FocusRequester,
  replace: (Int, Int, String) -> Unit,
  rename: (String, String, String) -> Unit,
) {
  val passage = draft.passage
  val value = draft.value.text
  val limit = if (passage == null) NAME_LIMIT else DRAFT_LIMIT
  val name = value.trim().takeIf {
    passage == null && draft.dirty && it != draft.original && value.safeText(multiline = false)
  }
  val change = remember(value) {
    passage?.change(text, value)
  }
  val problem = when {
    draft.tooLong -> pluralStringResource(R.plurals.qn_transcript_limit, limit, limit)
    !draft.dirty -> null
    passage != null && change == null -> stringResource(R.string.qn_transcript_invalid)
    passage == null && name == null && value.trim() != draft.original ->
      stringResource(R.string.qn_transcript_invalid_name)
    else -> null
  }
  if (passage == null) {
    draft.partNumber?.let { Text(stringResource(R.string.qn_speaker_part, it), style = MaterialTheme.typography.titleSmall) }
    Text(stringResource(R.string.qn_transcript_exact, draft.original, draft.occurrences),
      style = MaterialTheme.typography.bodyMedium)
  }
  FluidTextField(
    value = draft.value,
    onValueChange = {
      if (!busy) {
        draft.tooLong = it.text.length > limit
        if (!draft.tooLong) {
          if (draft.value.text != it.text) draft.submitted = false
          draft.value = it
        }
      }
    },
    modifier = Modifier.focusRequester(focus).semantics {
      if (problem != null) {
        error(problem)
        liveRegion = LiveRegionMode.Polite
      }
    },
    label = if (passage == null) stringResource(R.string.qn_transcript_name)
      else stringResource(R.string.qn_transcript_passage, passage.number),
    singleLine = passage == null, minLines = if (passage == null) 1 else 3,
    maxLines = if (passage == null) 1 else 6,
    readOnly = busy, isError = problem != null, supportingText = problem,
  )
  if (refused && draft.submitted && !busy) {
    Text(stringResource(R.string.qn_transcript_refused), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
      style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
  }
  Text(stringResource(R.string.qn_transcript_history), style = MaterialTheme.typography.bodySmall)
  FluidButton(stringResource(R.string.qn_transcript_save), {
    if (!busy && draft.value.composition == null && draft.value.text == value && !draft.tooLong) {
      draft.submitted = true
      if (change != null) replace(change.start, change.end, change.replacement)
      else if (name != null) rename(requireNotNull(draft.partId), draft.original, name)
    }
  }, enabled = !busy && draft.value.composition == null && problem == null && (name != null || change != null),
    loading = busy, fillWidth = true)
}
