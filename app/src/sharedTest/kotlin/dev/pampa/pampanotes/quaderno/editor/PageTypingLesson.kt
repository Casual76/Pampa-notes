package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import org.junit.Assert.*

/** Old and fresh input connections in the same UI turn, with a separate store on each reopening. */
internal suspend fun pageTypingLesson(context: Context, directory: File, main: suspend (() -> Unit) -> Unit) {
  val (part, wav) = lessonAudio(directory)
  val root = File(directory, "library")
  val store = NotebookStore(root)
  val original = NotePage(id = "a", text = PageText("alpha",
    spans = listOf(TextSpan(1, 3, TextStyle(italic = true))),
    anchors = listOf(TextAnchor(1, 3, AudioAnchor("part", 100)))))
  val second = NotePage(id = "b", text = PageText("beta\nlinea"))
  val note = store.save(NotebookDocument(info = NoteInfo(id = "words"), pages = listOf(original, second),
    paginated = true, recordings = listOf(Recording("voice", parts = listOf(part)))), mapOf(part.asset.sha256 to wav))
  val session = store.editSession(note, { page, _ -> page }, {})
  lateinit var sheet: NotebookSheet
  suspend fun reopen(): List<NotePage> {
    assertTrue(session.flush())
    val disk = NotebookStore(root).load(note.info.id)
    assertEquals(session.state.value.document, disk)
    assertEquals(original, disk.pages.first())
    return disk.pages
  }
  try {
    main {
      sheet = NotebookSheet(context).apply {
        wet.surfaceFactory = { _, _ -> null }
        noteId = note.info.id
        pageCursor = PageCursor()
        commitPage = { old, next -> session.editFrom(old, next, editor.inputBatch) }
        onActivePage = { selectPage(session, null, it) }
        bind(note.pages, 0, NotebookTools(selected = EditorTool.TEXT), false, true, horizontalPaging = true)
        measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
        layout(0, 0, 1080, 780)
      }
      val old = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      old.setSelection(1, 3)
      assertTrue(sheet.flipPage(1))
      old.commitText("late", 1)
      assertEquals("b", sheet.page.id)
      val current = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      assertTrue(current.commitText("x", 1))
      assertArrayEquals(intArrayOf(1, 1), sheet.savedSelection)
    }
    assertEquals("xbeta\nlinea", reopen()[1].text.value)
    main {
      val old = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      old.setSelection(11, 9)
      sheet.editor.finishEditing()
      sheet.continueWriting(session, null, "b", 6)
      old.commitText("late", 1)
      assertEquals(5, sheet.editor.selectionStart)
      assertEquals(3, sheet.editor.selectionEnd)
      val fresh = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      assertTrue(fresh.commitText("e", 1))
      assertArrayEquals(intArrayOf(4, 4), sheet.savedSelection)
    }
    // One text on two pages: the return between them is still written at the end of the first one.
    val pages = reopen()
    assertEquals(listOf("alpha", "xbeta\n", "line"), pages.map { it.text.value })
    assertTrue(pages[2].continuesText(pages[1]))
  } finally { session.releaseInk() }
}
