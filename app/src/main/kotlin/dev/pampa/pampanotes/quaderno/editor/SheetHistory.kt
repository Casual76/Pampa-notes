package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.text.listOfSigns
import dev.pampa.pampanotes.core.quaderno.text.sameText
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.tools.EditorTool

/** Finish the current edit before calling this. The next stylus or IME command can arrive
 * before Compose has drawn a frame. It must see the page restored by this history step. */
internal fun NotebookSheet?.stepHistory(
  session: NotebookSession, redo: Boolean, reading: ReadingPositions? = null,
): Boolean {
  val (before, restored) = synchronized(session) {
    val before = session.state.value
    if (redo) session.redo() else session.undo()
    val after = session.state.value
    if (after === before) return false
    before to after
  }
  if (this != null && noteId == session.noteId) {
    // An empty editable has no cursor context for a diff. Redo of the first word
    // on this same page should let the next keystroke extend that word.
    // So does Undo when it gives back the signs of a list, for whoever wanted just those.
    val continueTyping = (redo || listOfSigns(restored.page.text.value) != null) && (tools.selected == EditorTool.TEXT || editor.hasFocus()) && page.id == restored.page.id &&
      page.text.value.isEmpty() && restored.page.text.value.isNotEmpty()
    // The step was in one text which goes through both pages: the paper stays, and the caret goes where the text has changed.
    val sameText = before.page.id != restored.page.id && page.id == before.page.id && (tools.selected == EditorTool.TEXT || editor.hasFocus()) &&
      (before.document.sameText(before.page.id, restored.page.id) || restored.document.sameText(before.page.id, restored.page.id))
    if (sameText) keepWriting { displayState(restored, reading) } else displayState(restored, reading)
    forgetWritten(restored.steps)
    if (sameText && page.id == restored.page.id) {
      val now = restored.page.text.value
      val old = before.document.pages.firstOrNull { it.id == page.id }?.text?.value ?: now
      val prefix = now.commonPrefixWith(old).length
      val end = if (now == old) now.length else now.length - now.substring(prefix).commonSuffixWith(old.substring(prefix)).length
      if (end <= editor.length()) editor.setSelection(end)
    }
    // The words which had gone on from the other page to this one are here again, and with them what was chosen of them.
    fun EditingState.words(id: String) = document.pages.firstOrNull { it.id == id }?.text?.value
    if (redo && before.page.id != restored.page.id && restored.page.id == page.id && before.words(page.id) != restored.words(page.id) &&
      before.words(before.page.id) != restored.words(before.page.id)) pageCursor?.redoSplit(this)
    if (continueTyping) editor.setSelection(editor.length())
  }
  return true
}
