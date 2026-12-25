package dev.pampa.pampanotes.quaderno

import android.view.KeyEvent
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PageCursor
import dev.pampa.pampanotes.quaderno.editor.changeStretch
import dev.pampa.pampanotes.quaderno.editor.flowText
import dev.pampa.pampanotes.quaderno.editor.selectPage
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test

/** Lotto CK · With the field, the arrows and the keyboard connection of this Android: words of more pages are chosen, written over and given back. */
class LottoCKSelectDeviceTest : LongNoteDeviceBench() {
  @Test fun ck01WordsOfMorePagesAreChosenAsOnOne() = probe("CK01", generate = false) {
    val store = NotebookStore(library)
    var said = ""
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      val lines = List(90) { "riga $it della lezione, con àèì e 😀" }
      val note = store.save(NotebookDocument(info = NoteInfo(id = "scelta"), paginated = true,
        pages = listOf(NotePage(id = "a", height = 700f, text = PageText(lines.joinToString("\n"))), NotePage(id = "z", height = 700f, text = PageText("altro"))))
        .withFlowingText(context.baseContext))
      val whole = lines.joinToString("\n")
      val session = NotebookSession(note, store::save)
      fun written() = session.state.value.document.pages.dropLast(1).joinToString("") { it.text.value }
      val sheet = NotebookSheet(context.baseContext).apply {
        wet.surfaceFactory = { _, _ -> null }
        noteId = note.info.id
        pageCursor = PageCursor()
        commitPage = { old, next -> session.editFrom(old, next, editor.inputBatch) }
        onActivePage = { selectPage(session, null, it) }
        onFlowText = { ids, _ -> flowText(session, null, ids) }
        changeStretch = { stretch, change -> this@apply.changeStretch(session, null, stretch, change) }
        editor.endTypingGroup = session::endTypingGroup
        bind(note.pages, 0, NotebookTools(selected = EditorTool.TEXT), false, true)
        measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
        layout(0, 0, 1080, 780)
      }
      val count = note.pages.size - 1
      assertTrue("$count pages", count >= 3)
      assertEquals(whole, written())

      // All the text, and what the keyboard writes takes its place.
      repeat(2) { assertTrue(sheet.editor.onTextContextMenuItem(android.R.id.selectAll)) }
      assertTrue(sheet.across.visible)
      assertEquals(whole, sheet.across.words()?.value)
      sheet.editor.onCreateInputConnection(EditorInfo())!!.run {
        beginBatchEdit()
        setComposingText("N", 1)
        endBatchEdit()
      }
      sheet.editor.onCreateInputConnection(EditorInfo())!!.commitText("Nuovo", 1)
      sheet.flowText()
      assertEquals("Nuovo", written())
      assertEquals("altro", session.state.value.document.pages.last().text.value)
      // Where writing a letter takes more than a moment the letters are steps of their own.
      repeat(4) { if (written() != whole) session.undo() }
      sheet.bind(session.state.value.document.pages, 0, sheet.tools, false, true)
      assertEquals("Undo gives them all back", whole, written())
      // As the window does before anybody can press a key: until then the new words have no lines.
      sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 1080, 780)

      // Shift held down: line after line, over the end of the first page.
      val meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
      fun press(code: Int) = sheet.editor.onKeyDown(code, KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, code, 0, meta))
      sheet.editor.setSelection(0)
      press(KeyEvent.KEYCODE_SHIFT_LEFT)
      val first = sheet.page.text.value.trimEnd('\n').lines().size
      repeat(first + 3) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
      assertTrue("on page ${sheet.activeIndex}", sheet.activeIndex == 1 && sheet.across.visible)
      val chosen = checkNotNull(sheet.across.words()).value
      assertTrue(chosen, whole.startsWith(chosen) && chosen.lines().size > first)
      assertTrue(sheet.editor.beyond!!.erase())
      sheet.flowText()
      assertEquals(whole.removePrefix(chosen), written())
      said = "pages=$count chosen=${chosen.length}"
    }
    report("phase=verified $said")
  }
}
