package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.tools.EditorTool

/** Finish the current edit before calling this. The next stylus or IME command can arrive
 * before Compose has drawn a frame. It must see the page restored by this history step. */
internal fun NotebookSheet?.stepHistory(
  session: NotebookSession, redo: Boolean, reading: ReadingPositions? = null,
): Boolean {
  val restored = synchronized(session) {
    val before = session.state.value
    if (redo) session.redo() else session.undo()
    session.state.value.takeUnless { it === before }
  } ?: return false
  if (this != null && noteId == session.noteId) {
    val document = restored.document
    // An empty editable has no cursor context for a diff. Redo of the first word
    // on this same page should let the next keystroke extend that word.
    val continueTyping = redo && (tools.selected == EditorTool.TEXT || editor.hasFocus()) && page.id == restored.page.id &&
      page.text.value.isEmpty() && restored.page.text.value.isNotEmpty()
    if (page.id != restored.page.id && reading != null) {
      lastViewPageId = restored.page.id
      lastView = reading.view(session.noteId, lastViewPageId)
    }
    missingMedia = document.missingMedia
    bind(document.pages, restored.index, tools, dark, document.paginated, horizontalPaging)
    if (continueTyping) editor.setSelection(editor.length())
  }
  return true
}
