package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.importing.DocxParser
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.core.quaderno.text.slice
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.Base64
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element

class NotebookWordTest {
  private val pixel = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPQqXkIAAJhAYpC61UNAAAAAElFTkSuQmCC"
  )
  private val image = PageImage(asset = Asset("a".repeat(64), 100, "image/jpeg"),
    left = 80f, top = 60f, width = 300f, height = 120f, crop = Crop(.2f, .1f, .8f, .9f))
  private val pdf = PdfBackground(Asset("b".repeat(64), 200, "application/pdf"), 7)
  private val document = DocxParser.DOCUMENT_ENTRY

  private fun ink(vararg ys: Float) = PenStroke(points = InkPoints.Builder().apply {
    ys.forEachIndexed { index, y -> add(20f + index, y, index) }
  }.build())

  private fun archive(
    note: NotebookDocument,
    draw: (Int, Float, Float, OutputStream) -> Unit = { _, _, _, _ -> fail("Unexpected rendering") },
  ): Map<String, ByteArray> {
    val output = object : ByteArrayOutputStream() {
      override fun close() = fail("Caller owns the output")
    }
    NotebookWord.write(note, output, draw)
    val entries = mutableMapOf<String, ByteArray>()
    ZipInputStream(output.toByteArray().inputStream()).use { input ->
      while (true) {
        val entry = input.nextEntry ?: break
        val bytes = input.readBytes()
        assertNull(entries.put(entry.name, bytes))
        if (entry.name.endsWith(".xml") || entry.name.endsWith(".rels")) xml(bytes)
      }
    }
    return entries
  }

  private fun xml(bytes: ByteArray): Document = DocumentBuilderFactory.newInstance().apply {
    isNamespaceAware = true
  }.newDocumentBuilder().parse(bytes.inputStream())

  private fun Document.tags(name: String): List<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return List(nodes.length) { nodes.item(it) as Element }
  }

  @Test fun textIsEditableWithUnicodeWhitespaceAndOverlappingStyles() {
    val text = "  A&<B> 💡\tC\r\n\nD\u2028E\rF  \n"
    val body = PageText(text, spans = listOf(
      TextSpan(2, 7, TextStyle(bold = true, color = 0xff0123ab.toInt())),
      TextSpan(4, text.length, TextStyle(italic = true, strike = true, underline = true,
        fontSize = 42f, highlight = 0xfffecc00.toInt())),
    ))
    val note = NotebookDocument(info = NoteInfo(title = "A < B & 💡"),
      pages = listOf(NotePage(paper = Paper.RULED, text = body)))
    val entries = archive(note)
    assertEquals(setOf("[Content_Types].xml", "_rels/.rels", "word/_rels/document.xml.rels",
      "docProps/core.xml", "word/styles.xml", document), entries.keys)
    assertEquals("A < B & 💡", xml(entries.getValue("docProps/core.xml")).tags("title").single().textContent)
    val contents = entries.getValue(document)
    val doc = xml(contents)
    assertEquals("A&<B> 💡\tC\n\nD\nE\n\nF", DocxParser.parse(contents.inputStream()))
    assertEquals(5, doc.tags("p").size)
    assertEquals(1, doc.tags("br").size)
    assertEquals(1, doc.tags("tab").size)
    assertEquals("  A&<B> 💡CDEF  ", doc.tags("t").joinToString("") { it.textContent })
    assertTrue(doc.tags("t").all { it.getAttribute("xml:space") == "preserve" })
    val mixed = doc.tags("r").single { it.textContent == "<B>" }
    for (tag in listOf("b", "i", "strike", "u")) assertEquals(1, mixed.getElementsByTagNameNS(W, tag).length)
    assertEquals("0123AB", doc.tags("color").last().getAttributeNS(W, "val"))
    assertEquals("FECC00", doc.tags("shd").first().getAttributeNS(W, "fill"))
    assertEquals("46", (mixed.getElementsByTagNameNS(W, "sz").item(0) as Element).getAttributeNS(W, "val"))
    assertTrue(doc.tags("drawing").isEmpty())
    assertTrue(doc.tags("txbxContent").isEmpty())
    assertTrue(doc.tags("pgMar").single().getAttributeNS(W, "left").toInt() > 0)
  }

  @Test fun typographyAndListMarkersStayEditableWithBidirectionalParagraphs() {
    val editor = PageTextEditor(PageText("אחד\ntwo\nH2O\nx2"))
    editor.select(0, 7)
    editor.applyPreset(TextPreset.TITLE)
    editor.toggleList(ParagraphList.NUMBERED)
    editor.changeIndent(1)
    editor.select(4)
    editor.setAlignment(ParagraphAlignment.CENTER)
    editor.select(9, 10)
    editor.toggleScript(TextScript.SUBSCRIPT)
    editor.toggleList(ParagraphList.CHECKLIST)
    editor.toggleChecked()
    editor.select(13, 14)
    editor.toggleScript(TextScript.SUPERSCRIPT)
    editor.toggleList(ParagraphList.BULLET)
    editor.setAlignment(ParagraphAlignment.END)
    val note = NotebookDocument(NoteInfo(), pages = listOf(NotePage(text = editor.page)))
    val doc = xml(archive(note).getValue(document))
    assertEquals(listOf("1.אחד", "2.two", "☑H2O", "•x2"), doc.tags("p").map { it.textContent })
    assertEquals(listOf("subscript", "superscript"), doc.tags("vertAlign").map { it.getAttributeNS(W, "val") })
    assertEquals(1, doc.tags("bidi").size)
    assertEquals(listOf("right", "center", "left", "right"), doc.tags("jc").map { it.getAttributeNS(W, "val") })
    val indent = doc.tags("ind")
    assertTrue(indent[0].getAttributeNS(W, "right").toInt() > indent[0].getAttributeNS(W, "hanging").toInt())
    assertEquals(indent[0].getAttributeNS(W, "right"), indent[1].getAttributeNS(W, "left"))
    val title = doc.tags("r").single { it.textContent == "אחד" }
    assertEquals(1, title.getElementsByTagNameNS(W, "bCs").length)
    assertEquals("53", (title.getElementsByTagNameNS(W, "szCs").item(0) as Element).getAttributeNS(W, "val"))
    assertEquals("אחד\ntwo\nH2O\nx2", editor.page.value)
  }

  @Test fun invalidXmlCharactersCannotCorruptThePackage() {
    val note = NotebookDocument(info = NoteInfo(title = "x\u0000y\uD800"),
      pages = listOf(NotePage(text = PageText("è\u0001&\uFFFF\uDC00\u000Bz\u000Cfine"))))
    val entries = archive(note)
    assertEquals("x�y�", xml(entries.getValue("docProps/core.xml")).tags("title").single().textContent)
    assertEquals("è�&��\nz\nfine", DocxParser.parse(entries.getValue(document).inputStream()))
    assertEquals("page", xml(entries.getValue(document)).tags("br").last().getAttributeNS(W, "type"))
  }

  @Test fun fixedPagesContainOnlySuppliedGraphicsAndTypedText() {
    val anchor = AudioAnchor("privPart", 23)
    val audio = Recording(title = "privRecording",
      parts = listOf(RecordingPart(anchor.partId, Asset("c".repeat(64), 400, "audio/mp4"), 200)),
      versions = listOf(RecordingVersion("privV", "privTranscript", "privModel")), currentVersion = "privV",
      bookmarks = listOf(Bookmark(label = "privBookmark", audio = anchor)))
    val note = NotebookDocument(info = NoteInfo(id = "privNote", tags = setOf("privTag")), paginated = true,
      pages = listOf(
        NotePage(text = PageText("Uno", anchors = listOf(TextAnchor(0, 3, anchor))),
          images = listOf(image), strokes = listOf(ink(100f).copy(audio = anchor))),
        NotePage(text = PageText("Due")),
        NotePage(width = 1200f, height = 850f, pdf = pdf),
      ), recordings = listOf(audio), originals = listOf(Asset("d".repeat(64), 500, "application/sdocx")))
    note.validate()
    val visits = mutableListOf<Int>()
    val entries = archive(note) { page, top, height, png ->
      visits.add(page)
      assertEquals(0f, top)
      assertEquals(note.pages[page].height, height)
      png.use { it.write(pixel) }
    }
    assertEquals(listOf(0, 2), visits)
    assertEquals(setOf("word/media/image1.png", "word/media/image3.png"),
      entries.keys.filter { it.startsWith("word/media/") }.toSet())
    assertEquals(8, entries.size)
    for ((name, bytes) in entries) {
      if (name.endsWith(".png")) assertArrayEquals(pixel, bytes)
      else {
        val content = bytes.decodeToString()
        assertFalse(content.contains("priv"))
        note.assets().forEach { assertFalse(content.contains(it.sha256) || content.contains(it.mime)) }
      }
    }
    val doc = xml(entries.getValue(document))
    assertEquals("Uno\n\nDue", DocxParser.parse(entries.getValue(document).inputStream()))
    assertEquals(3, doc.tags("sectPr").size)
    assertEquals("landscape", doc.tags("pgSz").last().getAttributeNS(W, "orient"))
    assertEquals(2, doc.tags("anchor").size)
    assertTrue(doc.tags("anchor").all { it.getAttribute("behindDoc") == "1" })
    assertEquals(2, doc.tags("wrapNone").size)
    assertTrue((doc.tags("positionH") + doc.tags("positionV")).all { it.getAttribute("relativeFrom") == "page" })
    val links = xml(entries.getValue("word/_rels/document.xml.rels")).tags("Relationship")
    assertTrue(links.none { it.hasAttribute("TargetMode") })
    for (blip in doc.tags("blip")) {
      val id = blip.getAttributeNS(REL, "embed")
      val link = links.single { it.getAttribute("Id") == id }
      assertEquals("$REL/image", link.getAttribute("Type"))
      assertTrue("word/" + link.getAttribute("Target") in entries)
    }
  }

  @Test fun continuousInkRendersOnlyIntersectingSlicesIncludingTheShortTail() {
    val page = NotePage(height = 4700f, text = PageText("Testo"),
      strokes = listOf(ink(1500f, 1600f), ink(4600f), ink(3300f).copy(color = 0)))
    val note = NotebookDocument(pages = listOf(page))
    val calls = mutableListOf<NotebookWord.Region>()
    val entries = archive(note) { i, y, h, out ->
      calls.add(NotebookWord.Region(i, y, h, true))
      pixel.forEach { out.write(it.toInt()) }
    }
    assertEquals(listOf(0f, 1528f, 4584f), calls.map { it.top })
    assertEquals(listOf(1528f, 1528f, 116f), calls.map { it.height })
    assertEquals(NotebookWord.regions(note).filter { it.hasGraphics }, calls)
    val doc = xml(entries.getValue(document))
    assertEquals(3, doc.tags("pageBreakBefore").size)
    assertEquals(listOf("1", "2", "4"), doc.tags("docPr").map { it.getAttribute("id") })
    val extents = doc.tags("extent")
    assertEquals(extents.first().getAttribute("cx"), extents.last().getAttribute("cx"))
    val ratio = extents.last().getAttribute("cy").toDouble() / extents.first().getAttribute("cy").toDouble()
    assertEquals(116.0 / 1528, ratio, .0001)
    assertEquals("Testo", DocxParser.parse(entries.getValue(document).inputStream()))
  }

  @Test fun rotatedPicturesAndEmptyPagesUseSheetCoordinates() {
    val rotated = image.copy(top = 1340f, rotation = 90f)
    val outside = image.copy(left = -900f, top = 3200f)
    val page = NotePage(height = 4000f, images = listOf(rotated, outside))
    val note = NotebookDocument(pages = listOf(page))
    assertEquals(listOf(true, true, false), NotebookWord.regions(note).map { it.hasGraphics })
    assertEquals(listOf(true, false, false), NotebookWord.regions(note.copy(
      pages = listOf(page.copy(images = listOf(rotated.copy(rotation = 0f)))))).map { it.hasGraphics })
    assertEquals(1, NotebookWord.regions(NotebookDocument()).size)
    val empty = xml(archive(NotebookDocument()).getValue(document))
    assertEquals(1, empty.tags("p").size)
    assertTrue(empty.tags("drawing").isEmpty())
  }

  @Test fun aLaterDrawingAnchorsToANearbyParagraphWithoutDuplicatingText() {
    val lines = (1..55).map { "Riga $it" }
    val text = lines.joinToString("\n")
    val page = NotePage(height = 3000f, strokes = listOf(ink(1700f)), text = PageText(text))
    val contents = archive(NotebookDocument(pages = listOf(page))) { _, _, _, png -> png.write(pixel) }.getValue(document)
    assertEquals(lines.joinToString("\n\n"), DocxParser.parse(contents.inputStream()))
    val paragraphs = xml(contents).tags("p")
    assertEquals(lines.size, paragraphs.size)
    val index = paragraphs.indexOfFirst { it.getElementsByTagNameNS(W, "drawing").length == 1 }
    assertTrue(index in 35..45)
    assertEquals(1, paragraphs[index].getElementsByTagNameNS(W, "pageBreakBefore").length)
  }

  @Test fun veryLongTextAndUnicodeDoNotDependOnTheRenderingWidth() {
    val text = ("<à&> 😀".repeat(2100) + "\t").repeat(5) + "Fine"
    val page = NotePage(height = 6000f, text = PageText(text))
    val entries = archive(NotebookDocument(pages = listOf(page)))
    assertEquals(text, DocxParser.parse(entries.getValue(document).inputStream()))
    assertTrue(xml(entries.getValue(document)).tags("pageBreakBefore").isEmpty())
  }

  @Test fun wrappedTextKeepsWordBoundariesAndStylesAcrossBackgrounds() {
    val text = "🧪 Studio approfondito ".repeat(300)
    val body = PageText(text, spans = listOf(TextSpan(0, text.length, TextStyle(bold = true))))
    val page = NotePage(height = 3600f, text = body, strokes = listOf(ink(100f, 3400f)))
    val note = NotebookDocument(pages = listOf(page))
    val doc = xml(archive(note) { _, _, _, png -> png.write(pixel) }.getValue(document))
    val pieces = doc.tags("t").map { it.textContent }
    assertEquals(text, pieces.joinToString(""))
    assertTrue(pieces.all { it.endsWith(' ') })
    assertEquals(3, doc.tags("anchor").size)
    assertEquals(pieces.size, doc.tags("b").size)
    assertEquals(1, doc.tags("p").size)
    assertEquals(2, doc.tags("br").size)
  }

  @Test fun anExplicitPageBreakDoesNotAddAnotherBlankPageForInk() {
    val page = NotePage(height = 2600f, text = PageText("A\u000CB"), strokes = listOf(ink(1900f)))
    val note = NotebookDocument(pages = listOf(page))
    val doc = xml(archive(note) { _, _, _, png -> png.write(pixel) }.getValue(document))
    assertEquals("page", doc.tags("br").single().getAttributeNS(W, "type"))
    assertTrue(doc.tags("pageBreakBefore").isEmpty())
    assertEquals(1, doc.tags("drawing").size)
    assertEquals(listOf("A", "B"), doc.tags("t").map { it.textContent })
  }

  @Test fun tallFixedPaperIsScaledProportionally() {
    val page = NotePage(width = 1000f, height = 4000f, pdf = pdf)
    val note = NotebookDocument(pages = listOf(page))
    val doc = xml(archive(note) { _, _, _, png -> png.write(pixel) }.getValue(document))
    val size = doc.tags("pgSz").single()
    assertEquals(4 * size.getAttributeNS(W, "w").toInt(), size.getAttributeNS(W, "h").toInt())
    val extent = doc.tags("extent").single()
    assertEquals(4 * extent.getAttribute("cx").toInt(), extent.getAttribute("cy").toInt())
  }

  @Test fun styleBoundariesCannotSplitSupplementaryCharacters() {
    val text = PageText("🧪", listOf(TextSpan(0, 1, TextStyle(italic = true))))
    assertThrows(IllegalArgumentException::class.java) {
      archive(NotebookDocument(pages = listOf(NotePage(text = text))))
    }
  }

  @Test fun failuresAndInterruptionsStopBeforeFurtherRendering() {
    val note = NotebookDocument(pages = listOf(NotePage(height = 3100f, strokes = listOf(ink(0f, 3100f)))))
    var calls = 0
    val error = IOException("render failed")
    assertSame(error, assertThrows(IOException::class.java) {
      archive(note) { _, _, _, _ ->
        calls++
        throw error
      }
    })
    assertEquals(1, calls)
    assertThrows(IllegalArgumentException::class.java) {
      archive(note) { _, _, _, png -> png.write(pixel, 0, pixel.size - 1) }
    }
    assertThrows(IllegalArgumentException::class.java) {
      archive(note) { _, _, _, png -> png.write("%PDF".toByteArray()) }
    }
    try {
      assertThrows(InterruptedIOException::class.java) {
        archive(note) { _, _, _, png ->
          calls++
          png.write(pixel)
          Thread.currentThread().interrupt()
        }
      }
      assertTrue(Thread.currentThread().isInterrupted)
      assertEquals(2, calls)
    } finally {
      Thread.interrupted()
    }
    assertThrows(IllegalArgumentException::class.java) {
      NotebookWord.regions(NotebookDocument(pages = listOf(NotePage(width = 1f, height = 10_000_000f))))
    }
  }

  @Test fun translucentInkAndMarkerAreCompositedForAWhiteWordPage() {
    val paper = PageText("Formula", listOf(TextSpan(0, 7, TextStyle(color = 0xff000000.toInt(), highlight = 0x40000000))))
    val doc = xml(archive(NotebookDocument(pages = listOf(NotePage(text = paper)))).getValue(document))
    assertEquals("BFBFBF", doc.tags("shd").single().getAttributeNS(W, "fill"))
    assertEquals("000000", doc.tags("color").last().getAttributeNS(W, "val"))
    val grey = PageText("Testo", listOf(TextSpan(0, 5, TextStyle(color = 0x80000000.toInt()))))
    val other = xml(archive(NotebookDocument(pages = listOf(NotePage(text = grey)))).getValue(document))
    assertEquals("7F7F7F", other.tags("color").last().getAttributeNS(W, "val"))
  }

  @Test fun aPageBreakMustNotSeparateACombiningAccentFromItsLetter() {
    val body = PageText("a".repeat(2439) + "e\u0301z")
    val page = NotePage(width = 1080f, height = 3000f, text = body, strokes = listOf(ink(1700f)))
    val entries = archive(NotebookDocument(pages = listOf(page))) { _, _, _, out -> out.write(pixel) }
    val doc = xml(entries.getValue(document))
    assertTrue(doc.tags("t").any { "e\u0301" in it.textContent })
    assertTrue(doc.tags("br").any { it.getAttributeNS(W, "type") == "page" })
  }

  @Test fun rightToLeftListContinuationKeepsItsParagraphDirection() {
    val style = ParagraphStyle(list = ParagraphList.BULLET, indent = 1)
    val text = PageText("אבג abc", paragraphs = listOf(ParagraphSpan(0, style)))
    val page = NotePage(text = text.slice(4, text.value.length))
    val entries = archive(NotebookDocument(pages = listOf(page)))
    assertEquals(1, xml(entries.getValue(document)).tags("bidi").size)
  }
}
