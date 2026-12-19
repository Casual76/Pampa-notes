package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class ClipboardBlocksTest {
  private val data = listOf(listOf("Nome", "Punti"), listOf("Marta", "20"))
  private val check = ParagraphStyle(indent = 1, list = ParagraphList.CHECKLIST, checked = true)
  private val rows = PageText("A\nB", tables = listOf(TextTable("source", 1, data, headerRow = false)),
    paragraphs = listOf(ParagraphSpan(0, check), ParagraphSpan(2, ParagraphStyle(quote = true))))

  @Test fun pastingTwiceAlwaysCreatesIndependentTablesAndPreservesTheNeighbours() {
    val page = PageText("X\nY\nZ", figures = listOf(TextFigure(1, 150, "photo")),
      tables = listOf(TextTable("keep", 3, listOf(listOf("kept")))))
    val editor = PageTextEditor(page)
    editor.select(3, 2)
    assertTrue(editor.pasteClipboard(rows))
    assertTrue(editor.pasteClipboard(rows))
    val result = editor.page
    assertEquals("X\nA\nBA\nB\nZ", result.value)
    assertEquals(listOf(3, 6, 8), result.tables.map { it.offset })
    assertEquals(2, result.tables.count { it.rows == data && !it.headerRow })
    assertEquals("keep", result.tables.last().id)
    assertFalse(result.tables.any { it.id == "source" })
    assertEquals(3, result.tables.map { it.id }.toSet().size)
    assertEquals(page.figures, result.figures)
    assertEquals(8, editor.selectionEnd)
  }

  @Test fun theLimitAppliesAfterRemovingTheSelectionAndFailureChangesNothing() {
    val count = TextTable.MAX_TABLES_PER_PAGE
    val original = PageText("\n".repeat(count) + "xyz", tables = List(count) {
      TextTable("tab-$it", it, listOf(listOf("id-$it")))
    })
    val editor = PageTextEditor(original)
    editor.select(count + 3, count)
    assertFalse(editor.pasteClipboard(rows))
    assertSame(original, editor.page)
    assertEquals(count + 3, editor.selectionStart)
    assertEquals(count, editor.selectionEnd)
    editor.select(0, 1)
    assertTrue(editor.pasteClipboard(rows))
    assertEquals(count, editor.page.tables.size)
    assertEquals(data, editor.page.tables.first().rows)
    assertEquals(count - 1, editor.page.tables.count { it.id.startsWith("tab-") })
    NotebookDocument(pages = listOf(NotePage(text = editor.page))).validate()
  }

  @Test fun onlyWholeParagraphsAdoptTheCopiedListAndQuotation() {
    val editor = PageTextEditor(PageText())
    assertTrue(editor.pasteClipboard(rows))
    assertEquals(rows.paragraphs, editor.page.paragraphs)
    val existing = ParagraphSpan(0, ParagraphStyle(alignment = ParagraphAlignment.CENTER))
    val mid = PageTextEditor(PageText("ab", paragraphs = listOf(existing)))
    mid.select(1)
    assertTrue(mid.pasteClipboard(rows))
    assertEquals("aA\nBb", mid.page.value)
    assertEquals(listOf(existing, existing.copy(start = 3)), mid.page.paragraphs)
  }

  @Test fun aStructuredPasteCannotSilentlyDiscardAPhotoReference() {
    val original = PageText("abc")
    val editor = PageTextEditor(original)
    editor.select(2, 0)
    assertFalse(editor.pasteClipboard(PageText("d\ne", figures = listOf(TextFigure(1, 90, "photo")))))
    assertSame(original, editor.page)
    assertEquals(2, editor.selectionStart)
    assertEquals(0, editor.selectionEnd)
  }

  @Test fun anImmediatePasteRestoresTheStyleOfThePartlyCutLastLine() {
    val source = PageText("A\nB\nCC", paragraphs = listOf(ParagraphSpan(0, check),
      ParagraphSpan(4, ParagraphStyle(quote = true))), tables = rows.tables)
    for (from in 0..1) for (to in 2..6) {
      val editor = PageTextEditor(source)
      val clip = source.clipboardSlice(from, to)
      editor.select(to, from)
      editor.cutSelection()
      assertTrue(editor.pasteClipboard(clip))
      assertEquals("$from..$to", source, editor.page.copy(tables = rows.tables))
    }
  }
}
