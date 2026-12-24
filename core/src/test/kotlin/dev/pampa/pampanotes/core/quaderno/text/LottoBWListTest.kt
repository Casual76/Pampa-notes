package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import org.junit.Assert.*
import org.junit.Test

/** Lotto BW · «- » at the beginning of a line is a list for whoever writes with a keyboard. */
class LottoBWListTest {
  /** The space which arrives at [at] in [before]. */
  private fun typed(before: PageText, at: Int = before.value.length): PageTextEditor? {
    val editor = PageTextEditor(before)
    editor.select(at)
    editor.replace(at, at, " ")
    return editor.takeIf { it.startTypedList(before.value) }
  }
  private fun PageTextEditor.list(at: Int = selectionEnd) = page.paragraphAt(page.value.lineStart(at))?.style?.list ?: ParagraphList.NONE

  @Test fun theSignsGoAndTheListBegins() {
    for ((signs, list) in mapOf("-" to ParagraphList.BULLET, "*" to ParagraphList.BULLET, "•" to ParagraphList.BULLET,
      "1." to ParagraphList.NUMBERED, "1)" to ParagraphList.NUMBERED, "[]" to ParagraphList.CHECKLIST, "[ ]" to ParagraphList.CHECKLIST)) {
      val editor = checkNotNull(typed(PageText("Prima\n$signs"))) { signs }
      assertEquals("Prima\n", editor.page.value)
      assertEquals(6 to 6, editor.selectionStart to editor.selectionEnd)
      assertEquals(list, editor.list())
      assertEquals("the line above stays as it was", ParagraphList.NONE, editor.list(0))
    }
  }

  @Test fun inFrontOfWordsWhichAreAlreadyThere() {
    val editor = checkNotNull(typed(PageText("Prima\n-Pane e latte\nDopo"), at = 7))
    assertEquals("Prima\nPane e latte\nDopo", editor.page.value)
    assertEquals(6, editor.selectionEnd)
    assertEquals(ParagraphList.BULLET, editor.list())
    assertEquals(ParagraphList.NONE, editor.list(editor.page.value.length))
  }

  @Test fun everythingElseIsWhatItSays() {
    for (words in listOf("2.", "10.", "a -", "--", "1", "", "Ciao -", " -", "Prima -")) assertNull(words, typed(PageText(words)))
    val list = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST)))
    assertNull("already a list", typed(PageText("-", paragraphs = list)))
    assertNull("a quote", typed(PageText("-", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(quote = true))))))
    // Pasted together, or a space elsewhere.
    val pasted = PageTextEditor(PageText("")).apply { replace(0, 0, "- ") }
    assertFalse(pasted.startTypedList(""))
    val elsewhere = PageTextEditor(PageText("- Pane")).apply { replace(6, 6, " "); select(2) }
    assertFalse(elsewhere.startTypedList("- Pane"))
  }

  private fun item(start: Int, list: ParagraphList = ParagraphList.BULLET, indent: Int = 0) = ParagraphSpan(start, ParagraphStyle(list = list, indent = indent))
  private fun returned(before: PageText, at: Int = before.value.length): PageTextEditor {
    val editor = PageTextEditor(before)
    editor.select(at)
    editor.replace(at, at, "\n")
    return editor
  }

  @Test fun aReturnOnAnEmptyItemEndsTheList() {
    val before = PageText("Pane\n", paragraphs = listOf(item(0), item(5)))
    val editor = returned(before)
    assertTrue(editor.endEmptyItem(before))
    assertEquals("Pane\n", editor.page.value)
    assertEquals(5 to 5, editor.selectionStart to editor.selectionEnd)
    assertEquals(listOf(item(0)), editor.page.paragraphs)
    // One level at a time, and a tick does not stay.
    val inner = PageText("Pane\n\nDopo", paragraphs = listOf(item(0),
      ParagraphSpan(5, ParagraphStyle(list = ParagraphList.CHECKLIST, checked = true, indent = 1)), item(6)))
    val outer = returned(inner, at = 5)
    assertTrue(outer.endEmptyItem(inner))
    assertEquals("Pane\n\nDopo", outer.page.value)
    assertEquals(listOf(item(0), item(5, ParagraphList.CHECKLIST), item(6)), outer.page.paragraphs)
    val quote = PageText("", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(quote = true))))
    val out = returned(quote)
    assertTrue(out.endEmptyItem(quote))
    assertEquals(PageText(""), out.page)
  }

  @Test fun aReturnAfterWordsAddsAnItem() {
    val before = PageText("Pane\nLatte", paragraphs = listOf(item(0), item(5)))
    for (at in listOf(4, 7, 10, 5)) assertFalse("$at", returned(before, at).endEmptyItem(before))
    val plain = PageText("Pane\n")
    assertFalse(returned(plain).endEmptyItem(plain))
    val table = PageText("\n", paragraphs = listOf(item(0)), tables = listOf(TextTable(offset = 0, headerRow = false, rows = listOf(listOf("a", "b")))))
    assertFalse(returned(table, 0).endEmptyItem(table))
  }

  @Test fun aBackspaceTakesAwayTheSignBeforeTheLine() {
    val editor = PageTextEditor(PageText("Pane\nLatte", paragraphs = listOf(item(0), item(5, ParagraphList.NUMBERED, indent = 1))))
    assertTrue(editor.hasMarkerBefore(5) && editor.hasMarkerBefore(0))
    assertFalse(editor.hasMarkerBefore(6) || editor.hasMarkerBefore(4) || editor.hasMarkerBefore(-1) || editor.hasMarkerBefore(11))
    editor.select(5)
    editor.eraseMarker()
    assertEquals(listOf(item(0), ParagraphSpan(5, ParagraphStyle(indent = 1))), editor.page.paragraphs)
    editor.eraseMarker()
    assertEquals(listOf(item(0)), editor.page.paragraphs)
    assertFalse(editor.hasMarkerBefore(5))
    editor.eraseMarker()
    assertEquals("Pane\nLatte", editor.page.value)
    editor.select(0, 4)
    editor.eraseMarker()
    assertEquals("words which are chosen are erased instead", listOf(item(0)), editor.page.paragraphs)
  }
}
