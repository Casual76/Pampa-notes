package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.importing.DocxParser
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

class WordTapeTest {
  private val background = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPQqXkIAAJhAYpC61UNAAAAAElFTkSuQmCC"
  )
  // One transparent pixel and one opaque pixel.
  private val tape = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAD0lEQVR4XmNgAALj0PL/AAPBAf8gd3FgAAAAAElFTkSuQmCC"
  )
  private val pdf = PdfBackground(Asset("a".repeat(64), 100, "application/pdf"), 0)
  private val photo = PageImage(asset = Asset("b".repeat(64), 100, "image/png"),
    left = 60f, top = 70f, width = 300f, height = 150f)

  private fun stroke(vararg ys: Float, brush: Brush = Brush.TAPE) =
    PenStroke(brush = brush, width = 20f, points = InkPoints.Builder().apply {
      ys.forEachIndexed { index, y -> add(80f + index, y, index) }
    }.build())

  private data class Call(val page: Int, val top: Float, val height: Float, val tape: Boolean)

  private val calls = mutableListOf<Call>()
  private fun archive(note: NotebookDocument, layered: Boolean = true): Map<String, ByteArray> {
    note.validate()
    val out = object : ByteArrayOutputStream() {
      override fun close() = fail("Caller owns the output")
    }
    fun render(page: Int, top: Float, height: Float, png: OutputStream) {
      calls.add(Call(page, top, height, false))
      png.use { it.write(background) }
    }
    if (layered) {
      NotebookWord.writeLayers(note, out, render = ::render) { page, top, height, png ->
        calls.add(Call(page, top, height, true))
        tape.forEach { png.write(it.toInt()) }
      }
    } else NotebookWord.write(note, out, ::render)
    val entries = mutableMapOf<String, ByteArray>()
    ZipInputStream(out.toByteArray().inputStream()).use { zip ->
      while (true) {
        val entry = zip.nextEntry ?: break
        assertNull(entries.put(entry.name, zip.readBytes()))
      }
    }
    return entries
  }

  private fun Map<String, ByteArray>.xml(name: String = DocxParser.DOCUMENT_ENTRY) =
    DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
      .newDocumentBuilder().parse(getValue(name).inputStream()).documentElement

  private fun Element.tags(name: String): List<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return List(nodes.length) { nodes.item(it) as Element }
  }

  private fun Map<String, ByteArray>.checkImages(): List<Element> {
    val doc = xml()
    val anchors = doc.tags("anchor")
    val links = xml("word/_rels/document.xml.rels").tags("Relationship")
      .filter { it.getAttribute("Type") == "$REL/image" }
    assertEquals(anchors.size, links.size)
    assertEquals(anchors.size, keys.count { it.startsWith("word/media/") })
    for (tag in listOf("docPr", "cNvPr")) {
      assertEquals(anchors.size, doc.tags(tag).map { it.getAttribute("id") }.distinct().size)
    }
    assertEquals(anchors.size, doc.tags("blip").map { it.getAttributeNS(REL, "embed") }.distinct().size)
    val targets = mutableSetOf<String>()
    for (anchor in anchors) {
      val id = anchor.tags("blip").single().getAttributeNS(REL, "embed")
      val link = links.single { it.getAttribute("Id") == id }
      val path = "word/" + link.getAttribute("Target")
      assertTrue(targets.add(path))
      assertArrayEquals(if (anchor.getAttribute("behindDoc") == "1") background else tape, getValue(path))
    }
    return anchors
  }

  @Test fun tapeAndGraphicsSharePageCoordinatesButNotImagesOrRelationships() {
    val text = PageText("A & B", spans = listOf(TextSpan(0, 5, TextStyle(bold = true))))
    val page = NotePage(text = text, images = listOf(photo), strokes = listOf(
      stroke(80f), stroke(120f), stroke(82f, brush = Brush.PENCIL)))
    val entries = archive(NotebookDocument(pages = listOf(page)))
    assertEquals(listOf(Call(0, 0f, 1528f, false), Call(0, 0f, 1528f, true)), calls)
    val anchors = entries.checkImages()
    assertEquals(listOf("1", "0"), anchors.map { it.getAttribute("behindDoc") })
    val heights = anchors.map { it.getAttribute("relativeHeight").toLong() }
    assertTrue(heights.last() > heights.first())
    for (anchor in anchors) {
      assertEquals(1, anchor.tags("wrapNone").size)
      for (axis in listOf("positionH", "positionV")) {
        val pos = anchor.tags(axis).single()
        assertEquals("page", pos.getAttribute("relativeFrom"))
        assertEquals("0", pos.tags("posOffset").single().textContent)
      }
    }
    for (axis in listOf("cx", "cy")) {
      val extent = anchors.first().tags("extent").single().getAttribute(axis)
      assertTrue(extent.toLong() > 0)
      for (anchor in anchors) {
        assertEquals(extent, anchor.tags("extent").single().getAttribute(axis))
        assertEquals(extent, anchor.tags("ext").single().getAttribute(axis))
      }
    }
    val doc = entries.xml()
    assertEquals(1, doc.tags("p").size)
    assertEquals(1, doc.tags("b").size)
    assertEquals(text.value, DocxParser.parse(entries.getValue(DocxParser.DOCUMENT_ENTRY).inputStream()))
  }

  @Test fun tapeOnlyIncludesZeroAlphaAndDoesNotNeedABackground() {
    val page = NotePage(text = PageText("A"), strokes = listOf(
      stroke(80f).copy(color = 0), stroke(70f, brush = Brush.HIGHLIGHTER).copy(color = 0),
    ))
    val entries = archive(NotebookDocument(pages = listOf(page)))
    assertEquals(listOf(Call(0, 0f, page.height, true)), calls)
    assertEquals("0", entries.checkImages().single().getAttribute("behindDoc"))
    val types = entries.xml("[Content_Types].xml").tags("Default")
    assertEquals(1, types.count { it.getAttribute("ContentType") == "image/png" })
    assertEquals("A", entries.xml().tags("t").single().textContent)
  }

  @Test fun fixedPagesIncludeTapeOverPdfAndSkipEmptyOrOffPageLayers() {
    val note = NotebookDocument(paginated = true, pages = listOf(
      NotePage(text = PageText("A"), strokes = listOf(stroke(90f))),
      NotePage(text = PageText("B"), width = 1200f, height = 800f, pdf = pdf, strokes = listOf(stroke(90f))),
      NotePage(text = PageText("C"), strokes = listOf(stroke(-500f), stroke(2000f))),
      NotePage(text = PageText("D"), images = listOf(photo)),
    ))
    val entries = archive(note)
    assertEquals(listOf(Call(0, 0f, 1528f, true), Call(1, 0f, 800f, false),
      Call(1, 0f, 800f, true), Call(3, 0f, 1528f, false)), calls)
    assertEquals(listOf("0", "1", "0", "1"), entries.checkImages().map { it.getAttribute("behindDoc") })
    val rows = entries.xml().tags("p")
    assertEquals(listOf("A", "B", "C", "D"), rows.map { it.tags("t").single().textContent })
    assertEquals(listOf(1, 2, 0, 1), rows.map { it.tags("anchor").size })
    assertEquals(4, entries.xml().tags("sectPr").size)
  }

  @Test(timeout = 5000) fun continuousTapeCrossesSheetsOnceAndKeepsTheShortTail() {
    val page = NotePage(height = 4700f, text = PageText("A\u000CB"), strokes = listOf(
      stroke(1510f, 1580f), stroke(1710f, brush = Brush.MONOLINE), stroke(4600f).copy(color = 0),
    ))
    val entries = archive(NotebookDocument(pages = listOf(page)))
    assertEquals(listOf(Call(0, 0f, 1528f, true), Call(0, 1528f, 1528f, false),
      Call(0, 1528f, 1528f, true), Call(0, 4584f, 116f, true)), calls)
    val anchors = entries.checkImages()
    assertEquals(listOf("0", "1", "0", "0"), anchors.map { it.getAttribute("behindDoc") })
    val extents = anchors.map { it.tags("extent").single().getAttribute("cy").toDouble() }
    assertEquals(116.0 / 1528, extents.last() / extents.first(), .0001)
    val doc = entries.xml()
    assertEquals(listOf("A", "B"), doc.tags("t").map { it.textContent })
    assertEquals("page", doc.tags("br").single().getAttributeNS(W, "type"))
    assertEquals(2, doc.tags("pageBreakBefore").size)
  }

  @Test fun tapeJustInsideTheEdgeDoesNotProduceAnEmptyNextSheet() {
    val page = NotePage(height = 3200f, strokes = listOf(stroke(1518f)))
    val entries = archive(NotebookDocument(pages = listOf(page)))
    assertEquals(listOf(Call(0, 0f, 1528f, true)), calls)
    assertTrue(entries.xml().tags("pageBreakBefore").isEmpty())
  }

  @Test fun aTapeEndingExactlyOutsideThePaperAddsNoPngParts() {
    val points = InkPoints.Builder().apply {
      add(-100f, 90f, 0)
      add(-10f, 90f, 1)
    }.build()
    val page = NotePage(strokes = listOf(PenStroke(brush = Brush.TAPE, width = 20f, points = points)))
    val entries = archive(NotebookDocument(pages = listOf(page)))
    assertTrue(calls.isEmpty())
    assertTrue(entries.checkImages().isEmpty())
    assertTrue(entries.xml("[Content_Types].xml").tags("Default").none { it.getAttribute("Extension") == "png" })
  }

  @Test fun theUprightSquareOfADiagonalTapeDoesNotOverExtendAndSpillsOnlyWhenItCrossesTheSheetEdge() {
    // Width 20 => upright half-extent 10: (80, 1515)->(81, 1516) ends at 1526 <= 1528, staying on sheet 1.
    val inside = NotePage(height = 2400f, strokes = listOf(stroke(1515f, 1516f)))
    val insideEntries = archive(NotebookDocument(pages = listOf(inside)))
    assertEquals(listOf(Call(0, 0f, 1528f, true)), calls)
    assertEquals(1, insideEntries.checkImages().size)
    // (80, 1518)->(81, 1519) extends to 1529 > 1528 and spans both sheets.
    calls.clear()
    val crossing = NotePage(height = 2400f, strokes = listOf(stroke(1518f, 1519f)))
    val crossingEntries = archive(NotebookDocument(pages = listOf(crossing)))
    assertEquals(listOf(Call(0, 0f, 1528f, true), Call(0, 1528f, 872f, true)), calls)
    assertEquals(2, crossingEntries.checkImages().size)
  }

  @Test fun tapeLeavingThePageAndReturningLaterSkipsTheOffPagePart() {
    val points = InkPoints.Builder().apply {
      add(80f, 100f, 0)
      add(5000f, 2300f, 1)
      add(80f, 4400f, 2)
    }.build()
    val page = NotePage(height = 4500f, strokes = listOf(PenStroke(brush = Brush.TAPE, points = points)))
    val note = NotebookDocument(pages = listOf(page))
    val entries = archive(note)
    assertEquals(listOf(Call(0, 0f, 1528f, true), Call(0, 3056f, 1444f, true)), calls)
    assertEquals(listOf(true, false, true), NotebookWord.regions(note).map { it.hasGraphics })
    assertEquals(listOf(1, 0, 1), entries.xml().tags("p").map { it.tags("anchor").size })
  }

  @Test fun withoutTapeBothWritersProduceTheSamePartsAndTheOldWriterStillFlattensInk() {
    val page = NotePage(height = 4700f, text = PageText("A\nB"), images = listOf(photo),
      strokes = listOf(stroke(4650f, brush = Brush.FOUNTAIN)))
    val note = NotebookDocument(pages = listOf(page))
    val legacy = archive(note, layered = false)
    val layered = archive(note)
    assertEquals(legacy.keys, layered.keys)
    for (name in legacy.keys) assertArrayEquals(legacy.getValue(name), layered.getValue(name))
    calls.clear()
    val mixed = page.copy(strokes = listOf(stroke(100f)))
    val old = archive(note.copy(pages = listOf(mixed)), layered = false)
    assertEquals(listOf(Call(0, 0f, 1528f, false)), calls)
    assertEquals("1", old.checkImages().single().getAttribute("behindDoc"))
  }

  @Test fun interruptedOrIncompleteImagesStopBeforeTheNextLayerOrSheet() {
    val page = NotePage(height = 3100f, images = listOf(photo), strokes = listOf(stroke(0f, 3100f)))
    val note = NotebookDocument(pages = listOf(page))
    var count = 0
    fun write(interruptBackground: Boolean = false, drawTape: (OutputStream) -> Unit) {
      NotebookWord.writeLayers(note, ByteArrayOutputStream(), { _, _, _, png ->
        png.write(background)
        if (interruptBackground) Thread.currentThread().interrupt()
      }) { _, _, _, png ->
        count++
        drawTape(png)
      }
    }
    try {
      assertThrows(InterruptedIOException::class.java) { write(true) { fail("Unexpected tape") } }
      assertTrue(Thread.interrupted())
      assertThrows(InterruptedIOException::class.java) {
        write {
          it.write(tape)
          Thread.currentThread().interrupt()
        }
      }
      assertTrue(Thread.interrupted())
    } finally {
      Thread.interrupted()
    }
    val error = IOException("Tape error")
    assertSame(error, assertThrows(IOException::class.java) { write { throw error } })
    assertThrows(IllegalArgumentException::class.java) { write { it.write(tape, 0, tape.size - 1) } }
    assertEquals(3, count)
  }

  @Test fun theOutwardCapDoesNotInventATransparentSheetInTheOppositeDirection() {
    val points = InkPoints.Builder().apply {
      add(80f, 1480f, 0)
      add(86f, 1486f, 1)
      add(210f, 1486f, 2)
    }.build()
    val cover = PenStroke(brush = Brush.TAPE, width = 80f, points = points)
    val entries = archive(NotebookDocument(pages = listOf(NotePage(height = 3000f, strokes = listOf(cover)))))
    assertEquals(listOf(Call(0, 0f, 1528f, true)), calls)
    assertTrue(entries.xml().tags("pageBreakBefore").isEmpty())
  }

  @Test fun aTapeOnSquaredPaperRetainsItsBackground() {
    val page = NotePage(paper = Paper.GRID, text = PageText("Q"), strokes = listOf(stroke(200f, 201f)))
    archive(NotebookDocument(pages = listOf(page)))
    assertEquals(listOf(false, true), calls.map { it.tape })
  }
}
