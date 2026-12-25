package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.runtime.saveable.listSaver
import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.text.FlowedText
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextCaret
import dev.pampa.pampanotes.core.quaderno.text.TextStretch
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.text.textEnd
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Page IDs and selection endpoints only. A second key can arrive before recomposition. */
internal class PageCursor(
  private var id: String = "",
  private var offsets: IntArray = intArrayOf(-1, -1),
  private var restoreFocus: Boolean = false,
) {
  var focused = false
  val page: String get() = id
  fun ends() = offsets[0] to offsets[1]
  // By the page where the words have gone. The page can be used again for others: the words themselves, as a number,
  // tell whether these are the ones.
  private val splits = linkedMapOf<String, IntArray>()

  fun rememberSplit(pageId: String, start: Int, end: Int, words: Int) {
    splits.remove(pageId)
    splits[pageId] = intArrayOf(start, end, words)
    if (splits.size > MAX_SPLITS) splits.remove(splits.keys.first())
  }

  /** The page is drawn again by another view, after a rotation: [typing], whoever was typing goes on. */
  fun comeBack(typing: Boolean) {
    if (focused || typing) restoreFocus = true
    focused = false
  }

  fun redoSplit(sheet: NotebookSheet) {
    val split = splits[sheet.page.id]?.takeIf { it[2] == sheet.page.text.value.hashCode() } ?: return
    if (split[0] in 0..sheet.editor.length() && split[1] in 0..sheet.editor.length()) sheet.editor.setSelection(split[0], split[1])
  }

  /** ArrowKeyMovementMethod can move a zero caret to the end on focus gain.
   * AndroidView can also lose focus while a restored composition replaces its predecessor. */
  fun resumeTyping(sheet: NotebookSheet, saved: IntArray?) {
    if (!restoreFocus) return
    restoreFocus = false
    val editor = sheet.editor
    val target = id
    if (saved == null || saved.any { it !in 0..editor.length() } || sheet.readingOnly ||
      sheet.tools.selected != EditorTool.TEXT) return
    editor.setSelection(saved[0], saved[1])
    sheet.post {
      if (sheet.isAttachedToWindow && sheet.isShown && sheet.hasWindowFocus() &&
        sheet.page.id == target && sheet.pageCursor === this && !sheet.readingOnly &&
        sheet.tools.selected == EditorTool.TEXT &&
        sheet.rootView.findFocus() == null && editor.selectionStart == saved[0] &&
        editor.selectionEnd == saved[1] && editor.focusForTyping(false)
      ) editor.setSelection(saved[0], saved[1])
    }
  }

  fun forPage(page: String): IntArray {
    if (page != id) {
      restoreFocus = false
      id = page
      offsets = intArrayOf(0, 0)
    }
    return offsets
  }

  companion object {
    // A session keeps at most 64 commands. Stale entries contain no text.
    private const val MAX_SPLITS = 64
    val saver = listSaver<PageCursor, Any>(
      save = { state ->
        buildList {
          add(state.id)
          add(state.offsets[0])
          add(state.offsets[1])
          add(state.focused)
          for ((pageId, range) in state.splits) {
            add(pageId)
            range.forEach(::add)
          }
        }
      },
      restore = { data ->
        PageCursor(data[0] as String, intArrayOf(data[1] as Int, data[2] as Int), data[3] as Boolean).also {
          for (i in 4 until data.size step 4) it.rememberSplit(data[i] as String, data[i + 1] as Int, data[i + 2] as Int, data[i + 3] as Int)
        }
      },
    )
  }
}

/** Update both the Android editor and its reading point before the next input event. */
internal fun NotebookSheet.displayState(state: EditingState, reading: ReadingPositions?) {
  if (page.id != state.page.id && reading != null) {
    lastViewPageId = state.page.id
    lastView = reading.view(state.document.info.id, lastViewPageId)
  }
  missingMedia = state.document.missingMedia
  bind(state.document.pages, state.index, tools, dark, state.document.paginated, horizontalPaging)
}

/** The sheet has just become longer: its end is where one goes on writing. */
internal fun NotebookSheet.showBottom(session: NotebookSession, reading: ReadingPositions?) {
  if (noteId != session.noteId) return
  displayState(session.state.value, reading)
  scroll.stop()
  // Before the next layout the view still ends where the sheet did.
  transform?.withSheetHeight(page.height.toDouble())?.let { display(it.panBy(0.0, -it.sheetHeight * it.scale)) }
}

internal const val MORE_PAPER = 480f

internal fun NotebookSheet.selectPage(session: NotebookSession, reading: ReadingPositions?, index: Int) {
  val target = pages.getOrNull(index)?.id ?: return
  val pagesNow = session.state.value.document.pages
  val current = if (pagesNow.getOrNull(index)?.id == target) index else pagesNow.indexOfFirst { it.id == target }
  if (current < 0 || noteId != session.noteId) return
  session.showPage(current)
  displayPageChange(session, reading)
}

internal fun NotebookSheet?.displayPageChange(session: NotebookSession, reading: ReadingPositions?) {
  val state = session.state.value
  if (this != null && noteId == session.noteId && page.id != state.page.id) displayState(state, reading)
}

/** The old connection belongs to the head. Only a selection wholly in the tail may replace text there. */
internal fun NotebookSheet?.continueWriting(
  session: NotebookSession, reading: ReadingPositions?, pageId: String, at: Int,
) {
  val before = session.state.value.page
  if (before.id != pageId) return
  val field = this?.takeIf { noteId == session.noteId && page.id == before.id }?.editor
  val start = field?.selectionStart ?: -1
  val end = field?.selectionEnd ?: -1
  session.continueText(at)
  val after = session.state.value
  if (after.page.id == before.id || field == null) return
  displayState(after, reading)
  if (page.id != after.page.id) return
  val accepted = at..(at + field.length())
  if (start in accepted && end in accepted) {
    field.setSelection(start - at, end - at)
    pageCursor?.rememberSplit(after.page.id, field.selectionStart, field.selectionEnd, after.page.text.value.hashCode())
  }
}

/** A text which takes several pages is laid out aside: the screen goes on in the meantime. */
private const val LONG_TEXT = 8_000

/**
 * D78 · What was written on these pages goes on where it has room, and who writes goes with their words. False when
 * everything was in its place. A long text is laid out aside, and [refused] is told if in the end nothing could move.
 */
internal fun NotebookSheet.flowText(
  session: NotebookSession, reading: ReadingPositions?, written: Set<String>, aside: CoroutineScope? = null, refused: () -> Unit = {},
): Boolean {
  if (aside == null || session.state.value.document.pages.none { it.text.value.length > LONG_TEXT }) {
    return moveText(session, reading) { caret -> session.flowText(written, caret) { page, at -> page.textEnd(context, at) } }
  }
  pagesAside += written
  if (flowingAside?.isActive == true) return true
  flowingAside = aside.launch {
    // Who goes on writing in the meantime is waited for, a few times.
    var tries = 0
    while (tries < ASIDE) {
      if (!editor.settled) {
        // A word is still in the hands of the keyboard: until it is written there is nothing to measure.
        delay(FLOW_AGAIN)
        continue
      }
      tries++
      val asked = caret()
      val answer = session.flowTextAsync(pagesAside.toSet(), asked, { noteId == session.noteId && editor.settled && caret() == asked }) { page, at ->
        page.textEnd(context, at)
      }
      if (answer.settled) {
        pagesAside.clear()
        val moved = answer.moved
        if (moved == null) refused() else moveText(session, reading, already = true) { moved }
        return@launch
      }
      delay(FLOW_AGAIN)
    }
    flowLater(pagesAside)
    pagesAside.clear()
  }
  return true
}

private const val ASIDE = 20
private const val FLOW_AGAIN = 500L

internal fun NotebookSheet.eraseBetweenPages(session: NotebookSession, reading: ReadingPositions?, forward: Boolean): Boolean =
  moveText(session, reading) { caret -> session.eraseBetweenPages(page.id, forward, caret) { page, at -> page.textEnd(context, at) } }

/** D79 · A change to words which are on more pages. Then their lines go where they have room, as when one writes. */
internal fun NotebookSheet.changeStretch(
  session: NotebookSession, reading: ReadingPositions?, stretch: TextStretch, change: PageTextEditor.() -> Unit,
): TextStretch? {
  if (noteId != session.noteId) return null
  val after = session.changeStretch(stretch, change) ?: return null
  keepWriting { displayState(session.state.value, reading) }
  return after
}

private fun NotebookSheet.caret() = TextCaret(page.id, editor.selectionStart, editor.selectionEnd)

private fun NotebookSheet.moveText(
  session: NotebookSession, reading: ReadingPositions?, already: Boolean = false, move: (TextCaret) -> FlowedText?,
): Boolean = across.holding { movedText(session, reading, already, move) }

private fun NotebookSheet.movedText(
  session: NotebookSession, reading: ReadingPositions?, already: Boolean, move: (TextCaret) -> FlowedText?,
): Boolean {
  if (noteId != session.noteId || !already && session.state.value.page.id != page.id) return false
  val from = page.id
  // Where there is no letter yet, the way in which one writes is known only by the field.
  val style = editor.formatting.style
  val moved = move(caret()) ?: return false
  keepWriting { displayState(session.state.value, reading) }
  alreadyFollowed(session.state.value.steps)
  val caret = moved.caret ?: return true
  if (page.id != caret.page || maxOf(caret.start, caret.end) > editor.length()) return true
  if (editor.selectionStart != caret.start || editor.selectionEnd != caret.end) editor.setSelection(caret.start, caret.end)
  if (caret.page != from) {
    pageCursor?.rememberSplit(caret.page, caret.start, caret.end, page.text.value.hashCode())
    if (caret.start == 0 && caret.end == 0) editor.writeLike(style)
  }
  return true
}
