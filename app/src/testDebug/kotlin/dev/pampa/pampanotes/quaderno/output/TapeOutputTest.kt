package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ExportRequest
import dev.pampa.pampanotes.quaderno.NotebookFiles
import dev.pampa.pampanotes.quaderno.NotebookFormat
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.renderThumbnail
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class TapeOutputTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val media by lazy { NotebookMedia(app, store) }
  private val brushes = Brush.entries.filterNot { it == Brush.TAPE }

  // The tape is first in storage order. The glyphs occupy the left half, every other
  // brush crosses the right half and extends below it as a positive control.
  private fun pattern(color: Int, label: String = "MMMM"): NotePage {
    val tape = PenStroke(brush = Brush.TAPE, color = color, width = 80f, points = InkPoints.Builder().apply {
      add(72f, 88f, 0)
      add(312f, 88f, 10)
    }.build())
    val pens = brushes.mapIndexed { i, brush ->
      val x = 212f + 26 * i
      PenStroke(brush = brush, color = Color.RED, width = 14f, points = InkPoints.Builder().apply {
        add(x, 16f, 0)
        add(x, 200f, 10)
      }.build())
    }
    val style = TextStyle(bold = true, fontSize = 34f)
    return NotePage(width = 512f, height = 512f, strokes = listOf(tape) + pens,
      text = PageText(label, listOf(TextSpan(0, label.length, style))))
  }

  private fun Bitmap.sample(x: Int, y: Int) = getPixel(x * width / 512, y * height / 512)

  // The strip's square-ended geometry spans 32..352 by 48..128; the band is that geometry
  // 6 units in, corners included: rounded ends must not uncover it.
  private fun Bitmap.assertBand(color: Int) {
    val left = 38 * width / 512
    val top = 54 * height / 512
    val columns = 308 * width / 512
    val rows = 68 * height / 512
    assertTrue(columns > 0 && rows > 0)
    val pixels = IntArray(columns * rows)
    getPixels(pixels, 0, columns, left, top, columns, rows)
    val leak = pixels.indexOfFirst { it != color }
    if (leak >= 0) {
      val at = "Tape at (${left + leak % columns}, ${top + leak / columns})"
      assertEquals(at, color.toUInt().toString(16), pixels[leak].toUInt().toString(16))
    }
  }

  private fun Bitmap.assertPaperAndInk(paper: Int) {
    assertEquals(paper, sample(8, 8))
    assertEquals(paper, sample(100, 145))
    brushes.forEachIndexed { i, brush ->
      val pixel = sample(212 + 26 * i, 170)
      assertTrue("Missing $brush outside tape", Color.red(pixel) > Color.blue(pixel))
    }
  }

  private fun Bitmap.assertVisibleText(ink: Int) {
    assertTrue("No control glyphs under tape", (64..116).any { y -> (64..190).any { x -> sample(x, y) == ink } })
  }

  private fun NotebookSheet.checkFrame(page: NotePage, dark: Boolean, check: Bitmap.() -> Unit) {
    bind(page, NotebookTools(), dark, paginated = true)
    val size = MeasureSpec.makeMeasureSpec(512, MeasureSpec.EXACTLY)
    measure(size, size)
    layout(0, 0, 512, 512)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      draw(Canvas(bitmap))
      bitmap.check()
    } finally { bitmap.recycle() }
  }

  @Test fun zeroAlphaTapeCoversEveryBrushAndCanBeRemovedAfterEditingTheText() {
    val sheet = NotebookSheet(app)
    val page = pattern(0x0000ff00)
    sheet.checkFrame(page, false) { assertPaperAndInk(Color.WHITE) }
    sheet.editor.setSelection(0, 4)
    assertEquals("MMMM", sheet.editor.text.subSequence(sheet.editor.selectionStart, sheet.editor.selectionEnd).toString())
    sheet.editor.editableText.replace(0, 4, "WWWW")
    assertEquals("WWWW", sheet.page.text.value)
    assertEquals(page.strokes, sheet.page.strokes)
    val edited = sheet.page
    val cleared = StudyTape.clear(edited, highlighterOnly = false, tapeOnly = true)
    sheet.checkFrame(cleared, false) {
      assertVisibleText(Color.BLACK)
      assertPaperAndInk(Color.WHITE)
    }
    sheet.checkFrame(edited, false) {
      assertPaperAndInk(Color.WHITE)
      assertBand(Color.GREEN)
    }
  }

  @Test fun tapeIsDrawnAboveTheTextViewAndFollowsPageChanges() {
    val sheet = NotebookSheet(app)
    val page = pattern(Color.MAGENTA)
    sheet.checkFrame(page.copy(strokes = emptyList()), false) { assertVisibleText(Color.BLACK) }
    sheet.checkFrame(page, false) { assertBand(Color.MAGENTA) }
    sheet.checkFrame(pattern(0x400000ff, "BBBB"), false) { assertBand(Color.BLUE) }
    sheet.checkFrame(page, false) { assertBand(Color.MAGENTA) }
  }

  @Test fun darkPaperDoesNotInvertWhiteTape() {
    NotebookSheet(app).checkFrame(pattern(Color.WHITE), true) {
      assertPaperAndInk(Color.BLACK)
      assertBand(Color.WHITE)
    }
  }

  @Test fun darkModeKeepsAPdfSheetLightWithoutChangingTheTape() {
    val sheet = NotebookSheet(app)
    val paper = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
    val pdf = PdfBackground(Asset("a".repeat(64), 100, "application/pdf"), 0)
    sheet.bitmap = { _, _ -> paper }
    try {
      sheet.checkFrame(pattern(0x0000ff00).copy(pdf = pdf), true) {
        assertPaperAndInk(Color.WHITE)
        assertBand(Color.GREEN)
      }
    } finally { paper.recycle() }
  }

  private suspend fun thumbnail(note: NotebookDocument, check: Bitmap.() -> Unit) {
    var published = false
    renderThumbnail(app, note.info, note.revision, store, media, allowed = { true }) { it, _ ->
      try {
        it.check()
        published = true
      } finally { it.recycle() }
    }
    assertTrue(published)
  }

  @Test fun thumbnailUsesOnlyTheFirstPageAndHidesRealGlyphs() = runBlocking {
    val first = pattern(Color.MAGENTA)
    val second = pattern(Color.BLUE, "BBBB")
    val clear = StudyTape.clear(first, highlighterOnly = false, tapeOnly = true)
    val before = store.save(NotebookDocument(paginated = true, pages = listOf(clear, second)))
    thumbnail(before) {
      assertVisibleText(Color.BLACK)
      assertPaperAndInk(Color.WHITE)
    }
    val after = store.save(before.copy(pages = listOf(first, second)))
    thumbnail(after) {
      assertPaperAndInk(Color.WHITE)
      assertBand(Color.MAGENTA)
    }
    assertEquals(after.pages, store.load(after.info.id).pages)
  }

  @Test fun thumbnailForcesOpaqueTapeEvenWhenTheStoredAlphaIsZero() = runBlocking {
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(pattern(0x0000ff00), pattern(Color.BLUE))))
    thumbnail(note) {
      assertPaperAndInk(Color.WHITE)
      assertBand(Color.GREEN)
    }
  }

  @Test fun wordExportsEditableTextBetweenSeparateInkAndTapeImagesForEachPage() = runBlocking(Dispatchers.IO) {
    val pages = listOf(pattern(0x0000ff00), pattern(Color.MAGENTA, "BBBB"))
    val note = store.save(NotebookDocument(paginated = true, pages = pages))
    val target = folder.newFile("sheets.docx")
    val request = ExportRequest(listOf(note.info.id), false, NotebookFormat.WORD)
    assertEquals(1, NotebookFiles(app, store, media).export(request, Uri.fromFile(target)).completed)
    assertEquals(pages, store.load(note.info.id).pages)
    ZipFile(target).use { zip ->
      fun xml(name: String) = zip.getInputStream(zip.getEntry("word/$name")).use {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement
      }
      fun Element.descendants(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
      }
      val targets = xml("_rels/document.xml.rels").descendants("Relationship")
        .associate { it.getAttribute("Id") to it.getAttribute("Target") }
      val paragraphs = xml("document.xml").descendants("w:p")
      assertEquals(2, paragraphs.size)
      paragraphs.forEachIndexed { index, paragraph ->
        assertEquals(pages[index].text.value, paragraph.descendants("w:t").joinToString("") { it.textContent })
        val anchors = paragraph.descendants("wp:anchor")
        fun layer(behind: String, check: Bitmap.() -> Unit) {
          val anchor = anchors.single { it.getAttribute("behindDoc") == behind }
          val ref = anchor.descendants("a:blip").single().getAttribute("r:embed")
          val path = "word/" + targets.getValue(ref)
          val bitmap = zip.getInputStream(zip.getEntry(path)).use { requireNotNull(BitmapFactory.decodeStream(it)) }
          try { bitmap.check() } finally { bitmap.recycle() }
        }
        layer("1") {
          assertPaperAndInk(Color.WHITE)
          for (y in 54..122) for (x in 38..190) assertEquals(Color.WHITE, sample(x, y))
          assertEquals(Color.RED, sample(238, 88))
        }
        assertEquals("Background and tape on page ${index + 1}", 2, anchors.size)
        layer("0") {
          assertEquals(Color.TRANSPARENT, sample(8, 8))
          assertEquals(Color.TRANSPARENT, sample(238, 170))
          assertBand(if (index == 0) Color.GREEN else Color.MAGENTA)
        }
      }
    }
  }

  @Test fun thumbnailNeverPaintsAStripBelowTheBottomOfALandscapeSheet() = runBlocking {
    val beyond = PenStroke(brush = Brush.TAPE, color = 0xff167676.toInt(), width = 64f,
      points = InkPoints.Builder().apply { add(100f, 340f, 0); add(400f, 340f, 120) }.build())
    val page = NotePage(width = 512f, height = 256f, text = PageText("Titolo"), strokes = listOf(beyond))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)))
    thumbnail(note) {
      for (y in 260..430) assertEquals(Color.WHITE, sample(128, y))
    }
  }

  private fun denseLayer(y: Float, tape: Boolean) = List(50) { line ->
    val points = InkPoints.Builder(200).apply { repeat(200) { add(108f + it, y + line, it) } }.build()
    PenStroke(brush = if (tape) Brush.TAPE else Brush.MONOLINE, points = points)
  }

  @Test fun aTextFreeSliceCanRasterizeAllItsGraphicsAsOneBitmap() = runBlocking {
    val page = NotePage(width = 595f, height = 1684f, text = PageText("Titolo"),
      strokes = denseLayer(1030f, false) + denseLayer(1150f, true))
    val budget = PrintBudget(2_000_000L)
    val words = PrintText(app, page)
    val slices = printSlices(page, false, words.lines)
    assertEquals(2, slices.size)
    val layers = budget.plan(page, slices, words)
    budget.allocate(layers)
    assertNull(layers[1].foreground)
    assertTrue(layers[1].rasterInk)
  }

  @Test fun aDenseCoverOnTextCanBeRasterizedIndependentlyOfTheInk() = runBlocking {
    val page = NotePage(width = 595f, height = 842f, text = PageText("Titolo"), strokes = denseLayer(86f, true))
    val budget = PrintBudget(2_000_000L)
    val words = PrintText(app, page)
    val layers = budget.plan(page, printSlices(page, true, words.lines), words)
    budget.allocate(layers)
    assertFalse(layers.single().rasterInk)
    assertTrue(requireNotNull(layers.single().foreground).rasterInk)
  }

  // L4: handwriting right at the corners of a strip fitted to it stays hidden on the sheet, in
  // the thumbnail and under Word's tape layer.
  @Test fun handwritingAtTheCornersOfAFittedStripStaysCovered() = runBlocking(Dispatchers.IO) {
    val letters = listOf(38f, 120f, 210f, 300f, 374f).map { x ->
      PenStroke(brush = Brush.MONOLINE, color = Color.RED, width = 3f, points = InkPoints.Builder().apply {
        add(x, 66f, 0)
        add(x + 2f, 94f, 10)
      }.build())
    }
    val boxes = dev.pampa.pampanotes.core.quaderno.ink.TapeFitting.inkBoxes(letters)
    // The thick tape (36) over letters 31 high: fitted to exactly their height.
    val drawn = PenStroke(brush = Brush.TAPE, color = Color.GREEN, width = 36f, points = InkPoints.Builder().apply {
      add(52f, 80f, 0)
      add(362f, 80f, 10)
    }.build())
    val text = dev.pampa.pampanotes.core.quaderno.ink.TapeFitting.text(emptyList(), boxes, 52f, 362f, 80f)
    val strip = dev.pampa.pampanotes.core.quaderno.ink.TapeFitting.fit(drawn, text, drawn.width)
    assertEquals(31f, strip.width, .01f)
    // The letters at both ends reach into the square ends of the strip, and up to its edges.
    assertTrue(38f > 52f - strip.width / 2 && 376f < 362f + strip.width / 2)
    val page = NotePage(width = 512f, height = 512f, text = PageText("Titolo"), strokes = letters + strip)
    val probes = letters.flatMap { stroke -> listOf(0f, .5f, 1f).map { t ->
      stroke.points.x(0) + (stroke.points.x(1) - stroke.points.x(0)) * t to
        stroke.points.y(0) + (stroke.points.y(1) - stroke.points.y(0)) * t
    } }
    fun Bitmap.assertHidden(where: String) = probes.forEach { (x, y) ->
      val pixel = sample(x.toInt(), y.toInt())
      assertFalse("$where shows ink at ($x, $y)", Color.red(pixel) > Color.green(pixel) + 60)
    }
    NotebookSheet(app).checkFrame(page, false) { assertHidden("Sheet") }
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)))
    thumbnail(note) { assertHidden("Thumbnail") }
    val target = folder.newFile("corners.docx")
    assertEquals(1, NotebookFiles(app, store, media)
      .export(ExportRequest(listOf(note.info.id), false, NotebookFormat.WORD), Uri.fromFile(target)).completed)
    ZipFile(target).use { zip ->
      val images = zip.entries().asSequence().filter { it.name.startsWith("word/media/") }.toList()
      val tape = images.map { entry -> zip.getInputStream(entry).use { requireNotNull(BitmapFactory.decodeStream(it)) } }
        .single { bitmap -> Color.alpha(bitmap.sample(8, 8)) == 0 }
      try {
        probes.forEach { (x, y) ->
          assertEquals("Word tape layer at ($x, $y)", 255, Color.alpha(tape.sample(x.toInt(), y.toInt())))
        }
      } finally { tape.recycle() }
    }
  }

  // M3: a decorated strip costs its outline and its pattern in the PDF, not just two points.
  @Test fun decoratedTapesOnTextAreRasterizedWhenTheyExceedTheBudget() = runBlocking {
    val tapes = List(80) { i ->
      PenStroke(brush = Brush.TAPE, color = 0xffffd6c2.toInt(), width = 40f, tape = TapeStyle(TapePattern.DOTS),
        points = InkPoints.Builder().apply {
          add(40f, 60f + i * 9f, 0)
          add(560f, 60f + i * 9f, 10)
        }.build())
    }
    val page = NotePage(width = 595f, height = 842f, text = PageText("Titolo"), strokes = tapes)
    val budget = PrintBudget(2_000_000L)
    val words = PrintText(app, page)
    val layers = budget.plan(page, printSlices(page, true, words.lines), words)
    budget.allocate(layers)
    assertTrue(layers.any { it.foreground?.rasterInk == true || it.rasterInk })
  }
}
