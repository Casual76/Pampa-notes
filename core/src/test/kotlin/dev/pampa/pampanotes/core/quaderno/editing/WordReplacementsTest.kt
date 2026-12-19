package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.replaceWords
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class WordReplacementsTest {
  private val bold = TextStyle(bold = true)
  private val italic = TextStyle(italic = true)
  private val timing = AudioAnchor("track", 1350)
  private val words = listOf("luce", "Luce", "lùce", "lu", "e", "é", "e\u0301", "𐐒", "🙂", "👩‍🔬", "漢")
  private val replacements = words + listOf("", "fotone", "luce!", "!luce", "Alex\n", "a\nb", "\n")
  private val paragraph = ParagraphStyle(indent = 1, list = ParagraphList.BULLET)

  private fun compare(page: PageText, ranges: List<IntRange>, replacement: String) {
    val editor = PageTextEditor(page)
    for (match in ranges.asReversed()) editor.replace(match.first, match.last + 1, replacement)
    val result = page.replaceWords(ranges, replacement)
    if (editor.page != result) assertEquals("ranges=$ranges, replacement=$replacement, source=$page", editor.page, result)
  }

  @Test fun prefixSuffixAndDeletedWordsSplitOnlyTheRightAudioFragments() {
    val ranges = listOf(0..3, 5..8, 10..13)
    val page = PageText("luce luce luce",
      spans = listOf(TextSpan(1, 13, bold), TextSpan(3, 11, italic)),
      anchors = listOf(TextAnchor(10, 14, timing), TextAnchor(1, 13, AudioAnchor("track", 350)),
        TextAnchor(0, 14, AudioAnchor("track", 700)), TextAnchor(4, 10, timing)))
    for (replacement in replacements + listOf("lUce", "lu", "ce", "luuce", "le")) {
      compare(page, ranges, replacement)
    }
  }

  @Test fun distinctWordStylesAndMarkersAgreeWithIndividualCorrections() {
    val r = Random(519)
    repeat(350) {
      val ranges = ArrayList<IntRange>()
      val lines = mutableListOf(0)
      val boundaries = mutableListOf(0)
      val figures = ArrayList<TextFigure>()
      val tables = ArrayList<TextTable>()
      val text = buildString {
        repeat(r.nextInt(2, 15)) {
          val start = length
          val word = words.random(r)
          for (ch in word) {
            append(ch)
            if (!ch.isHighSurrogate()) boundaries.add(length)
          }
          ranges.add(start until length)
          when (r.nextInt(6)) {
            0, 1 -> {
              if (r.nextBoolean()) figures.add(TextFigure(length, 128))
              else tables.add(TextTable("t$length", length, listOf(listOf("45"))))
              append('\n')
              lines.add(length)
            }
            2 -> append(' ')
            else -> Unit
          }
          if (length != boundaries.last()) boundaries.add(length)
        }
      }
      fun interval(): Pair<Int, Int> {
        val i = r.nextInt(boundaries.lastIndex)
        return boundaries[i] to boundaries[r.nextInt(i + 1, boundaries.size)]
      }
      val page = PageText(
        text,
        spans = List(r.nextInt(12)) {
          val (start, end) = interval()
          TextSpan(start, end, if (r.nextBoolean()) bold else italic)
        },
        anchors = List(r.nextInt(12)) {
          val (start, end) = interval()
          TextAnchor(start, end, AudioAnchor("track", it * 100L))
        },
        paragraphs = lines.filter { r.nextBoolean() }.map { ParagraphSpan(it, paragraph) },
        figures = figures, tables = tables,
      )
      compare(page, ranges, replacements.random(r))
    }
  }

  @Test fun fiveHundredChangesRemainOnePageOfTextWithEachStyleAndTime() {
    val unit = "luce" + "a".repeat(396)
    val page = PageText(unit.repeat(500),
      spans = List(500) { TextSpan(it * 400, it * 400 + 4, if (it % 2 == 0) bold else italic) },
      anchors = List(500) { TextAnchor(it * 400 + 4, it * 400 + 40, AudioAnchor("track", it * 50L)) })
    val changed = requireNotNull(page.replaceWords(List(500) { it * 400 until it * 400 + 4 }, "fotone"))
    assertEquals(("fotone" + "a".repeat(396)).repeat(500), changed.value)
    assertEquals(500, changed.spans.size)
    assertEquals(500, changed.anchors.size)
    for (i in 0 until 500) {
      assertEquals(TextSpan(i * 402, i * 402 + 6, if (i % 2 == 0) bold else italic), changed.spans[i])
      assertEquals(TextAnchor(i * 402 + 6, i * 402 + 42, AudioAnchor("track", i * 50L)), changed.anchors[i])
    }
  }

  @Test fun splitMergeAndAdjacentChangesKeepTheSameListsAndParagraphStyles() {
    val r = Random(107)
    val raw = listOf("lu", "\n", "a", "\n", "\n", "C", "🙂", "\n", "b", "c", "\n")
    repeat(220) {
      val words = List(r.nextInt(8, 24)) { raw.random(r) }
      val input = words.joinToString("")
      val paragraphs = (0..input.length).filter { (it == 0 || input[it - 1] == '\n') && r.nextBoolean() }.map {
        ParagraphSpan(it, ParagraphStyle(list = ParagraphList.CHECKLIST, checked = r.nextBoolean(),
          quote = r.nextBoolean(), indent = r.nextInt(3)))
      }
      val page = PageText(input, paragraphs = paragraphs)
      val ranges = ArrayList<IntRange>()
      var i = 0
      var cursor = 0
      while (i < words.size) {
        val start = cursor
        val end = minOf(words.size, i + r.nextInt(1, 4))
        while (i < end) cursor += words[i++].length
        if (r.nextInt(4) != 0) ranges.add(start until cursor)
      }
      if (ranges.size > 1) compare(page, ranges, listOf("a", "", "a\nb", "\n", "\n\n", "a\n", "\nb").random(r))
    }
  }
}
