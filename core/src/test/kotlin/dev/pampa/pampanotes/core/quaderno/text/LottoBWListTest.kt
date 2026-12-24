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
    return editor.takeIf { it.startTypedList() }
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
    val elsewhere = PageTextEditor(PageText("- Pane")).apply { select(0, 2) }
    assertFalse("words which are chosen", elsewhere.startTypedList())
  }

  /** One key at a time, or a word which the keyboard was still holding: one place, and how much. */
  @Test fun onlyWhatIsWrittenInOnePlaceIsAnInsertion() {
    fun written(old: String, next: String, vararg changes: Triple<Int, Int, Int>): Triple<Int, Int, Int>? {
      val edits = PendingTextEdits().apply { changes.forEach { record(it.first, it.second, it.third) } }
      assertTrue(edits.commit(PageTextEditor(PageText(old)), next))
      return edits.inserted?.let { Triple(it.start, it.count, it.last) }
    }
    assertNull(written("Pane", "Pane"))
    assertEquals(Triple(3, 1, 1), written("Pane", "Pan e", Triple(3, 0, 1)))
    assertEquals("a sign, then the same with its space", Triple(0, 2, 2), written("", "- ", Triple(0, 0, 1), Triple(0, 1, 2)))
    assertEquals("a sign, and its space with another key", Triple(0, 2, 1), written("", "- ", Triple(0, 0, 1), Triple(1, 0, 1)))
    assertEquals("the sign of before is only confirmed", Triple(1, 1, 1), written("-", "- ", Triple(0, 1, 1), Triple(1, 0, 1)))
    assertNull("a letter in the place of another", written("Pane", "Pani", Triple(3, 1, 1)))
    assertNull("two places", written("Pane e", "xPane ex", Triple(0, 0, 1), Triple(7, 0, 1)))
    assertNull("erased", written("Pane", "Pan", Triple(3, 1, 0)))
  }

  /** Chosen before the signs, bold is for the words of the list. */
  @Test fun theStyleOfTheNextWordsStays() {
    val editor = PageTextEditor(PageText(""))
    editor.toggleBold()
    editor.replace(0, 0, "-"); editor.replace(1, 1, " ")
    assertTrue(editor.startTypedList())
    assertTrue(editor.formatting.style.bold)
    editor.replace(0, 0, "Pane")
    assertTrue(editor.page.spans.single().let { it.start == 0 && it.end == 4 && it.style.bold })
    val before = PageText("", paragraphs = listOf(item(0)))
    val out = PageTextEditor(before)
    out.toggleItalic()
    out.replace(0, 0, "\n")
    assertTrue(out.endEmptyItem(before, 0))
    assertTrue(out.formatting.style.italic)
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
    assertTrue(editor.endEmptyItem(before, 5))
    assertEquals("Pane\n", editor.page.value)
    assertEquals(5 to 5, editor.selectionStart to editor.selectionEnd)
    assertEquals(listOf(item(0)), editor.page.paragraphs)
    // One level at a time, and a tick does not stay.
    val inner = PageText("Pane\n\nDopo", paragraphs = listOf(item(0),
      ParagraphSpan(5, ParagraphStyle(list = ParagraphList.CHECKLIST, checked = true, indent = 1)), item(6)))
    val outer = returned(inner, at = 5)
    assertTrue(outer.endEmptyItem(inner, 5))
    assertEquals("Pane\n\nDopo", outer.page.value)
    assertEquals(listOf(item(0), item(5, ParagraphList.CHECKLIST), item(6)), outer.page.paragraphs)
    val quote = PageText("", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(quote = true))))
    val out = returned(quote)
    assertTrue(out.endEmptyItem(quote, 0))
    assertEquals(PageText(""), out.page)
  }

  @Test fun aReturnAfterWordsAddsAnItem() {
    val before = PageText("Pane\nLatte", paragraphs = listOf(item(0), item(5)))
    for (at in listOf(4, 7, 10, 5)) assertFalse("$at", returned(before, at).endEmptyItem(before, at))
    val plain = PageText("Pane\n")
    assertFalse(returned(plain).endEmptyItem(plain, 5))
    val table = PageText("\n", paragraphs = listOf(item(0)), tables = listOf(TextTable(offset = 0, headerRow = false, rows = listOf(listOf("a", "b")))))
    assertFalse(returned(table, 0).endEmptyItem(table, 0))
    // In front of a table, with the cursor sent after it: the break after the empty line is the one of the table.
    val cells = PageText("\n", paragraphs = listOf(item(1)), tables = listOf(TextTable(offset = 0, headerRow = false, rows = listOf(listOf("a", "b")))))
    val moved = returned(cells, 0).apply { select(2) }
    assertFalse(moved.endEmptyItem(cells, 0))
    assertFalse(moved.endEmptyItem(cells, 1))
    assertEquals(cells.tables.single().copy(offset = 1), moved.page.tables.single())
  }

  @Test fun aBackspaceTakesAwayTheSignBeforeTheLine() {
    val editor = PageTextEditor(PageText("Pane\nLatte", paragraphs = listOf(item(0), item(5, ParagraphList.NUMBERED, indent = 1))))
    assertTrue(editor.hasMarkerBefore(5) && editor.hasMarkerBefore(0))
    assertFalse(editor.hasMarkerBefore(6) || editor.hasMarkerBefore(4) || editor.hasMarkerBefore(-1) || editor.hasMarkerBefore(11))
    editor.eraseMarker(5)
    assertEquals(listOf(item(0), ParagraphSpan(5, ParagraphStyle(indent = 1))), editor.page.paragraphs)
    editor.eraseMarker(5)
    assertEquals(listOf(item(0)), editor.page.paragraphs)
    assertFalse(editor.hasMarkerBefore(5))
    editor.eraseMarker(5)
    editor.eraseMarker(3)
    assertEquals(listOf(item(0)), editor.page.paragraphs)
    assertEquals("Pane\nLatte", editor.page.value)
  }
}
