package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class KeyboardEditTest {
  private val bold = TextStyle(bold = true)
  private val italic = TextStyle(italic = true)
  private val underline = TextStyle(underline = true)
  private val time = AudioAnchor("part", 80L, 119L)

  @Test fun anUnchangedReconfirmationRetainsTheSelectedStyleOnlyAtTheSameCaret() {
    val editor = PageTextEditor(PageText("ab"))
    editor.select(2)
    editor.toggleBold()
    val pending = PendingTextEdits()
    pending.record(0, 2, 2)
    assertTrue(pending.commit(editor, "ab", time))
    assertTrue(editor.formatting.style.bold)
    assertTrue(editor.page.anchors.isEmpty())
    editor.select(0)
    assertFalse(editor.formatting.style.bold)
  }

  @Test fun twoReplacementsKeepTheirOwnStylesAndOneAudioInterval() {
    val original = PageText("ab", listOf(TextSpan(0, 1, bold), TextSpan(1, 2, italic)))
    val editor = PageTextEditor(original)
    val pending = PendingTextEdits()
    pending.record(0, 1, 1)
    pending.record(1, 1, 1)
    assertTrue(pending.commit(editor, "AB", time))
    assertEquals(original.spans, editor.page.spans)
    assertEquals(listOf(TextAnchor(0, 2, time)), editor.page.anchors)
  }

  @Test fun anAdjacentCorrectionCanGrowInBothDirectionsAndStartAfterAnEarlierEdit() {
    for (backwards in listOf(false, true)) {
      val editor = PageTextEditor(PageText("z ab!", listOf(
        TextSpan(2, 3, bold), TextSpan(3, 4, italic), TextSpan(4, 5, underline),
      )))
      val pending = PendingTextEdits()
      pending.record(0, 1, 2)
      if (backwards) pending.record(4, 1, 3)
      pending.record(3, 1, 2)
      if (!backwards) pending.record(5, 1, 3)
      assertTrue(pending.commit(editor, "ZZ AABBB!", time))
      assertEquals(listOf(TextSpan(3, 5, bold), TextSpan(5, 8, italic), TextSpan(8, 9, underline)), editor.page.spans)
      assertEquals(listOf(TextAnchor(0, 2, time), TextAnchor(3, 8, time)), editor.page.anchors)
    }
  }

  @Test fun unchangedPartsInsideAdjacentCorrectionsKeepTheirOwnRuns() {
    val original = PageText("abcd", listOf(TextSpan(0, 1, bold), TextSpan(1, 2, italic), TextSpan(2, 3, underline)))
    val editor = PageTextEditor(original)
    val pending = PendingTextEdits()
    pending.record(0, 1, 1)
    pending.record(1, 2, 2)
    pending.record(3, 1, 1)
    assertTrue(pending.commit(editor, "AbCD", time))
    assertEquals(original.spans, editor.page.spans)
    assertEquals(listOf(TextAnchor(0, 4, time)), editor.page.anchors)
  }

  @Test fun anInterimBoundaryInASurrogatePairNeverSplitsItsStyle() {
    val original = PageText("🙂a", listOf(TextSpan(0, 2, bold), TextSpan(2, 3, italic)))
    val editor = PageTextEditor(original)
    val pending = PendingTextEdits()
    repeat(3) { pending.record(it, 1, 1) }
    assertTrue(pending.commit(editor, "😊A", time))
    assertEquals(original.spans, editor.page.spans)
    assertEquals(listOf(TextAnchor(0, 3, time)), editor.page.anchors)
  }

  @Test fun correctionsOfNeighbouringWordsMatchTheirSeparateCharacterFormatting() {
    val random = kotlin.random.Random(90447)
    val formats = listOf(bold, italic, underline, TextStyle(color = 0xff335577.toInt()), TextStyle())
    repeat(400) {
      val words = List(random.nextInt(2, 8)) { "abcdef".take(random.nextInt(1, 7)) }
      val value = words.joinToString("")
      val runs = value.indices.mapNotNull { i ->
        val style = formats.random(random)
        if (style == TextStyle()) null else TextSpan(i, i + 1, style)
      }
      val original = PageText(value, runs)
      val batch = PageTextEditor(original)
      val separate = PageTextEditor(original)
      val edits = PendingTextEdits()
      var offset = 0
      for (word in words) {
        val replacement = when (random.nextInt(5)) {
          0 -> "X$word"
          1 -> "${word}Y"
          2 -> word
          3 -> word.replaceRange(0, 1, "📝")
          else -> "Δ"
        }
        edits.record(offset, word.length, replacement.length)
        separate.replace(offset, offset + word.length, replacement)
        offset += replacement.length
      }
      assertTrue(edits.commit(batch, separate.page.value))
      assertEquals("round=$it, edits=$words", separate.runs, batch.runs)
    }
  }

  @Test fun ordinaryTypingCanSkipLinksAndPossiblyAffectedCandidatesCannot() {
    fun check(text: String, start: Int, removed: Int, inserted: String, expected: Boolean) {
      val edits = PendingTextEdits()
      edits.record(start, removed, inserted.length)
      assertEquals(expected, edits.needsLinkScan(text, text.replaceRange(start, start + removed, inserted)))
    }
    check("https://example.org/a parola altra", 24, 1, "z", false)
    check("📝 con parole mailto:user@example.org", 5, 0, "a", false)
    check("https//example.org/a", 5, 0, ":", true)
    check("foo https://example.org/a", 3, 1, "", true)
    check("https://example.org/a", 0, 1, "a", true)
    check("abc", 1, 0, "mailto:studente@example.it", true)
    check("x".repeat(256), 80, 1, "y", false)
    check("x".repeat(257), 80, 1, "y", true)
    val pending = PendingTextEdits()
    pending.record(0, 1, 1)
    pending.record(2, 1, 1)
    assertTrue(pending.needsLinkScan("abc", "ABC"))
  }

  @Test fun repeatedClosingPunctuationPreservesOnlyBalancedParentheses() {
    val base = "https://example.org/a(b(c)d)"
    val text = base + ").".repeat(10_000) + " anche mailto:user@example.org."
    val links = TextLinks.find(text)
    assertEquals(2, links.size)
    assertEquals(base, links.first().url)
    assertEquals("mailto:user@example.org", links.last().url)
  }

  @Test fun aStyleElsewhereOnThePageDoesNotChangeTheResultOfACorrection() {
    for (elsewhere in listOf(emptyList(), listOf(TextSpan(3, 4, italic)))) {
      val editor = PageTextEditor(PageText("ab c", elsewhere))
      editor.toggleBold()
      val pending = PendingTextEdits()
      pending.record(0, 1, 1)
      pending.record(1, 1, 1)
      assertTrue(pending.commit(editor, "AB c"))
      assertEquals(PageText("AB c", elsewhere), editor.page)
    }
  }

  @Test fun noStyleBoundaryCanBisectAnOldOrANewSurrogatePair() {
    for ((old, text) in listOf("ab" to "🙂", "a🙂" to "XY")) {
      val editor = PageTextEditor(PageText(old, listOf(TextSpan(0, 1, bold), TextSpan(1, old.length, italic))))
      val pending = PendingTextEdits()
      pending.record(0, old.length - 1, 1)
      pending.record(1, 1, 1)
      assertTrue(pending.commit(editor, text))
      assertEquals(PageText(text, listOf(TextSpan(0, 2, bold))), editor.page)
    }
  }

  @Test fun adjacentPartialReconfirmationsDuringDeletionsNeverCreateNewRecordingTimes() {
    val editor = PageTextEditor(PageText("axbycz"))
    val batch = PendingTextEdits()
    repeat(3) { batch.record(it, 2, 1) }
    assertTrue(batch.commit(editor, "abc", time))
    assertEquals(PageText("abc"), editor.page)
  }
}
