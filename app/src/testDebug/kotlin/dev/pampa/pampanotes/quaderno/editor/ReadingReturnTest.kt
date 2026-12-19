package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h1400dp-mdpi")
class ReadingReturnTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val prefs = app.getSharedPreferences("reading-return", 0)
  private val text = "Una frase semplice.\n".repeat(900)
  private val sourcePage = NotePage(id = "typed", height = 100_000f, text = PageText(text))
  private val keyboard = NotebookTools(selected = EditorTool.TEXT, writingGuide = false)

  private fun NotebookSheet.size(w: Int = 1400, h: Int = 800) {
    measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    layout(0, 0, w, h)
  }

  private fun reopened(start: Int = 20, end: Int = start, saved: Boolean = true): NotebookSheet {
    val positions = ReadingPositions(prefs)
    if (saved) {
      doubleArrayOf(1.5, 540.0, 23_000.0).copyInto(positions.view("book", sourcePage.id))
      positions.save("book", sourcePage.id)
    }
    return NotebookSheet(app).apply {
      savedSelectionPageId = sourcePage.id
      savedSelection = intArrayOf(start, end)
      lastViewPageId = sourcePage.id
      lastView = ReadingPositions(prefs).view("book", sourcePage.id)
      bind(sourcePage, keyboard, false, false)
    }
  }

  @Test fun recreatingAViewWithAFarCaretKeepsTheReadingPointUntilActualTyping() {
    val sheet = reopened()
    sheet.size()
    assertTrue(sheet.editor.hasFocus())
    assertEquals(20, sheet.editor.selectionEnd)
    assertEquals(1.5, sheet.transform!!.zoom, .001)
    assertEquals(23_000.0, sheet.transform!!.readingPoint.y, .01)
    sheet.bind(sourcePage, keyboard, false, false)
    sheet.size(1080, 510)
    assertEquals(23_000.0, sheet.transform!!.readingPoint.y, .01)
    val ime = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
    assertTrue(ime.commitText("x", 1))
    sheet.size(1080, 510)
    assertEquals(21, sheet.editor.selectionEnd)
    assertEquals('x', sheet.page.text.value[20])
    assertTrue(sheet.transform!!.readingPoint.y < 1_000.0)
  }

  @Test fun reversedSelectionDoesNotMoveTheReaderOrChangeTheTextOnRecreation() {
    val sheet = reopened(34, 24)
    sheet.size()
    assertEquals(34, sheet.editor.selectionStart)
    assertEquals(24, sheet.editor.selectionEnd)
    assertEquals(text, sheet.page.text.value)
    assertEquals(23_000.0, sheet.transform!!.readingPoint.y, .01)
  }

  @Test fun editingBeforeTheFirstLayoutTakesPriorityOverRestoringAPreviousPosition() {
    val sheet = reopened()
    val ime = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
    assertTrue(ime.commitText("x", 1))
    sheet.size()
    assertEquals('x', sheet.page.text.value[20])
    assertTrue(sheet.transform!!.readingPoint.y < 1_000.0)
  }

  @Test fun caretAtTheEndOfANewPageIsRevealedIfThereWasNoReadingPoint() {
    val sheet = reopened(text.length, saved = false)
    sheet.size()
    assertTrue(sheet.transform!!.readingPoint.y > 15_000.0)
    assertEquals(text.length, sheet.editor.selectionEnd)
    sheet.restore(SheetPoint(540.0, 23_000.0), 1.5)
    sheet.size(1080, 1400)
    assertEquals(23_000.0, sheet.transform!!.readingPoint.y, .01)
  }

  @Test fun deletingToTheRightWithoutMovingTheCaretStillShowsTheEdit() {
    for ((start, end) in listOf(20 to 20, 20 to 24, 24 to 20)) {
      val sheet = reopened(start, end)
      sheet.size()
      assertEquals(23_000.0, sheet.transform!!.readingPoint.y, .01)
      val ime = requireNotNull(sheet.editor.onCreateInputConnection(EditorInfo()))
      assertTrue(ime.deleteSurroundingText(0, 1))
      sheet.size()
      assertEquals(text.removeRange(maxOf(start, end), maxOf(start, end) + 1), sheet.page.text.value)
      assertEquals(start, sheet.editor.selectionStart)
      assertEquals(end, sheet.editor.selectionEnd)
      assertTrue(sheet.transform!!.readingPoint.y < 1_000.0)
    }
  }

  @Test fun showingAnUnvisitedPageAfterLayoutStillRevealsItsSavedSelection() {
    for (useSink in listOf(true, false)) {
      val sheet = NotebookSheet(app)
      val pages = listOf(NotePage(id = "other"), sourcePage)
      sheet.bind(pages, 0, keyboard, false, true, horizontalPaging = true)
      sheet.size()
      val view = DoubleArray(3)
      sheet.lastView = view
      sheet.lastViewPageId = sourcePage.id
      sheet.savedSelectionPageId = sourcePage.id
      sheet.savedSelection = intArrayOf(text.length, text.length)
      if (useSink) sheet.onReadingView = { _, zoom, x, y -> doubleArrayOf(zoom, x, y).copyInto(view) }
      sheet.bind(pages, 1, keyboard, false, true, horizontalPaging = true)
      sheet.size()
      assertEquals(text.length, sheet.editor.selectionEnd)
      assertTrue(sheet.transform!!.readingPoint.y > 15_000.0)
    }
  }
}
