package dev.pampa.pampanotes.quaderno

import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PageCursor
import dev.pampa.pampanotes.quaderno.editor.flowText
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test

/** Lotto CH · The lines of this Android, of the field where one writes and of the paper: a text goes through its pages and nothing is lost. */
class LottoCHTextDeviceTest : LongNoteDeviceBench() {
  private val List<NotePage>.oneText get() = withIndex().joinToString("") { (i, page) ->
    val line = i > 0 && page.continuesText(this[i - 1]) && page.attributes.getValue("text.flow").startsWith("line")
    (if (line) "\n" else "") + page.text.value
  }

  @Test fun ch01TypedWordsGoThroughTheirPages() = probe("CH01", generate = false) {
    val store = NotebookStore(library)
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      val note = store.save(NotebookDocument(info = NoteInfo(id = "parole"), paginated = true,
        pages = listOf(NotePage(id = "a", height = 700f), NotePage(id = "z", height = 700f, text = PageText("un’altra pagina")))))
      val session = NotebookSession(note, store::save)
      val sheet = NotebookSheet(context.baseContext).apply {
        wet.surfaceFactory = { _, _ -> null }
        noteId = note.info.id
        pageCursor = PageCursor()
        commitPage = { old, next -> session.editFrom(old, next, editor.inputBatch) }
        onFlowText = { flowText(session, null, it) }
        bind(note.pages, 0, NotebookTools(selected = EditorTool.TEXT), false, true)
        measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
        layout(0, 0, 1080, 780)
      }
      // One connection for the whole lesson: the pages change under a keyboard which has not been told yet.
      val ime = checkNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      val written = StringBuilder()
      val words = "La luce passa dall’aria al vetro e la sua direzione cambia; àèìòù, 😀 e perché no?".split(' ')
      for (i in 0 until 700) {
        val word = words[i % words.size] + if (i % 23 == 22) "\n" else " "
        written.append(word)
        assertTrue(ime.commitText(word, 1))
        sheet.flowText()
        assertNull("word $i", sheet.measuredOverflow())
      }
      val pages = session.state.value.document.pages
      assertEquals("un’altra pagina", pages.last().text.value)
      assertEquals(written.toString(), pages.dropLast(1).oneText)
      assertEquals(pages.size - 2, session.state.value.index)
      assertEquals(sheet.editor.length(), sheet.editor.selectionEnd)

      // The same text, all on the first page as it comes from Samsung Notes.
      val whole = NotebookDocument(info = NoteInfo(conversion = ConversionNotice()), paginated = true,
        pages = listOf(NotePage(id = "a", height = 700f, text = PageText(written.toString())), NotePage(id = "b", height = 700f)))
      val laid = whole.withFlowingText(context.baseContext)
      assertEquals(written.toString(), laid.pages.oneText)
      assertEquals(pages.dropLast(1).map { it.text.value }, laid.pages.map { it.text.value })
      sheet.noteId = laid.info.id
      for (i in laid.pages.indices) {
        sheet.bind(laid.pages, i, NotebookTools(selected = EditorTool.TEXT), false, true)
        assertNull("page $i", sheet.measuredOverflow())
      }
      said = "words=700 letters=${written.length} pages=${laid.pages.size}"
    }
    report("phase=verified $said")
  }
}
