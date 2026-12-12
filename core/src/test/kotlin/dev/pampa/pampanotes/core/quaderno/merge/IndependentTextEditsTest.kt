package dev.pampa.pampanotes.core.quaderno.merge

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IndependentTextEditsTest {
  private val bold = TextStyle(bold = true)
  private val red = TextStyle(color = 0xffc00000.toInt())
  private val audio = AudioAnchor("part", 10, 20)

  private fun checkBoth(base: PageText, first: PageText, second: PageText, expected: PageText?) {
    assertEquals(expected, mergeIndependentText(base, first, second))
    assertEquals(expected, mergeIndependentText(base, second, first))
  }

  @Test fun correctionsPreserveExactUnicodeWhitespaceAndLineBreaks() {
    val middle = "  \tè e\u0301\n\nשלום  "
    checkBoth(PageText("😃${middle}uno"), PageText("😎${middle}uno"),
      PageText("😃${middle}due!"), PageText("😎${middle}due!"))
  }

  @Test fun anInsertionDoesNotRecreateTextDeletedElsewhere() {
    checkBoth(PageText("abc|def"), PageText("a|def"), PageText("abc|d🍎ef"), PageText("a|d🍎ef"))
    checkBoth(PageText("abc|def"), PageText("a|def"), PageText("abc|f"), PageText("a|f"))
  }

  @Test fun insertionsReplacementsAndDeletionsKeepAContinuousStyleAndAnUntouchedAnchor() {
    fun page(left: String, right: String): PageText {
      val value = "$left|$right"
      return PageText(value, listOf(TextSpan(0, value.length, bold)),
        listOf(TextAnchor(left.length, left.length + 1, audio)))
    }
    for (left in listOf("", "X", "a🪁b")) for (right in listOf("", "Y", "c🍎d")) {
      checkBoth(page("ab", "cd"), page(left, "cd"), page("ab", right), page(left, right))
    }
  }

  @Test fun styledTimedInsertionsSplitExistingAudioAndShiftParagraphsAndFigures() {
    val line = ParagraphSpan(3, ParagraphStyle(list = ParagraphList.NUMBERED), numberStart = 5, rtl = true)
    val figure = TextFigure(2, 20, "photo")
    val early = AudioAnchor("one", 1, 3)
    val late = AudioAnchor("two", 4, 7)
    val base = PageText("ab\ncd", anchors = listOf(TextAnchor(0, 5, audio)),
      paragraphs = listOf(line), figures = listOf(figure))
    val first = PageText("a🐢b\ncd", listOf(TextSpan(1, 3, bold)),
      listOf(TextAnchor(0, 1, audio), TextAnchor(1, 3, early), TextAnchor(3, 7, audio)),
      listOf(line.copy(start = 5)), listOf(figure.copy(offset = 4)))
    val second = base.copy(value = "ab\ncXd", spans = listOf(TextSpan(4, 5, red)),
      anchors = listOf(TextAnchor(0, 4, audio), TextAnchor(4, 5, late), TextAnchor(5, 6, audio)))
    checkBoth(base, first, second, first.copy(value = "a🐢b\ncXd",
      spans = listOf(TextSpan(1, 3, bold), TextSpan(6, 7, red)),
      anchors = listOf(TextAnchor(0, 1, audio), TextAnchor(1, 3, early), TextAnchor(3, 6, audio),
        TextAnchor(6, 7, late), TextAnchor(7, 8, audio))))
  }

  @Test fun overlappingAndTouchingChangesHaveNoSafeOrder() {
    val base = PageText("abc")
    checkBoth(base, PageText("axc"), PageText("ayc"), null)
    checkBoth(base, PageText("aXbc"), PageText("aYbc"), null)
    checkBoth(base, PageText("ab"), PageText("abcd"), null)
    checkBoth(base, PageText("a"), PageText("abXc"), null)
    checkBoth(base, PageText("XbY"), PageText("aZc"), null)
  }

  @Test fun ambiguousPlacementIsNotResolvedByGreedyPrefixMatching() {
    for (unit in listOf("a", "ab", " ", "\n", "🪁")) {
      val twice = unit + unit
      checkBoth(PageText("A${twice}B"), PageText("A${unit}B"), PageText("AX${twice}B"), null)
      checkBoth(PageText("A${twice}B"), PageText("A$unit${twice}B"), PageText("AX${twice}B"), null)
    }
  }

  @Test fun neitherHalfOfOneGraphemeCanBeEditedIndependently() {
    checkBoth(PageText("👩‍💻"), PageText("👨‍💻"), PageText("👩‍🔬"), null)
    checkBoth(PageText("a\u0301bc"), PageText("a\u0300bc"), PageText("a\u0301bX"), null)
    checkBoth(PageText("abc"), PageText("\ud800bc"), PageText("abX"), null)
  }

  @Test fun changesInsideAnEmojiSequenceAreAmbiguousEvenOnOlderRuntimes() {
    checkBoth(PageText("👍🏻 x"), PageText("👍🏿 x"), PageText("👍🏻 y"), null)
    checkBoth(PageText("🇮🇹 x"), PageText("🇮🇳 x"), PageText("🇮🇹 y"), null)
    checkBoth(PageText("axb"), PageText("a\u0301xb"), PageText("axZ"), null)
  }

  @Test fun changingUnrelatedMetadataOrOnlyFormattingRequiresAnExplicitChoice() {
    val base = PageText("abc", listOf(TextSpan(1, 2, bold)), listOf(TextAnchor(1, 2, audio)))
    val a = base.copy(value = "Xbc")
    val b = base.copy(value = "abY")
    checkBoth(base, a, b, base.copy(value = "XbY"))
    checkBoth(base, a.copy(spans = emptyList()), b.copy(spans = listOf(TextSpan(1, 2, red))), null)
    checkBoth(base, a.copy(anchors = emptyList()), b, null)
    checkBoth(base, a, b.copy(anchors = listOf(TextAnchor(1, 2, audio.copy(endMs = 30)))), null)
    checkBoth(base, a, b.copy(paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(indent = 1)))), null)
    checkBoth(base, base.copy(spans = emptyList()), b, null)
  }

  @Test fun aPhotoOrItsSpacingCannotBeRemovedOrReassigned() {
    val figure = TextFigure(1, 25, "photo")
    val base = PageText("a\nbc", figures = listOf(figure))
    val tail = base.copy(value = "a\nbX")
    checkBoth(base, PageText("abc"), tail, null)
    checkBoth(base, PageText("A\nbc", figures = listOf(figure.copy(imageId = null))), tail, null)
    checkBoth(PageText("a\nbc"), PageText("A\nbc"), tail, null)
  }

  @Test fun longUnchangedMiddleNeedsNoEditDistanceMatrix() {
    val middle = "è🚲\n".repeat(100_000)
    val base = PageText(middle)
    val first = PageText("[$middle")
    val second = PageText("$middle]")
    val expected = PageText("[$middle]")
    assertTrue(mergeIndependentText(base, first, second) == expected)
    assertTrue(mergeIndependentText(base, second, first) == expected)
  }
}
