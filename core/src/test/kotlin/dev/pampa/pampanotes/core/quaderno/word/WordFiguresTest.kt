package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class WordFiguresTest {
  private val pixel = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPQqXkIAAJhAYpC61UNAAAAAElFTkSuQmCC"
  )
  private val photo = PageImage(id = "photo", asset = Asset("a".repeat(64), 100, "image/png"),
    left = 80f, top = 120f, width = 300f, height = 180f)

  private fun Element.tags(name: String): List<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return List(nodes.length) { nodes.item(it) as Element }
  }

  private fun Element.spacing(side: String = "after") =
    tags("spacing").singleOrNull()?.getAttributeNS(W, side)?.toIntOrNull()

  private fun export(note: NotebookDocument): Element {
    note.validate()
    val out = ByteArrayOutputStream()
    val calls = mutableListOf<NotebookWord.Region>()
    NotebookWord.write(note, out) { index, top, height, png ->
      calls.add(NotebookWord.Region(index, top, height, true))
      png.write(pixel)
    }
    assertEquals(NotebookWord.regions(note).filter { it.hasGraphics }, calls)
    val entries = mutableMapOf<String, ByteArray>()
    ZipInputStream(out.toByteArray().inputStream()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        assertNull(entries.put(entry.name, zip.readBytes()))
      }
    }
    val media = entries.filterKeys { it.startsWith("word/media/") }
    assertEquals(calls.size, media.size)
    media.values.forEach { assertArrayEquals(pixel, it) }
    val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
      .newDocumentBuilder().parse(entries.getValue("word/document.xml").inputStream()).documentElement
    assertEquals(calls.size, doc.tags("drawing").size)
    assertTrue(doc.tags("anchor").all { it.getAttribute("behindDoc") == "1" })
    return doc
  }

  private fun twips(height: Int) = (height * (11906f / 1080)).roundToInt()

  @Test fun anOverflowingTextPhotoCannotBeSilentlyClippedByWordEvenWithAPdfBackground() {
    val value = "Riga\n".repeat(60)
    val text = PageText(value, figures = listOf(TextFigure(value.lastIndex, 204, photo.id)))
    val page = NotePage(text = text, images = listOf(photo.copy(top = 2120f)))
    val pdf = PdfBackground(Asset("b".repeat(64), 100, "application/pdf"), 0)
    for (background in listOf(null, pdf)) {
      val note = NotebookDocument(pages = listOf(page.copy(pdf = background)), paginated = true)
      val output = ByteArrayOutputStream()
      assertThrows(IllegalArgumentException::class.java) {
        NotebookWord.write(note, output) { _, _, _, png -> png.write(pixel) }
      }
      assertEquals(0, output.size())
    }
  }

  @Test fun linkedAndPinnedPhotosShareOneBackgroundAndKeepTheirOwnParagraphSpacing() {
    val title = "אור"
    val body = "$title\r\nLuce 💡\nFine"
    val text = PageText(body,
      spans = listOf(TextSpan(0, title.length, TextStyle(bold = true, fontSize = 48f))),
      paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(indent = 1))),
      figures = listOf(TextFigure(body.indexOf('\n'), 212, photo.id), TextFigure(body.lastIndexOf('\n'), 250)))
    val pinned = photo.copy(id = "pinned", top = 450f, height = 218f)
    val page = NotePage(text = text, images = listOf(photo, pinned))
    val doc = export(NotebookDocument(pages = listOf(page), paginated = true))
    val paragraphs = doc.tags("p")
    assertEquals(listOf(title, "Luce 💡", "Fine"), paragraphs.map { it.tags("t").single().textContent })
    assertEquals(listOf(twips(212), twips(250), null), paragraphs.map { it.spacing() })
    assertEquals(1, doc.tags("anchor").size)
    val first = paragraphs.first()
    assertEquals(1, first.tags("bidi").size)
    assertEquals("right", first.tags("jc").single().getAttributeNS(W, "val"))
    assertTrue(first.tags("ind").single().hasAttributeNS(W, "right"))
    assertEquals(1, first.tags("bCs").size)
    assertEquals("53", first.tags("szCs").last().getAttributeNS(W, "val"))
  }

  @Test fun leadingAdjacentAndFinalBreaksReserveSpaceExactlyOnceAtTheFixedPageScale() {
    val text = PageText("\n\nX\rY\n", figures = listOf(TextFigure(0, 100), TextFigure(1, 200), TextFigure(5, 300)))
    val page = NotePage(width = 1000f, height = 4000f, text = text)
    val doc = export(NotebookDocument(pages = listOf(page, NotePage(text = PageText("Z"))), paginated = true))
    val paragraphs = doc.tags("p")
    assertEquals(listOf("", "", "X", "Y", "", "Z"), paragraphs.map { it.textContent })
    assertEquals(listOf(792, 1584, null, 2376, null, null), paragraphs.map { it.spacing() })
    assertEquals(2, doc.tags("sectPr").size)
    assertTrue(doc.tags("drawing").isEmpty())
  }

  @Test fun continuousBreakCountsBothGapsAndTheHeadingBeforeChoosingTheNextAnchor() {
    val lines = (0..24).map { "Riga $it" }
    val body = lines.first() + "\r\n" + lines.drop(1).joinToString("\n")
    val text = PageText(body, spans = listOf(TextSpan(0, lines.first().length, TextStyle(fontSize = 48f))),
      figures = listOf(TextFigure(body.indexOf('\n'), 350, photo.id), TextFigure(body.indexOf('\n', 10), 350)))
    val page = NotePage(height = 2400f, text = text,
      images = listOf(photo, photo.copy(id = "later", top = 1800f)))
    val doc = export(NotebookDocument(pages = listOf(page)))
    val paragraphs = doc.tags("p")
    assertEquals(lines, paragraphs.map { it.tags("t").single().textContent })
    // 60 units for the heading, 18 × 35 for body lines and 700 for figures fit in 1400.
    assertEquals(listOf(0, 19), paragraphs.indices.filter { paragraphs[it].tags("anchor").isNotEmpty() })
    assertEquals(1, paragraphs[19].tags("pageBreakBefore").size)
    assertEquals(listOf(twips(350), twips(350)), paragraphs.mapNotNull { it.spacing() })
  }

  @Test fun photoAcrossTwoSheetsKeepsTheCaptionBelowItsContinuation() {
    val text = PageText("Prima\nDopo", figures = listOf(TextFigure(5, 1700, photo.id)))
    val page = NotePage(height = 2200f, text = text, images = listOf(photo.copy(top = 115f, height = 1668f)))
    val doc = export(NotebookDocument(pages = listOf(page)))
    val paragraphs = doc.tags("p")
    assertEquals(listOf("Prima", "Dopo"), paragraphs.map { it.tags("t").single().textContent })
    assertEquals(listOf("1", "2"), paragraphs.map { it.tags("docPr").single().getAttribute("id") })
    assertEquals(1, paragraphs.last().tags("pageBreakBefore").size)
    assertEquals(twips(35 + 1700 - 1528), paragraphs.last().spacing("before"))
  }

  @Test fun aFullIntermediateSheetHasOneAnchorAndNoCopyOfTheCaption() {
    val text = PageText("\n\nFine", figures = listOf(TextFigure(0, 3200, photo.id), TextFigure(1, 200)))
    val page = NotePage(height = 4200f, text = text, images = listOf(photo.copy(top = 115f, height = 3168f)))
    val doc = export(NotebookDocument(pages = listOf(page)))
    assertEquals(listOf("Fine"), doc.tags("t").map { it.textContent })
    assertEquals(listOf("1", "2", "3"), doc.tags("docPr").map { it.getAttribute("id") })
    assertEquals(2, doc.tags("pageBreakBefore").size)
    val lastSheet = doc.tags("p").single { it.tags("docPr").singleOrNull()?.getAttribute("id") == "3" }
    assertEquals(twips(35 + 3200 - 2 * 1528), lastSheet.spacing("before"))
    assertEquals(twips(200), lastSheet.spacing())
  }

  @Test fun aShortGapDoesNotForcePageBreaksThroughLaterTextWithoutGraphics() {
    val tail = "Testo ".repeat(1200)
    val text = PageText("A\n$tail", figures = listOf(TextFigure(1, 212, photo.id)))
    val doc = export(NotebookDocument(pages = listOf(NotePage(height = 6300f, text = text, images = listOf(photo)))))
    assertTrue(doc.tags("br").isEmpty())
    assertTrue(doc.tags("pageBreakBefore").isEmpty())
    assertEquals(listOf("A", tail), doc.tags("t").map { it.textContent })
  }
}
