package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PageTextEditorTest {
  private val bold = TextStyle(bold = true)
  private val red = TextStyle(color = 0xffc00000.toInt())
  private val audio = AudioAnchor("part", 250, 600)
  private val page = PageText(
    "abcdef",
    listOf(TextSpan(0, 2, bold), TextSpan(3, 6, red)),
    listOf(TextAnchor(0, 2, audio), TextAnchor(3, 6, audio.copy(startMs = 500))),
  )

  @Test fun typingAtEdgesInheritsThePrecedingStyleButNeverInventsAudio() {
    val editor = PageTextEditor(page)
    editor.replace(2, 2, "🦊")
    assertEquals("ab🦊cdef", editor.page.value)
    assertEquals(listOf(TextSpan(0, 4, bold), TextSpan(5, 8, red)), editor.page.spans)
    assertEquals(listOf(page.anchors.first(), TextAnchor(5, 8, page.anchors.last().audio)), editor.page.anchors)
    editor.replace(0, 0, "X")
    assertEquals(TextSpan(0, 5, bold), editor.page.spans.first())
    assertEquals(TextAnchor(1, 3, audio), editor.page.anchors.first())
  }

  @Test fun insertionInsideAnAnchorKeepsBothOriginalPiecesAndTheirTiming() {
    val editor = PageTextEditor(page)
    editor.select(1)
    editor.format { red }
    editor.replace(1, 1, "zz")
    assertEquals(listOf(TextSpan(0, 1, bold), TextSpan(1, 3, red), TextSpan(3, 4, bold),
      TextSpan(5, 8, red)), editor.page.spans)
    assertEquals(listOf(TextAnchor(0, 1, audio), TextAnchor(3, 4, audio),
      TextAnchor(5, 8, page.anchors.last().audio)), editor.page.anchors)
  }

  @Test fun deletionClipsRemovesAndShiftsAnchorsAndJoinsAdjacentEqualStyles() {
    val all = TextAnchor(0, 6, audio)
    val editor = PageTextEditor(page.copy(
      spans = listOf(TextSpan(0, 2, bold), TextSpan(3, 6, bold)),
      anchors = listOf(all, TextAnchor(1, 3, audio), TextAnchor(4, 6, audio)),
    ))
    editor.replace(1, 4, "")
    assertEquals(PageText("aef", listOf(TextSpan(0, 3, bold)),
      listOf(TextAnchor(0, 3, audio), TextAnchor(1, 3, audio))), editor.page)
    editor.replace(0, 3, "")
    assertEquals(PageText(), editor.page)
  }

  @Test fun replacementUsesFirstSelectedStyleAndPreservesBothUnchangedSides() {
    val editor = PageTextEditor(page)
    editor.select(5, 1)
    editor.replace(1, 5, "λ\n")
    assertEquals(PageText("aλ\nf", listOf(TextSpan(0, 3, bold), TextSpan(3, 4, red)),
      listOf(TextAnchor(0, 1, audio), TextAnchor(3, 4, page.anchors.last().audio))), editor.page)
    assertEquals(TextFormatting(bold), editor.formatting)
  }

  @Test fun composingTheSameWordDoesNotEraseAnchorsOrMixedStyles() {
    val editor = PageTextEditor(page)
    editor.replace(0, 6, page.value)
    assertSame(page, editor.page)
    editor.replace(0, 6, "abCdef")
    assertEquals(page.copy(value = "abCdef"), editor.page)
  }

  @Test fun aCollapsedCommandPersistsThroughTypingButMovingTheCursorResetsIt() {
    val editor = PageTextEditor()
    editor.toggleBold()
    editor.format { it.copy(underline = true, fontSize = 31.5f) }
    val chosen = bold.copy(underline = true, fontSize = 31.5f)
    assertEquals(PageText(), editor.page)
    assertEquals(TextFormatting(chosen), editor.formatting)
    editor.replace(0, 0, "א")
    editor.select(1)
    editor.replace(1, 1, "ב")
    assertEquals(listOf(TextSpan(0, 2, chosen)), editor.page.spans)
    editor.toggleBold()
    editor.select(0)
    assertEquals(TextFormatting(chosen), editor.formatting)
  }

  @Test fun mixedFormattingIncludesPlainGapsAndTogglesOnlyTheRequestedProperty() {
    val editor = PageTextEditor(page)
    editor.select(6, 0)
    assertEquals(setOf(TextAttribute.BOLD, TextAttribute.COLOR), editor.formatting.mixed)
    editor.toggleBold()
    assertEquals(listOf(TextSpan(0, 3, bold), TextSpan(3, 6, red.copy(bold = true))), editor.page.spans)
    assertEquals(setOf(TextAttribute.COLOR), editor.formatting.mixed)
    editor.toggleBold()
    assertEquals(listOf(TextSpan(3, 6, red)), editor.page.spans)
    assertSame(page.anchors, editor.page.anchors)
  }

  @Test fun formattingSplitsRunsAndCanResetNullablePropertiesIndependently() {
    val editor = PageTextEditor(page)
    editor.select(1, 4)
    editor.format { it.copy(fontSize = 40f, highlight = 123, color = null) }
    assertEquals(listOf(TextSpan(0, 1, bold), TextSpan(1, 2, bold.copy(fontSize = 40f, highlight = 123)),
      TextSpan(2, 4, TextStyle(fontSize = 40f, highlight = 123)), TextSpan(4, 6, red)), editor.page.spans)
    editor.format { TextStyle() }
    assertEquals(listOf(TextSpan(0, 1, bold), TextSpan(4, 6, red)), editor.page.spans)
    assertThrows(IllegalArgumentException::class.java) { editor.format { it.copy(fontSize = Float.NaN) } }
  }

  @Test fun importedOverlappingRunsRetainIndependentAttributes() {
    val editor = PageTextEditor(PageText("flow", listOf(TextSpan(1, 4, red), TextSpan(0, 3, bold))))
    editor.select(2)
    assertEquals(TextFormatting(red.copy(bold = true)), editor.formatting)
    editor.select(0, 4)
    editor.toggleItalic()
    assertEquals(listOf(TextSpan(0, 1, bold.copy(italic = true)),
      TextSpan(1, 3, red.copy(italic = true, bold = true)), TextSpan(3, 4, red.copy(italic = true))),
      editor.page.spans)
  }

  @Test fun selectionFormattingCoversWholeAccentsAndSurrogatesInBothDirections() {
    val editor = PageTextEditor(PageText("xe\u0301🧪y"))
    editor.select(4, 2)
    editor.toggleUnderline()
    assertEquals(listOf(TextSpan(1, 5, TextStyle(underline = true))), editor.page.spans)
    editor.select(4)
    assertEquals(5, editor.selectionEnd)
    assertEquals(5, editor.selectionStart)
  }

  @Test fun replacementNeverSplitsTwoEmojiWithTheSameHighSurrogate() {
    val editor = PageTextEditor(PageText("🧪x", listOf(TextSpan(0, 2, bold)), listOf(TextAnchor(0, 2, audio))))
    editor.replace(0, 2, "🧡")
    assertEquals(PageText("🧡x", listOf(TextSpan(0, 2, bold))), editor.page)
    assertThrows(IllegalArgumentException::class.java) { editor.replace(1, 2, "y") }
    assertThrows(IllegalArgumentException::class.java) { editor.replace(0, 0, "\uD800") }
  }

  @Test fun darkPaperSwapsPureInkOnlyAndPreservesOpacity() {
    assertEquals(0x66ffffff, visibleTextColor(0x66000000, dark = true))
    assertEquals(0x66000000, visibleTextColor(0x66ffffff, dark = true))
    assertEquals(0xff010101.toInt(), visibleTextColor(0xff010101.toInt(), dark = true))
    assertEquals(0xff000000.toInt(), visibleTextColor(0xff000000.toInt(), dark = false))
  }

  @Test fun provisionalChangesAreCommittedOnceAtTheExactOffsetEvenForRepeatedLetters() {
    val editor = PageTextEditor(PageText("aaaa", anchors = listOf(TextAnchor(0, 4, audio))))
    val edits = PendingTextEdits()
    edits.record(1, 0, 1)
    edits.record(1, 1, 3)
    edits.record(1, 3, 1)
    edits.commit(editor, "aaaaa")
    assertEquals(listOf(TextAnchor(0, 1, audio), TextAnchor(2, 5, audio)), editor.page.anchors)
    assertFalse(edits.pending)
  }

  @Test fun cancellingCompositionPreservesTheOriginalDocumentAndItsStyles() {
    val editor = PageTextEditor(page)
    val edits = PendingTextEdits()
    edits.record(0, 3, 1)
    edits.record(0, 1, 3)
    edits.commit(editor, page.value)
    assertSame(page, editor.page)
    editor.select(2)
    editor.toggleStrike()
    edits.record(2, 0, 3)
    edits.record(2, 3, 0)
    edits.commit(editor, page.value)
    assertTrue(editor.formatting.style.strike)
  }

  @Test fun disjointChangesWithinOneBatchPreserveTheMiddleOfTheText() {
    val editor = PageTextEditor(page)
    val edits = PendingTextEdits()
    edits.record(5, 1, 0)
    edits.record(0, 1, 2)
    edits.commit(editor, "📝bcde")
    assertEquals(PageText("📝bcde", listOf(TextSpan(0, 3, bold), TextSpan(4, 6, red)),
      listOf(TextAnchor(2, 3, audio), TextAnchor(4, 6, page.anchors.last().audio))), editor.page)
  }

  @Test fun changesThatGrowAcrossProvisionalRangesAreMergedInDocumentCoordinates() {
    val editor = PageTextEditor(page)
    val edits = PendingTextEdits()
    edits.record(0, 1, 2)
    edits.record(5, 1, 3)
    edits.record(1, 6, 1)
    edits.commit(editor, "pxqf")
    assertEquals("pxqf", editor.page.value)
    assertEquals(listOf(TextAnchor(3, 4, page.anchors.last().audio)), editor.page.anchors)
  }

  @Test fun aBatchCanTemporarilySplitAnEmojiButCannotPublishALoneSurrogate() {
    val original = PageText("a🦊z")
    val editor = PageTextEditor(original)
    val edits = PendingTextEdits()
    edits.record(2, 1, 0)
    assertFalse(edits.commit(editor, "a\uD83Ez"))
    assertSame(original, editor.page)
    edits.record(2, 1, 0)
    edits.record(2, 0, 1)
    assertTrue(edits.commit(editor, "a🧪z"))
    assertEquals("a🧪z", editor.page.value)
  }

  @Test fun aMalformedFinalChangeDoesNotPartiallyPublishAnEarlierChange() {
    val editor = PageTextEditor(page)
    val edits = PendingTextEdits()
    edits.record(0, 0, 1)
    edits.record(7, 0, 1)
    assertFalse(edits.commit(editor, "Xabcdef\uD800"))
    assertSame(page, editor.page)
    assertFalse(edits.pending)
  }

  @Test fun randomBatchesAgreeWithTheEditableAndAlwaysLeaveValidRanges() {
    val random = Random(812)
    repeat(250) {
      val editor = PageTextEditor(page)
      val edits = PendingTextEdits()
      val buffer = StringBuilder(page.value)
      repeat(12) {
        val start = random.nextInt(buffer.length + 1)
        val end = random.nextInt(start, buffer.length + 1)
        val inserted = "123".take(random.nextInt(4))
        edits.record(start, end - start, inserted.length)
        buffer.replace(start, end, inserted)
      }
      assertTrue(edits.commit(editor, buffer))
      assertEquals(buffer.toString(), editor.page.value)
      editor.page.spans.forEach { assertTrue(it.start in 0 until it.end && it.end <= buffer.length) }
      editor.page.spans.zipWithNext().forEach { (a, b) -> assertTrue(a.end <= b.start) }
      editor.page.anchors.forEach { assertTrue(it.start in 0 until it.end && it.end <= buffer.length) }
    }
  }
}
