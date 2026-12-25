package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.PrintedWords
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.media.PdfPages
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto CQ · The words of a slide go out under its picture, in their place, and not the ones which somebody has covered. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PrintedUnderTest {
  private val pdf = PdfBackground(Asset("a".repeat(64), 100, "application/pdf"), 0)
  private val page = NotePage(width = 1_000f, height = 1_000f, pdf = pdf)

  /** Every letter is as wide as 20 units, from [left] on, in a line which is 40 high. Lines are 100 apart. */
  private fun words(vararg lines: String, left: Float = .1f): FluidPageTextLayout {
    val text = lines.joinToString("\n")
    val boxes = FloatArray(text.length * 4)
    var line = 0
    var column = 0
    for ((i, c) in text.withIndex()) {
      if (c == '\n') { line++; column = 0; continue }
      floatArrayOf(left + column * .02f, .1f + line * .1f, left + (column + 1) * .02f, .14f + line * .1f).copyInto(boxes, i * 4)
      column++
    }
    return FluidPageTextLayout(text, boxes)
  }

  private fun NotePage.printedRuns(layout: FluidPageTextLayout) = runBlocking {
    printedRuns(PrintedWords(pdf!!, layout, width / height, pdfTurns), NotebookInkRenderer(InkIndex(), cachePaths = false))
  }

  private fun line(width: Float, x0: Float, y0: Float, x1: Float, y1: Float, brush: Brush = Brush.TAPE) =
    PenStroke(brush = brush, color = Color.BLACK, width = width, points = InkPoints.Builder().apply { add(x0, y0, 0); add(x1, y1, 9) }.build())

  @Test fun eachWordIsWhereItIsPrinted() {
    val runs = page.printedRuns(words("La luce", "rifrazione"))
    assertEquals(listOf("La", "luce", "rifrazione"), runs.map { it.text })
    assertEquals(listOf(100f, 160f, 100f), runs.map { it.box.left }.map { Math.round(it).toFloat() })
    assertEquals(240, Math.round(runs[1].box.right))
    assertTrue(runs.all { it.quarters == 0 })
    assertTrue("a word ends where the page says so", runs.all { it.space })
    assertTrue(page.printedRuns(FluidPageTextLayout.Empty).isEmpty())
  }

  @Test fun whatIsUnderAPhotoOrATapeStaysThere() {
    val photo = PageImage(asset = Asset("b".repeat(64), 100, "image/png"), left = 150f, top = 90f, width = 120f, height = 60f)
    val all = words("La luce", "rifrazione", "dopo")
    val runs = page.copy(images = listOf(photo), strokes = listOf(line(60f, 90f, 220f, 320f, 220f))).printedRuns(all)
    assertEquals(listOf("La", "dopo"), runs.map { it.text })
    // Its last letters are enough: what is left would say which word it is.
    assertEquals(listOf("La", "luce", "dopo"), page.copy(strokes = listOf(line(60f, 290f, 220f, 400f, 220f))).printedRuns(all).map { it.text })
    // And a black pen which has gone over it as well.
    assertEquals(listOf("La", "luce", "dopo"), page.copy(strokes = listOf(line(60f, 90f, 220f, 320f, 220f, Brush.MONOLINE))).printedRuns(all).map { it.text })
  }

  @Test fun aNoteOnAWordDoesNotHideIt() {
    val all = words("La luce", "rifrazione", "dopo")
    // A line under it, one through it, and a highlighter all over it.
    val notes = listOf(line(5f, 90f, 246f, 320f, 246f, Brush.MONOLINE), line(5f, 90f, 320f, 320f, 320f, Brush.FOUNTAIN), line(60f, 90f, 120f, 320f, 120f, Brush.HIGHLIGHTER))
    assertEquals(4, page.copy(strokes = notes).printedRuns(all).size)
    // A tape between two lines only grazes their letters.
    assertEquals(4, page.copy(strokes = listOf(line(70f, 90f, 170f, 320f, 170f))).printedRuns(all).size)
  }

  /** The body of a handout: letters of 8 units, a comma of 2, and the pen of every day. */
  @Test fun aLineUnderSmallWordsLeavesThemThere() {
    val text = "come, il lume"
    val boxes = FloatArray(text.length * 4)
    for ((i, c) in text.withIndex()) if (c != ' ') {
      val left = .1f + i * .006f
      if (c == ',') floatArrayOf(left, .106f, left + .002f, .110f).copyInto(boxes, i * 4)
      else floatArrayOf(left, if (c == 'l') .095f else .1f, left + if (c in "il") .002f else .005f, .108f).copyInto(boxes, i * 4)
    }
    val layout = FluidPageTextLayout(text, boxes)
    for (note in listOf(line(3.5f, 95f, 109f, 185f, 109f, Brush.MONOLINE), line(3.5f, 95f, 104f, 185f, 104f, Brush.FOUNTAIN), line(9f, 95f, 104f, 185f, 104f, Brush.PENCIL))) {
      assertEquals("${note.brush}", listOf("come,", "il", "lume"), page.copy(strokes = listOf(note)).printedRuns(layout).map { it.text })
    }
    assertTrue("black all over", page.copy(strokes = listOf(line(14f, 95f, 102f, 185f, 102f, Brush.MONOLINE))).printedRuns(layout).isEmpty())
  }

  @Test fun atTheEndOfAVeryLongSheetAWordIsHiddenAllTheSame() {
    val long = page.copy(height = 200_000f)
    val layout = FluidPageTextLayout("a b", floatArrayOf(.1f, 100f / 200_000, .12f, 130f / 200_000, 0f, 0f, 0f, 0f, .1f, 199_900f / 200_000, .12f, 199_930f / 200_000))
    assertEquals(listOf("a", "b"), long.printedRuns(layout).map { it.text })
    assertEquals(listOf("a"), long.copy(strokes = listOf(line(60f, 90f, 199_915f, 200f, 199_915f))).printedRuns(layout).map { it.text })
  }

  @Test fun twoCellsWithNothingInBetweenAreTwoWords() {
    val text = "CapitaleRoma"
    val boxes = FloatArray(text.length * 4)
    for (i in text.indices) { val left = if (i < 8) .1f + i * .015f else .6f + (i - 8) * .015f; floatArrayOf(left, .2f, left + .015f, .24f).copyInto(boxes, i * 4) }
    val layout = FluidPageTextLayout(text, boxes)
    assertEquals(listOf("Capitale" to true, "Roma" to true), page.printedRuns(layout).map { it.text to it.space })
    assertEquals(listOf("Capitale"), page.copy(strokes = listOf(line(60f, 580f, 220f, 700f, 220f))).printedRuns(layout).map { it.text })
  }

  /** «rifra» at the end of a line and «zione» at the beginning of the next, as PDFium gives them: with no end of line in the middle. */
  private fun divided(sign: Char, end: String = ""): FluidPageTextLayout {
    val text = "rifra$sign${end}zione"
    val boxes = FloatArray(text.length * 4)
    for (i in 0..4) floatArrayOf(.8f + i * .02f, .2f, .82f + i * .02f, .24f).copyInto(boxes, i * 4)
    for (i in 0..4) floatArrayOf(.1f + i * .02f, .3f, .12f + i * .02f, .34f).copyInto(boxes, (text.length - 5 + i) * 4)
    return FluidPageTextLayout(text, boxes)
  }

  @Test fun aDividedWordIsOneWordOnTwoLines() {
    for (layout in listOf(divided('\u0002'), divided('\uFFFE'), divided('\u0002', "\r\n"))) {
      val runs = page.printedRuns(layout)
      assertEquals(listOf("rifra-", "zione"), runs.map { it.text })
      assertEquals("nothing in between", listOf(false, true), runs.map { it.space })
      assertTrue("each on its line", runs.all { it.box.height < 60f && it.box.width < 150f })
      for (y in listOf(220f, 320f)) assertTrue("half of it is hidden", page.copy(strokes = listOf(line(60f, 60f, y, 960f, y))).printedRuns(layout).isEmpty())
    }
  }

  @Test fun theWordsOfALineStandOnTheSameLine() {
    val text = "la pag. a"
    val boxes = FloatArray(text.length * 4)
    val tops = mapOf('l' to .098f, 'a' to .105f, 'p' to .105f, 'g' to .105f, '.' to .117f)
    val bottoms = mapOf('l' to .12f, 'a' to .12f, 'p' to .126f, 'g' to .126f, '.' to .12f)
    for ((i, c) in text.withIndex()) if (c != ' ') floatArrayOf(.1f + i * .01f, tops[c]!!, .11f + i * .01f, bottoms[c]!!).copyInto(boxes, i * 4)
    val runs = page.printedRuns(FluidPageTextLayout(text, boxes))
    assertEquals(listOf("la", "pag.", "a"), runs.map { it.text })
    assertEquals(1, runs.map { it.box.top to it.box.bottom }.distinct().size)
    assertTrue("a full stop is below its letter, and the line does not go down", runs.all { it.quarters == 0 })
  }

  @Test fun wordsWithoutAnOrdinarySpace() {
    assertEquals(listOf("uno", "due"), page.printedRuns(words("uno\u00A0due")).map { it.text })
    val han = page.copy(strokes = listOf(line(20f, 108f, 90f, 108f, 150f))).printedRuns(words("\u5149\u7684\u6298\u5C04"))
    assertEquals("every letter by itself", listOf("\u7684", "\u6298", "\u5C04"), han.map { it.text })
    assertFalse(han.first().space)
    // A letter of two units, one with its accent apart, and one which is read from the right.
    for (whole in listOf("\uD840\uDC00", "\u304B\u3099")) assertEquals(listOf(whole), page.printedRuns(words(whole)).map { it.text })
    assertTrue(page.printedRuns(words("\u0648")).single().fromRight)
    assertEquals(listOf("fisica"), page.printedRuns(words("\uFB01sica")).map { it.text })
  }

  @Test fun aLetterAloneLeansAsItsPage() {
    // A sheet scanned on its side: the lines go up. «e» alone does not say it.
    val text = "luce\ne"
    val boxes = FloatArray(text.length * 4)
    for (i in 0..3) floatArrayOf(.1f, .8f - i * .02f, .14f, .82f - i * .02f).copyInto(boxes, i * 4)
    floatArrayOf(.2f, .8f, .24f, .82f).copyInto(boxes, 5 * 4)
    assertEquals(listOf(3, 3), page.printedRuns(FluidPageTextLayout(text, boxes)).map { it.quarters })
    assertEquals("held as it is read", listOf(0, 0), page.turnedClockwise()!!.printedRuns(FluidPageTextLayout(text, boxes)).map { it.quarters })
  }

  @get:Rule val temp = TemporaryFolder()

  /** A reader which stops on the words. [asked] counts how many times it has been asked for them. */
  private inner class Reader(val failing: Boolean, override val encrypted: Boolean, val asked: AtomicInteger) : NotebookPdf, FluidPageText {
    private var dead = false
    override val count = 9
    override val locked = false
    override suspend fun size(index: Int) = IntSize(200, 200)
    override suspend fun render(index: Int, target: IntSize): ImageBitmap {
      check(!dead) { "The reader has stopped" }
      return Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    override suspend fun pageText(index: Int): FluidPageTextLayout {
      asked.incrementAndGet()
      if (failing) { dead = true; throw IOException("simulated") }
      return words("luce")
    }
    override fun close() = Unit
  }

  private fun pages(failing: Boolean, encrypted: Boolean, asked: AtomicInteger, block: suspend (PdfPages, String, Asset) -> Unit) = runBlocking {
    val file = temp.newFile().apply { writeText("%PDF-1.7\n%%EOF\n") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "application/pdf")
    val store = NotebookStore(temp.newFolder())
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(NotePage(width = 200f, height = 200f, pdf = PdfBackground(asset, 0)))), mapOf(asset.sha256 to file))
    NotebookMedia(ApplicationProvider.getApplicationContext(), store) { _, _ -> Reader(failing, encrypted, asked) }.pdfPages().use { block(it, note.info.id, asset) }
  }

  @Test fun thePicturesComeAlsoWhenTheWordsDoNot() {
    val asked = AtomicInteger()
    var charged = 0L
    pages(failing = true, encrypted = false, asked) { pages, note, asset ->
      for (index in 0..4) {
        assertNull(pages.words(note, asset, index) { charged += it })
        pages.render(note, asset, index, 100) { charged += it }.recycle()
      }
      assertEquals("read once, and paid once", asset.bytes, charged)
    }
    assertEquals("after two pages nobody asks any more", 2, asked.get())
    pages(failing = true, encrypted = false, asked) { pages, note, asset ->
      for (index in 0..3) pages.words(note, asset, index)
      assertEquals(4, asked.get())
      // Another PDF in the same export has done nothing wrong. This one is not in the note, and it is known only when it is opened.
      val other = asset.copy(sha256 = "c".repeat(64))
      assertTrue("it is asked for", runCatching { pages.words(note, other, 0) }.isFailure)
    }
  }

  @Test fun theWordsWhichCannotBeCopiedStayInThePicture() {
    val asked = AtomicInteger()
    pages(failing = false, encrypted = true, asked) { pages, note, asset -> assertNull(pages.words(note, asset, 0)) }
    assertEquals(0, asked.get())
    pages(failing = false, encrypted = false, asked) { pages, note, asset -> assertEquals("luce", pages.words(note, asset, 0)?.text) }
  }

  @Test fun aTurnedPageTakesItsWordsAlong() {
    val wide = NotePage(width = 1_000f, height = 1_000f, pdf = pdf).turnedClockwise()!!
    // At the top on the left of the PDF, a quarter clockwise: at the top on the right.
    val photo = PageImage(asset = Asset("b".repeat(64), 100, "image/png"), left = 840f, top = 80f, width = 100f, height = 70f)
    assertEquals(listOf("luce"), wide.copy(images = listOf(photo)).printedRuns(words("La luce")).map { it.text })
  }

  /** The box of a word without tall letters is low: the word grows, it is not pulled, or whoever copies it finds no space after it. */
  @Test fun aWordInALowBoxGrowsAroundItsMiddle() {
    val bitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    try {
      for (times in listOf(.6f, 1f, 1.5f, 2f)) {
        bitmap.eraseColor(Color.WHITE)
        val natural = Paint(paint).apply { textSize = 40f; flags = flags or Paint.LINEAR_TEXT_FLAG or Paint.SUBPIXEL_TEXT_FLAG }.measureText("nnnn")
        val box = androidx.compose.ui.geometry.Rect(50f, 180f, 50f + natural * times, 220f)
        Canvas(bitmap).drawPrintedRuns(listOf(PrintedRun("nnnn", box, 0, fromRight = false, space = false)), paint)
        assertEquals("$times", 1f, paint.textScaleX, .001f)
        assertEquals(40f * times, paint.textSize, .1f)
        val rows = (0 until 400).filter { y -> (0 until 400).any { x -> Color.red(bitmap.getPixel(x, y)) < 128 } }
        val columns = (0 until 400).filter { x -> (0 until 400).any { y -> Color.red(bitmap.getPixel(x, y)) < 128 } }
        assertTrue("$times: $columns", columns.first() >= 48 && columns.last() in (box.right - 8 * times).toInt()..(box.right + 2).toInt())
        // Letters without a tail nor a head: a little under the middle, by as much as they have grown and not more.
        assertEquals("$times: $rows", 200f + 40 * times * .08f, (rows.first() + rows.last()) / 2f, 40 * times * .08f)
      }
    } finally { bitmap.recycle() }
  }

  @Test fun theyAreDrawnInTheirBox() {
    fun ink(page: NotePage, layout: FluidPageTextLayout): List<Pair<Int, Int>> {
      val bitmap = Bitmap.createBitmap(1_000, 1_000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
      Canvas(bitmap).drawPrintedRuns(page.printedRuns(layout), Paint(Paint.ANTI_ALIAS_FLAG))
      return buildList { for (y in 0 until 1_000 step 2) for (x in 0 until 1_000 step 2) if (Color.red(bitmap.getPixel(x, y)) < 128) add(x to y) }.also { bitmap.recycle() }
    }
    val upright = ink(page, words("rifrazione"))
    assertTrue(upright.isNotEmpty() && upright.all { (x, y) -> x in 95..305 && y in 85..160 })
    assertTrue("as wide as it is printed", upright.maxOf { it.first } - upright.minOf { it.first } > 170)
    val turned = ink(page.turnedClockwise()!!, words("rifrazione"))
    assertTrue(turned.isNotEmpty() && turned.all { (x, y) -> x in 840..915 && y in 95..305 })
  }
}
