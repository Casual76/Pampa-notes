package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class FigureOffsetsTest {
  private val first = TextFigure(2, 120, "first")
  private val space = TextFigure(3, 80)
  private val last = TextFigure(6, 240, "last")
  private val page = PageText("aa\n\naa\n", figures = listOf(first, space, last))

  @Test fun repeatedLettersAndReturnsAtTheBreakMoveTheOriginalBreak() {
    val editor = PageTextEditor(page)
    editor.replace(1, 1, "a")
    editor.replace(3, 3, "\n\n")
    editor.replace(6, 6, "é🦊e\u0301")
    assertEquals("aaa\n\n\né🦊e\u0301\naa\n", editor.page.value)
    assertEquals(listOf(first.copy(offset = 5), space.copy(offset = 11), last.copy(offset = 14)), editor.page.figures)
    editor.replace(editor.page.value.length, editor.page.value.length, "fine")
    assertEquals(14, editor.page.figures.last().offset)
  }

  @Test fun cutDropsOnlyTheSelectedBreaksEvenWhenTheNextOneLooksIdentical() {
    val editor = PageTextEditor(page)
    editor.replace(3, 6, "")
    assertEquals(listOf(first, last.copy(offset = 3)), editor.page.figures)
    editor.replace(2, 3, "")
    assertEquals(listOf(last.copy(offset = 2)), editor.page.figures)
    editor.replace(0, 3, "")
    assertEquals(PageText(), editor.page)
  }

  @Test fun onlyTheCommonEdgesOfAReplacementRetainTheirFigures() {
    val middle = TextFigure(4, 90, "middle")
    val original = PageText("<a\nx\ny\nb\nc>", figures = listOf(first, middle, last, space.copy(offset = 8)))
    val editor = PageTextEditor(original)
    editor.replace(1, 10, "a\nx\ny\nb\nc")
    assertSame(original, editor.page)
    // The middle LF has the same index, but both of its neighbours were replaced.
    editor.replace(1, 10, "a\nz\né🧪\nb\nc")
    assertEquals("<a\nz\né🧪\nb\nc>", editor.page.value)
    assertEquals(listOf(first, last.copy(offset = 8), space.copy(offset = 10)), editor.page.figures)
  }

  @Test fun explicitPasteNeverImportsBlocksAndReplacesEvenAnIdenticalSelectedBreak() {
    val editor = PageTextEditor(page)
    val bold = TextStyle(bold = true)
    val now = AudioAnchor("live", 45)
    val clip = PageText("\n📷\n", spans = listOf(TextSpan(1, 3, bold)),
      figures = listOf(TextFigure(0, 90, "foreign"), TextFigure(3, 60)))
    editor.select(2)
    assertTrue(editor.paste(clip, now))
    assertEquals(listOf(first.copy(offset = 6), space.copy(offset = 7), last.copy(offset = 10)), editor.page.figures)
    assertEquals(listOf(TextSpan(3, 5, bold)), editor.page.spans)
    assertEquals(listOf(TextAnchor(2, 6, now)), editor.page.anchors)
    editor.select(7, 6)
    assertTrue(editor.paste(clip.slice(0, 1)))
    assertEquals(listOf(space.copy(offset = 7), last.copy(offset = 10)), editor.page.figures)
    assertEquals(7, editor.selectionEnd)
  }

  @Test fun slicesUseHalfOpenUtf16OffsetsIncludingLeadingAndFinalBreaks() {
    val original = page.copy(value = "🦊\n\ne\u0301\n")
    assertSame(original, original.slice(0, 7))
    assertEquals(PageText(), original.slice(2, 2))
    assertTrue(original.slice(0, 2).figures.isEmpty())
    assertEquals(listOf(first.copy(offset = 0)), original.slice(2, 3).figures)
    assertEquals(listOf(space.copy(offset = 0), last.copy(offset = 3)), original.slice(3, 7).figures)
  }

  @Test fun formattingAndAnchorUpdatesKeepBothPicturesAndSpacing() {
    val editor = PageTextEditor(page)
    editor.select(page.value.length, 0)
    editor.toggleBold()
    editor.toggleList(ParagraphList.NUMBERED)
    editor.setAlignment(ParagraphAlignment.CENTER)
    assertEquals(page.figures, editor.page.figures)
    val anchors = listOf(TextAnchor(0, 4, AudioAnchor("old", 20)))
    editor.updateAnchors(anchors)
    editor.clearFormatting()
    assertEquals(page.copy(anchors = anchors), editor.page)
  }

  @Test fun disjointImeEditsAndCompositionShiftFiguresOnceInDocumentOrder() {
    val editor = PageTextEditor(page)
    val batch = PendingTextEdits()
    batch.record(4, 2, 1)
    batch.record(2, 0, 1)
    batch.record(2, 1, 4)
    val now = AudioAnchor("new", 36)
    assertTrue(batch.commit(editor, "aa🧪\n\n\n\nè\n", now))
    assertEquals(listOf(first.copy(offset = 6), space.copy(offset = 7), last.copy(offset = 9)), editor.page.figures)
    assertEquals(listOf(TextAnchor(2, 6, now), TextAnchor(8, 9, now)), editor.page.anchors)
    assertFalse(batch.pending)
  }

  @Test fun adjacentImeChangesKeepTheOriginalReturnAfterAnInsertedReturn() {
    val old = AudioAnchor("old", 50)
    val now = AudioAnchor("new", 100)
    val editor = PageTextEditor(PageText("aa\nb", anchors = listOf(TextAnchor(0, 4, old)), figures = listOf(first)))
    val batch = PendingTextEdits()
    batch.record(2, 0, 1) // Insert a return before the photo.
    batch.record(3, 2, 2) // Recompose the original return and the next letter.
    assertTrue(batch.commit(editor, "aa\n\nB", now))
    assertEquals(listOf(first.copy(offset = 3)), editor.page.figures)
    assertEquals(listOf(TextAnchor(0, 3, old), TextAnchor(3, 5, now)), editor.page.anchors)
  }

  @Test fun overlappingImeChangesKeepTheOriginalReturnAfterAnInsertedReturn() {
    val editor = PageTextEditor(PageText("🦊\nb", figures = listOf(first)))
    val batch = PendingTextEdits()
    batch.record(2, 0, 1)
    batch.record(2, 3, 3)
    assertTrue(batch.commit(editor, "🦊\n\nB"))
    assertEquals(listOf(first.copy(offset = 3)), editor.page.figures)
  }

  @Test fun adjacentImeChangesCanDeleteOneBreakAndRetainTheNextAsACommonPrefix() {
    val editor = PageTextEditor(page)
    val batch = PendingTextEdits()
    batch.record(2, 1, 0)
    batch.record(2, 3, 2)
    assertTrue(batch.commit(editor, "aa\nè\n"))
    assertEquals(listOf(space.copy(offset = 2), last.copy(offset = 4)), editor.page.figures)
  }

  @Test fun manyAdjacentCorrectionsPreserveEachCommonSuffixAndOneRecordingRange() {
    val lines = 256
    val figures = List(lines) { TextFigure(it * 2 + 1, 50, "photo_$it") }
    val editor = PageTextEditor(PageText("a\n".repeat(lines), figures = figures))
    val batch = PendingTextEdits()
    for (i in lines - 1 downTo 0) batch.record(i * 2, 2, 3)
    val text = "🦊\n".repeat(lines)
    val now = AudioAnchor("new", 35)
    assertTrue(batch.commit(editor, text, now))
    assertEquals(figures.mapIndexed { i, figure -> figure.copy(offset = i * 3 + 2) }, editor.page.figures)
    assertEquals(listOf(TextAnchor(0, text.length - 1, now)), editor.page.anchors)
  }

  @Test fun invalidOrCancelledCompositionLeavesTheOriginalFiguresIntact() {
    val editor = PageTextEditor(page)
    val batch = PendingTextEdits()
    batch.record(0, 0, 1)
    batch.record(7, 0, 1)
    assertFalse(batch.commit(editor, "xaa\n\naa\uD800\n"))
    assertSame(page, editor.page)
    batch.record(0, 4, 1)
    batch.record(0, 1, 4)
    assertTrue(batch.commit(editor, page.value))
    assertSame(page, editor.page)
  }
}
