package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class WordRhythmTest {
  private val photo = PageImage(id = "photo", asset = Asset("a".repeat(64), 100, "image/png"),
    left = 80f, top = 1700f, width = 300f, height = 180f)

  private fun paragraphs(page: NotePage): List<Element> {
    val note = NotebookDocument(pages = listOf(page))
    note.validate()
    val xml = StringWriter().apply { document(note, NotebookWord.regions(note)) }
    return DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
      .newDocumentBuilder().parse(xml.toString().byteInputStream()).documentElement.tags("p")
  }

  private fun Element.tags(name: String): List<Element> {
    val nodes = getElementsByTagNameNS(W, name)
    return List(nodes.length) { nodes.item(it) as Element }
  }

  private fun Element.text() = tags("t").joinToString("") { it.textContent }
  private fun twips(size: Int) = (size * (11906f / 1080)).roundToInt().toString()

  @Test fun quotesFollowWritingDirectionIndependentlyOfAlignmentAndListMarkers() {
    val lines = listOf("Luce & caffè 💡", "אור", "ABC", "Fine")
    val value = lines.joinToString("\n")
    val numbered = ParagraphStyle(alignment = ParagraphAlignment.END, list = ParagraphList.NUMBERED,
      lineSpacing = 150, quote = true)
    val text = PageText(value, spans = listOf(TextSpan(0, 4, TextStyle(italic = true))),
      paragraphs = listOf(
        ParagraphSpan(0, ParagraphStyle(lineSpacing = 115, quote = true)),
        ParagraphSpan(value.indexOf("אור"), numbered, numberStart = 12),
        ParagraphSpan(value.indexOf("ABC"), numbered.copy(lineSpacing = 200), continuation = true, rtl = true),
      ))
    val rows = paragraphs(NotePage(text = text))
    assertEquals(listOf(lines[0], "12.אור", "ABC", "Fine"), rows.map { it.text() })
    assertEquals(1, rows[0].tags("i").size)
    assertEquals(1, rows.sumOf { it.tags("tab").size })
    assertEquals(listOf(0, 1, 1, 0), rows.map { it.tags("bidi").size })
    for ((i, side) in listOf("left", "right", "right").withIndex()) {
      val border = rows[i].tags("pBdr").single().tags("*").single()
      assertEquals(side, border.localName)
      assertEquals("single", border.getAttributeNS(W, "val"))
      val indent = rows[i].tags("ind").single()
      assertEquals(twips(if (i == 0) 32 else 32 + 60), indent.getAttributeNS(W, side))
      assertEquals(if (i == 1) twips(60) else "", indent.getAttributeNS(W, "hanging"))
      assertEquals("left", rows[i].tags("jc").single().getAttributeNS(W, "val"))
      val spacing = rows[i].tags("spacing").single()
      assertEquals(listOf("276", "360", "480")[i], spacing.getAttributeNS(W, "line"))
      assertEquals("auto", spacing.getAttributeNS(W, "lineRule"))
    }
    assertTrue(rows.last().tags("pBdr").isEmpty())
    assertTrue(rows.last().tags("spacing").isEmpty())
  }

  @Test fun singleSpacingStillInheritsNormalAndKeepsPhotoSpacingAlone() {
    val text = PageText("A\nB\nC", paragraphs = listOf(
      ParagraphSpan(0, ParagraphStyle(indent = 1)),
      ParagraphSpan(2, ParagraphStyle(quote = true)),
    ), figures = listOf(TextFigure(1, 204)))
    val rows = paragraphs(NotePage(text = text))
    val spacing = rows.first().tags("spacing").single()
    assertEquals(twips(204), spacing.getAttributeNS(W, "after"))
    assertEquals(1, spacing.attributes.length)
    assertTrue(rows.first().tags("pBdr").isEmpty())
    assertTrue(rows.drop(1).all { it.tags("spacing").isEmpty() })
    assertEquals(1, rows[1].tags("pBdr").size)
  }

  @Test fun photoContinuationAndNextGapShareOneSpacingWithTheRtlCaption() {
    val value = "Titolo\r\nאור\nFine"
    val text = PageText(value,
      spans = listOf(TextSpan(0, 6, TextStyle(fontSize = 48f))),
      paragraphs = listOf(
        ParagraphSpan(0, ParagraphStyle(lineSpacing = 150)),
        ParagraphSpan(value.indexOf("אור"), ParagraphStyle(lineSpacing = 115, quote = true)),
      ),
      figures = listOf(TextFigure(value.indexOf('\n'), 1700, photo.id), TextFigure(value.lastIndexOf('\n'), 200)))
    val rows = paragraphs(NotePage(height = 2400f, text = text, images = listOf(photo.copy(top = 170f, height = 1668f))))
    assertEquals(listOf("Titolo", "אור", "Fine"), rows.map { it.text() })
    assertEquals(listOf(1, 1, 0), rows.map { it.tags("drawing").size })
    val first = rows.first().tags("spacing").single()
    assertEquals("360", first.getAttributeNS(W, "line"))
    assertEquals(twips(1700), first.getAttributeNS(W, "after"))
    val properties = rows[1].tags("pPr").single()
    assertEquals(listOf("pageBreakBefore", "pBdr", "bidi", "spacing", "ind", "jc", "rPr"),
      properties.tags("*").filter { it.parentNode == properties }.map { it.localName })
    val caption = properties.tags("spacing").single()
    // 48 × 1.25 × 1.5 for the heading. The photo height is independent of line spacing.
    assertEquals(twips(90 + 1700 - 1528), caption.getAttributeNS(W, "before"))
    assertEquals(twips(200), caption.getAttributeNS(W, "after"))
    assertEquals("276", caption.getAttributeNS(W, "line"))
    assertEquals("auto", caption.getAttributeNS(W, "lineRule"))
  }

  @Test fun laterGraphicCountsStyledLinesAndSoftBreaksThenReturnsToSingleSpacing() {
    val heading = "Titolo\u2028Sottotitolo"
    val quote = "a".repeat(60) // Fits one line only without the quote margin.
    val body = (1..40).map { "Riga $it" }
    val text = PageText((listOf(heading, quote) + body).joinToString("\n"),
      spans = listOf(TextSpan(0, 6, TextStyle(fontSize = 48f))),
      paragraphs = listOf(
        ParagraphSpan(0, ParagraphStyle(lineSpacing = 200)),
        ParagraphSpan(heading.length + 1, ParagraphStyle(lineSpacing = 150, quote = true)),
      ))
    val rows = paragraphs(NotePage(height = 2400f, text = text, images = listOf(photo)))
    // 120 + 70 for the heading, 2 × 52.5 for the quote, then 31 × 35 fit in 1400.
    val anchor = rows.single { it.tags("drawing").isNotEmpty() }
    assertEquals("Riga 32", anchor.text())
    assertEquals(1, anchor.tags("pageBreakBefore").size)
    assertTrue(anchor.tags("spacing").isEmpty())
    assertEquals(body, rows.drop(2).map { it.text() })
  }

  @Test fun aLargeInitialMovesWithItsWrappedWordAcrossThePageBreak() {
    // 37 body lines leave 105 units. The first double-spaced line needs 70,
    // the wrapped word needs 120 because of its 48-unit initial.
    val intro = "Riga\n".repeat(37)
    val prefix = "a".repeat(58) + " "
    val initial = intro.length + prefix.length
    val text = PageText(intro + prefix + "Bolle",
      spans = listOf(TextSpan(initial, initial + 1, TextStyle(bold = true, fontSize = 48f))),
      paragraphs = listOf(ParagraphSpan(intro.length, ParagraphStyle(lineSpacing = 200))))
    val row = paragraphs(NotePage(height = 2400f, text = text, images = listOf(photo))).last()
    assertTrue(row.tags("pageBreakBefore").isEmpty())
    assertEquals("page", row.tags("br").single().getAttributeNS(W, "type"))
    assertEquals(listOf(prefix, "B", "olle"), row.tags("t").map { it.textContent })
    assertEquals("B", row.tags("r").single { it.tags("b").isNotEmpty() }.text())
    assertEquals(1, row.tags("drawing").size)
  }

  @Test fun extraWordParagraphBreaksKeepTheStyleButNotAnotherListNumber() {
    val style = ParagraphStyle(lineSpacing = 150, quote = true, list = ParagraphList.NUMBERED)
    val page = PageText("A\rB\u2029C\r\nD", paragraphs = listOf(ParagraphSpan(0, style)))
    val rows = paragraphs(NotePage(text = page))
    assertEquals(listOf("1.A", "B", "C", "D"), rows.map { it.text() })
    for (p in rows.take(3)) {
      assertEquals(1, p.tags("pBdr").size)
      assertEquals("360", p.tags("spacing").single().getAttributeNS(W, "line"))
    }
    assertTrue(rows.last().tags("pBdr").isEmpty())
    assertTrue(rows.last().tags("spacing").isEmpty())
  }
}
