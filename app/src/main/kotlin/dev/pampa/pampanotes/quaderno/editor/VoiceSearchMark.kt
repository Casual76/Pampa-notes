package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.fluidRowPressable
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.antigravity.fluidengine.ui.theme.FluidToneTile
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.search.SearchText

/** One verified library request. Offsets are absolute, half-open UTF-16 indices in one source.
 * Identity matters: a second tap on the same hit is a new request. Never saved in a Bundle. */
internal class VoiceSearchMark(
  val recordingId: String, val versionId: String?, val bookmarkId: String?, val start: Int, val end: Int,
)

internal fun VoiceSearchMark.textIn(note: NotebookDocument, original: String? = null): String? {
  if (note.info.locked || note.info.trashedAt != null) return null
  val recording = note.recordings.firstOrNull { it.id == recordingId } ?: return null
  val text = when {
    versionId != null -> {
      if (bookmarkId != null || recording.currentVersion != versionId) return null
      recording.versions.firstOrNull { it.id == versionId }?.text ?: return null
    }
    bookmarkId != null -> recording.bookmarks.firstOrNull { it.id == bookmarkId }?.label ?: return null
    else -> recording.title
  }
  if (original != null) return text.takeIf { it == original }
  if (start < 0 || end <= start || end > text.length || (versionId == null && text.isBlank())) return null
  return text.takeIf { SearchText.isGraphemeBoundary(text, start) && SearchText.isGraphemeBoundary(text, end) }
}

/** Only VoiceEditing owns the binding. A rename can preserve both ID and length. Keep the
 * first text reference across configuration changes, never in the request or saved state. */
internal class VoiceSearchTarget(val mark: VoiceSearchMark, private val owner: VoiceEditing) {
  var pending by mutableStateOf(true)
  private var source: String? = null
  private var session by mutableStateOf<NotebookSession?>(null)

  @Composable
  fun validated(note: NotebookDocument, active: NotebookSession, visible: Boolean): VoiceSearchTarget? {
    val state by active.state.collectAsStateWithLifecycle()
    val live = state.document
    val text = if (visible && note.info.id == live.info.id) mark.textIn(note, source) else null
    if (text == null || (session != null && session !== active) || (note !== live && mark.textIn(live, text) == null)) {
      SideEffect {
        if (owner.searchTarget === this) {
          owner.searchMark = null
          owner.expandedTranscriptId = null
        }
      }
      return null
    }
    SideEffect {
      session = active
      source = text
    }
    return this
  }

  // Check again after asynchronous pagination and layout, including revocation before disposal.
  fun current(): Boolean {
    val live = session?.state?.value?.document ?: return false
    return owner.searchTarget === this && mark.textIn(live, source) != null
  }

  fun observeInput() = Modifier.onPreviewKeyEvent {
    if (it.type == KeyEventType.KeyDown) pending = false
    false
  }.pointerInput(this) {
    awaitPointerEventScope {
      while (pending) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        if (event.type == PointerEventType.Press || event.type == PointerEventType.Scroll) pending = false
      }
    }
  }
}

/** Add only a background. In particular keep the original link ranges, actions and underline. */
@Composable
internal fun VoiceResultText(
  text: AnnotatedString, style: TextStyle, target: VoiceSearchTarget?, base: Int = 0,
  modifier: Modifier = Modifier, onLayout: ((androidx.compose.ui.text.TextLayoutResult) -> Unit)? = null,
) {
  val mark = target?.mark
  if (mark == null || mark.end <= base || mark.start >= base + text.length) {
    Text(text, style = style, modifier = modifier, onTextLayout = { onLayout?.invoke(it) })
    return
  }
  val color = MaterialTheme.colorScheme.primary.copy(alpha = .22f)
  val highlighted = remember(text, mark, base, color) {
    AnnotatedString.Builder(text).apply {
      addStyle(SpanStyle(background = color), maxOf(0, mark.start - base), minOf(text.length, mark.end - base))
    }.toAnnotatedString()
  }
  val requester = remember { BringIntoViewRequester() }
  val host = LocalTranscriptSheetHost.current
  var line by remember(mark, base) { mutableStateOf<Rect?>(null) }
  Text(highlighted, style = style, modifier = modifier.bringIntoViewRequester(requester), onTextLayout = {
    onLayout?.invoke(it)
    if (target.pending && mark.start >= base) {
      val first = mark.start - base
      val end = minOf(text.length, mark.end - base)
      val span = it.getPathForRange(first, end).getBounds()
      line = if (span.isEmpty) it.getBoundingBox(first) else span
    }
  })
  val rect = line ?: return
  LaunchedEffect(target) {
    if (target.pending && target.current()) {
      target.pending = false
      if (host != null) host.runProgrammatic { requester.bringIntoView(rect) }
      else requester.bringIntoView(rect)
    }
  }
}

/** FluidListRow doesn't expose the headline layout. The selected row uses the same Material
 * ListItem and Fluid press/leading components so even a multi-screen label can reveal its word. */
@Composable
internal fun VoiceResultRow(
  target: VoiceSearchTarget?, title: String, subtitle: String, leading: @Composable () -> Unit,
  badge: (@Composable () -> Unit)? = null, onClick: (() -> Unit)?,
) {
  if (target == null) {
    FluidListRow(title = title, subtitle = subtitle, leading = leading, badge = badge, disclosure = false, onClick = onClick)
    return
  }
  ListItem(
    modifier = Modifier.fluidRowPressable(onClick = onClick, role = if (onClick == null) null else Role.Button),
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    leadingContent = { FluidToneTile(FluidTone.Neutral, content = leading) },
    headlineContent = {
      VoiceResultText(AnnotatedString(title), MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), target)
    },
    supportingContent = { Text(subtitle) },
    trailingContent = badge,
  )
}
