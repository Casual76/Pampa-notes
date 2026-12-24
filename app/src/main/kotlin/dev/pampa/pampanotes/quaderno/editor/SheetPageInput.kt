package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.runtime.saveable.listSaver
import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.text.FlowedText
import dev.pampa.pampanotes.core.quaderno.text.TextCaret
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.text.textEnd
import dev.pampa.pampanotes.quaderno.tools.EditorTool

/** Page IDs and selection endpoints only. A second key can arrive before recomposition. */
internal class PageCursor(
  private var id: String = "",
  private var offsets: IntArray = intArrayOf(-1, -1),
  private var restoreFocus: Boolean = false,
) {
  var focused = false
  val page: String get() = id
  fun ends() = offsets[0] to offsets[1]
  // The destination is newly allocated for each split. Its address remains unique
  // even when several consecutive splits of the same lesson are undone together.
  private val splits = linkedMapOf<String, IntArray>()

  fun rememberSplit(pageId: String, start: Int, end: Int) {
    splits[pageId] = intArrayOf(start, end)
    if (splits.size > MAX_SPLITS) splits.remove(splits.keys.first())
  }

  /** The page is drawn again by another view, after a rotation: [typing], whoever was typing goes on. */
  fun comeBack(typing: Boolean) {
    if (focused || typing) restoreFocus = true
    focused = false
  }

  fun redoSplit(sheet: NotebookSheet) {
    val split = splits[sheet.page.id] ?: return
    if (split.all { it in 0..sheet.editor.length() }) sheet.editor.setSelection(split[0], split[1])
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
            add(range[0])
            add(range[1])
          }
        }
      },
      restore = { data ->
        PageCursor(data[0] as String, intArrayOf(data[1] as Int, data[2] as Int), data[3] as Boolean).also {
          for (i in 4 until data.size step 3) it.rememberSplit(data[i] as String, data[i + 1] as Int, data[i + 2] as Int)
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
    pageCursor?.rememberSplit(after.page.id, field.selectionStart, field.selectionEnd)
  }
}

/**
 * D78 · What was written on [pageId] goes on where it has room, and who writes goes with their words. Without a page the
 * whole text of the one which is shown is laid out again. False when everything was in its place.
 */
internal fun NotebookSheet.flowText(session: NotebookSession, reading: ReadingPositions?, pageId: String?): Boolean =
  moveText(session, reading) { caret -> session.flowText(pageId, caret) { page, at -> page.textEnd(context, at) } }

internal fun NotebookSheet.eraseBetweenPages(session: NotebookSession, reading: ReadingPositions?, forward: Boolean): Boolean =
  moveText(session, reading) { session.eraseBetweenPages(page.id, forward) { page, at -> page.textEnd(context, at) } }

private fun NotebookSheet.moveText(
  session: NotebookSession, reading: ReadingPositions?, move: (TextCaret) -> FlowedText?,
): Boolean {
  if (noteId != session.noteId || session.state.value.page.id != page.id) return false
  val known = pages.mapTo(hashSetOf()) { it.id }
  val moved = move(TextCaret(page.id, editor.selectionStart, editor.selectionEnd)) ?: return false
  keepWriting { displayState(session.state.value, reading) }
  val caret = moved.caret ?: return true
  if (page.id != caret.page || maxOf(caret.start, caret.end) > editor.length()) return true
  if (editor.selectionStart != caret.start || editor.selectionEnd != caret.end) editor.setSelection(caret.start, caret.end)
  if (caret.page !in known) pageCursor?.rememberSplit(caret.page, caret.start, caret.end)
  return true
}
