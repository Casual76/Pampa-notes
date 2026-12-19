package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import java.io.File
import org.junit.Assert.*

/** Two notes with equal page ids. The outgoing view may be released after its replacement attaches. */
internal suspend fun leavingLesson(context: Context, directory: File, main: suspend (() -> Unit) -> Unit) {
  val store = NotebookStore(directory)
  val drafts = EditorDrafts()
  fun open(id: String): NotebookSession {
    val page = NotePage(id = "page", text = PageText("un ",
      spans = listOf(TextSpan(0, 2, TextStyle(italic = true)))))
    val note = store.save(NotebookDocument(info = NoteInfo(id = id), pages = listOf(page)))
    return store.editSession(note, { input, _ -> input }, {})
  }
  fun field(owner: NotebookSession): NotebookTextView {
    val start = owner.state.value.page
    return NotebookTextView(context).also { editor ->
      editor.bind(start.text, dark = false)
      editor.onChange = { text -> owner.editFrom(start, start.copy(text = text), editor.inputBatch) }
      drafts.attach(owner, editor)
    }
  }
  val first = open("a")
  val second = open("b")
  lateinit var a: NotebookTextView
  lateinit var b: NotebookTextView
  lateinit var old: InputConnection
  lateinit var next: InputConnection
  try {
    main {
      val previous = field(first)
      a = field(first)
      drafts.detach(first, previous)
      old = checkNotNull(a.onCreateInputConnection(EditorInfo()))
      assertTrue(old.setSelection(3, 3))
      assertTrue(old.beginBatchEdit())
      assertTrue(old.commitText("fiore", 1))
      b = field(second)
      next = checkNotNull(b.onCreateInputConnection(EditorInfo()))
      assertTrue(next.setSelection(3, 3))
      assertTrue(next.setComposingText("ramo", 1))
      drafts.finishInput(first)
      assertEquals("un fiore", first.state.value.page.text.value)
      assertEquals("un ", second.state.value.page.text.value)
      assertTrue(b.isComposingText)
    }
    assertTrue(first.flush())
    main {
      assertTrue(first.finishIfSaved(first.state.value.document.revision))
      drafts.retireInput(first)
      old.commitText("late", 1)
      old.endBatchEdit()
      assertEquals("un fiore", a.text.toString())
      assertTrue(next.setComposingText("ramo blu", 1))
      drafts.finishInput(second)
      assertEquals("un ramo blu", second.state.value.page.text.value)
      drafts.retireInput(second)
    }
    assertTrue(second.flush())
    for (session in listOf(first, second)) {
      val text = NotebookStore(directory).load(session.noteId).pages.single().text
      assertEquals(session.state.value.page.text, text)
      assertEquals(listOf(TextSpan(0, 2, TextStyle(italic = true))), text.spans)
    }
  } finally {
    first.releaseInk()
    second.releaseInk()
  }
}
