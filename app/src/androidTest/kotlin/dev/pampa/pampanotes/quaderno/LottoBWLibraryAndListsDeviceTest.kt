package dev.pampa.pampanotes.quaderno

import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Lotti BU e BW · What only the system can say: when a file last changed, and what a keyboard does to a line of a list. */
class LottoBWLibraryAndListsDeviceTest : LongNoteDeviceBench() {
  /** The library trusts a file which did not change, and the time of the change is given by the disk of the phone. */
  @Test fun bu01TheSecondLookOpensNoFile() = probe("BU01", generate = false) {
    val count = 40
    val store = NotebookStore(library)
    val notes = List(count) { store.save(NotebookDocument(info = NoteInfo(id = "n$it", title = "Nota $it", createdAt = 1L + it, updatedAt = 1L + it))) }
    SystemClock.sleep(2_500)
    fun look(): Pair<Int, Long> {
      val before = store.cardsRead
      val start = SystemClock.elapsedRealtimeNanos()
      assertEquals(count, store.catalog().notes.size)
      return store.cardsRead - before to (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
    }
    val (first, firstMs) = look()
    val (second, secondMs) = look()
    assertEquals(count, first)
    assertEquals("the disk says that nothing changed", 0, second)
    // The same size and the same date as before, and yet another file: only the time of the change tells.
    val file = File(library, "n0.pn")
    val date = file.lastModified()
    file.writeBytes(file.readBytes())
    assertTrue(file.setLastModified(date))
    assertEquals(1, look().first)
    assertTrue(store.updateInfo("n1") { it.copy(pinned = true) })
    assertEquals(setOf("n1"), store.catalog().notes.filter { it.pinned }.mapTo(hashSetOf()) { it.id })
    assertEquals(notes[1].pages, store.load("n1").pages)
    report("phase=verified notes=$count firstMs=$firstMs secondMs=$secondMs")
  }

  @Test fun bw01AListIsWrittenWithTheKeyboard() = probe("BW01", generate = false) {
    var page = PageText("")
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      val field = NotebookTextView(context.baseContext)
      field.onChange = { page = it }
      field.bind(PageText(""), false)
      val ime = checkNotNull(field.onCreateInputConnection(EditorInfo()))
      fun lists() = page.paragraphs.map { it.start to it.style.list }
      fun type(vararg pieces: String) = pieces.forEach { ime.commitText(it, 1) }
      type("-", " ", "Pane", "\n", "Latte", "\n")
      assertEquals("Pane\nLatte\n", page.value)
      assertEquals(listOf(0, 5, 11).map { it to ParagraphList.BULLET }, lists())
      type("\n")
      assertEquals("the empty item ends the list", "Pane\nLatte\n", page.value)
      assertEquals(listOf(0, 5).map { it to ParagraphList.BULLET }, lists())
      // Held by the keyboard, and confirmed together with the space.
      ime.setComposingText("1.", 1)
      ime.beginBatchEdit(); ime.commitText("1.", 1); ime.commitText(" ", 1); ime.endBatchEdit()
      assertEquals("Pane\nLatte\n", page.value)
      assertEquals(11 to ParagraphList.NUMBERED, lists().last())
      ime.beginBatchEdit(); ime.deleteSurroundingText(1, 0); ime.endBatchEdit()
      assertEquals("the sign goes first", "Pane\nLatte\n", page.value)
      assertEquals(2, lists().size)
      ime.deleteSurroundingText(1, 0)
      assertEquals("Pane\nLatte", page.value)
      field.setSelection(0)
      assertTrue(field.onKeyDown(KeyEvent.KEYCODE_DEL, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
      assertEquals(listOf(5 to ParagraphList.BULLET), lists())
      assertEquals(page.value, field.text.toString())
      said = "lines=${page.value.lines().size} lists=${lists().size}"
    }
    report("phase=verified $said")
  }
}
