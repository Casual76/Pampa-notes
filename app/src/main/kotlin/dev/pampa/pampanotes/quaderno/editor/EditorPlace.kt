package dev.pampa.pampanotes.quaderno.editor

import android.os.Bundle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.core.os.bundleOf
import dev.pampa.pampanotes.core.quaderno.editing.TextMatch
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument

/**
 * How one opening of a note was being read or written: reading mode and the text cursor. The owner of the session holds
 * it in memory, where it outlives a rotation. Only an open note also leaves it in the saved state (D54), for a process
 * which comes back: no text, just where it was.
 */
internal class EditorPlace(readingOnly: Boolean = false, val cursor: PageCursor = PageCursor()) {
  var readingOnly by mutableStateOf(readingOnly)
  /** Text which has just come from another app, to be shown once. */
  var arrival by mutableStateOf<TextMatch?>(null)

  fun save(note: NotebookDocument, page: Int): Bundle = cursor.ends().let { (start, end) ->
    bundleOf(NOTE to note.info.id, PAGE to page, READING to readingOnly, CURSOR_PAGE to cursor.page,
      CURSOR to intArrayOf(start, end), TYPING to cursor.focused, TEXT to note.textMark(cursor.page))
  }

  companion object {
    private const val NOTE = "note"
    private const val PAGE = "page"
    private const val READING = "reading"
    private const val CURSOR_PAGE = "cursorPage"
    private const val CURSOR = "cursor"
    private const val TYPING = "typing"
    private const val TEXT = "text"

    /** Tells one text from another without keeping any of it. The revision also changes for ink, or for a late save. */
    private fun NotebookDocument.textMark(page: String): IntArray? =
      pages.firstOrNull { it.id == page }?.text?.value?.let { intArrayOf(it.length, it.hashCode()) }

    fun noteOf(saved: Bundle): String? = saved.getString(NOTE)

    fun restore(saved: Bundle?, note: NotebookDocument): EditorPlace? {
      if (saved == null || note.info.locked || saved.getString(NOTE) != note.info.id) return null
      val page = saved.getString(CURSOR_PAGE).orEmpty()
      val ends = saved.getIntArray(CURSOR)?.takeIf { it.size == 2 }
      // In a text which changed elsewhere the same numbers select other words, and the first key would replace them.
      if (ends != null && !saved.getIntArray(TEXT).contentEquals(note.textMark(page))) ends[0] = ends[1]
      val cursor = if (ends == null || note.pages.none { it.id == page }) PageCursor()
        else PageCursor(page, ends, saved.getBoolean(TYPING))
      return EditorPlace(saved.getBoolean(READING), cursor)
    }

    /** The page now where the one on screen was, if that one has gone meanwhile. */
    fun pageNear(saved: Bundle?, note: NotebookDocument): String? =
      if (saved == null || saved.getString(NOTE) != note.info.id) null
      else note.pages[saved.getInt(PAGE).coerceIn(note.pages.indices)].id

    /** An editor without an owner keeps its place by itself. */
    val saver = listSaver<EditorPlace, Any>(
      save = { place -> listOf(place.readingOnly) + with(PageCursor.saver) { save(place.cursor) as List<Any> } },
      restore = { data -> EditorPlace(data[0] as Boolean, PageCursor.saver.restore(data.drop(1))!!) },
    )
  }
}
