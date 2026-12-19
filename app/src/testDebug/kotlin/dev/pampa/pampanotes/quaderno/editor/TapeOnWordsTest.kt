package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
class TapeOnWordsTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val sheet = NotebookSheet(app)
  private val tools = NotebookTools(selected = EditorTool.TAPE, tapeStraight = true, tapeFitText = true)
  private val small = TextStyle(fontSize = 12f)
  private val large = TextStyle(fontSize = 60f)

  private fun show(page: NotePage) {
    sheet.bind(page, tools, false, false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun cover(
    y: Float, left: Float = 72f, right: Float = 192f, width: Float = 36f,
  ): PenStroke = sheet.placer.place(
    PenStroke(id = "strip", brush = Brush.TAPE, width = width, points = InkPoints.Builder(2).apply {
      add(left, y, 0); add(right, y, 32)
    }.buildOwned()), tools)

  private fun expectWord(page: NotePage, target: String, size: Float, blank: Boolean = false) {
    show(page)
    val editor = sheet.editor
    val layout = requireNotNull(editor.layout)
    val start = page.text.value.indexOf(target)
    val line = layout.getLineForOffset(start)
    val font = TextPaint(editor.paint).apply { textSize = size }.fontMetricsInt
    val center = editor.totalPaddingTop + layout.getLineBaseline(line) + (font.ascent + font.descent) / 2f
    val path = Path()
    val rect = RectF()
    layout.getSelectionPath(start, start + target.length, path)
    @Suppress("DEPRECATION")
    path.computeBounds(rect, true)
    assertTrue(rect.width() > 5)
    val actual = cover(center + 3f, editor.totalPaddingLeft + rect.left + 2, editor.totalPaddingLeft + rect.right - 2)
    assertEquals(if (blank) 36f else (font.descent - font.ascent).toFloat(), actual.width, 1f)
    assertEquals(if (blank) center + 3f else center, actual.points.y(0), 1f)
  }

  @Test fun placingAndRevealingTheSameStripDoesNotMoveTheWords() = runBlocking {
    assertTrue(tapeOnWords(app, folder.newFolder()) in 10f..22f)
  }

  @Test fun theUnstyledLineBreakDoesNotEnlargeTheWord() {
    val page = NotePage(text = PageText("casa\n", spans = listOf(TextSpan(0, 4, small))))
    expectWord(page, "casa", 12f)
    expectWord(page.copy(text = page.text.copy(value = "casa")), "casa", 12f)
  }

  @Test fun largeWordsToEitherSideOfTheStripDoNotAffectItsThickness() {
    for (heading in listOf("luce", "שלום")) {
      val text = PageText("$heading    casa", listOf(TextSpan(0, 4, large), TextSpan(8, 12, small)))
      expectWord(NotePage(text = text), "casa", 12f)
    }
  }

  @Test fun blankSpaceIsNotAWord() {
    val body = "casa                 seconda"
    val page = NotePage(text = PageText(body, listOf(TextSpan(0, body.length, small))))
    expectWord(page, "        ", 12f, blank = true)
  }

  @Test fun aStyleChangeOnTheSamePageInvalidatesTheMeasuredWords() {
    val body = "casa"
    val page = NotePage(text = PageText(body, listOf(TextSpan(0, body.length, small))))
    expectWord(page, body, 12f)
    val changed = TextSpan(0, body.length, TextStyle(fontSize = 22f))
    expectWord(page.copy(text = page.text.copy(spans = listOf(changed))), body, 22f)
    expectWord(page, body, 12f)
  }

  @Test fun emptyPaperAndHandwritingUseTheSameRulesBeforeAndAfterTheFirstFrame() {
    val letters = List(512) { i ->
      PenStroke(id = "ink$i", brush = Brush.FOUNTAIN, width = 3f, points = InkPoints.Builder(2).apply {
        add(100f, 50f * i, 0); add(130f, 50f * i + 14, 14)
      }.buildOwned())
    }
    val observed = object : AbstractList<PenStroke>() {
      var reads = 0
      override val size get() = letters.size
      override fun get(index: Int): PenStroke { reads++; return letters[index] }
    }
    val page = NotePage(height = 36_000f, strokes = observed)
    show(page)
    sheet.inkIndex.prepareSnapshot(observed, Rect(0, 0, 1080, 780))
    observed.reads = 0
    assertEquals(17f, cover(507f).width, 0f)
    assertEquals(17f, cover(15_007f).width, 0f)
    assertEquals(36f, cover(28_007f).width, 0f)
    assertEquals("No full scan needed after drawing the page", 0, observed.reads)
    val next = letters.toMutableList()
    next[10] = next[10].copy(points = next[10].points.translated(400f, 0f))
    show(page.copy(strokes = next))
    assertEquals(36f, cover(507f).width, 0f)
    assertEquals(17f, cover(507f, 450f, 590f).width, 0f)
    show(page)
    assertEquals(17f, cover(507f).width, 0f)
  }

  /** Use painted pixels as an independent reference, including disjoint RTL selections. */
  private fun glyphs(): Bitmap {
    val result = Bitmap.createBitmap(1080, 320, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.translate(sheet.editor.totalPaddingLeft.toFloat(), sheet.editor.totalPaddingTop.toFloat())
    requireNotNull(sheet.editor.layout).draw(canvas)
    return result
  }

  private fun Bitmap.marked(xs: IntRange, ys: IntRange): Boolean =
    xs.any { x -> ys.any { y -> getPixel(x, y) ushr 24 >= 128 } }

  @Test fun noMagnetismInTheWhiteSpaceAboveATitle() {
    val body = "BIG\n" + "casa casa\n".repeat(7)
    show(NotePage(text = PageText(body, listOf(TextSpan(0, 3, large), TextSpan(4, body.length, small)))))
    val pixels = glyphs()
    try {
      assertFalse(pixels.marked(70..130, 50..79))
      assertTrue(pixels.marked(70..130, 80..143))
      for (y in listOf(58f, 62f, 68f, 72f)) {
        val tape = cover(y, 70f, 130f, width = 15f)
        assertEquals(15f, tape.width, 0f)
        assertEquals(y, tape.points.y(0), 0f)
      }
    } finally { pixels.recycle() }
  }

  @Test @Config(sdk = [30, 34])
  fun aSoftBreakAfterASlashDoesNotTurnTheWholeLineIntoATitle() {
    val first = "casa" + " ".repeat(30) + "casa ".repeat(25)
    for (ending in listOf("TEST/ABC", "TEST/\nABC")) {
      val body = first + ending
      show(NotePage(text = PageText(body, listOf(TextSpan(0, first.length, small),
        TextSpan(first.length, body.length, TextStyle(fontSize = 24f))))))
      val layout = requireNotNull(sheet.editor.layout)
      val lineEnd = layout.getLineEnd(0)
      assertEquals("TEST/", body.substring(first.length, lineEnd).trimEnd())
      val y = sheet.editor.totalPaddingTop + layout.getLineBaseline(0) - 4f
      val pixels = glyphs()
      try {
        assertTrue(pixels.marked(66..88, 64..100))
        assertFalse(pixels.marked(118..154, 64..100))
      } finally { pixels.recycle() }
      assertEquals(15f, cover(y, 66f, 88f).width, 1f)
      assertEquals(36f, cover(y, 118f, 154f).width, 0f)
    }
  }

  @Test @Config(sdk = [26, 30, 34])
  fun theMiddleOfADisjointSelectionCanBeBlank() {
    val body = "שלוםabc" + " ".repeat(30) + "casa"
    show(NotePage(text = PageText(body, listOf(TextSpan(0, body.length, small)))))
    val pixels = glyphs()
    try {
      val columns = (0 until pixels.width).filter { x -> pixels.marked(x..x, 64..96) }
      val (a, b) = columns.zipWithNext().maxBy { (left, right) -> right - left }
      assertTrue("No gap in rendered text", b - a > 45)
      val strip = cover(76f, a + 15f, b - 15f)
      assertEquals(36f, strip.width, 0f)
      assertEquals(76f, strip.points.y(0), 0f)
    } finally { pixels.recycle() }
  }

  @Test fun raisedAndLoweredTypeHaveTheHeightOfTheSmallerDigits() {
    val font = TextPaint(sheet.editor.paint).apply { textSize = 18.2f }.fontMetricsInt
    for ((script, shift) in listOf(TextScript.SUPERSCRIPT to -10, TextScript.SUBSCRIPT to 5)) {
      show(NotePage(text = PageText("somma 12", listOf(TextSpan(6, 8, TextStyle(script = script))))))
      val editor = sheet.editor
      val layout = requireNotNull(editor.layout)
      val y = editor.totalPaddingTop + layout.getLineBaseline(0) + shift + (font.ascent + font.descent) / 2f
      val strip = cover(y, editor.totalPaddingLeft + layout.getPrimaryHorizontal(6) + 1,
        editor.totalPaddingLeft + layout.getPrimaryHorizontal(8) - 1)
      assertEquals((font.descent - font.ascent).toFloat(), strip.width, 1f)
      assertEquals(y, strip.points.y(0), 1f)
    }
  }

  @Test @Config(sdk = [26, 30, 34])
  fun tightWordsAndTheSpacesBetweenThemFollowTheRenderedLine() {
    val body = "fi      più      lettere      AV      scritte      caffè      così      bene"
    val page = NotePage(text = PageText(body, listOf(TextSpan(0, body.length, small))))
    show(page)
    val pixels = glyphs()
    try {
      val visible = (0 until pixels.width).filter { x -> pixels.marked(x..x, 64..105) }
      val gaps = visible.zipWithNext().filter { (a, b) -> b - a > 12 }
      assertEquals(7, gaps.size)
      val y = 74f
      for ((a, b) in gaps) {
        assertEquals(36f, cover(y, a + 5f, b - 5f).width, 0f)
        assertEquals(15f, cover(y, a - 3f, a + 1f).width, 1f)
        assertEquals(15f, cover(y, b - 1f, b + 3f).width, 1f)
      }
    } finally { pixels.recycle() }
  }

  @Test fun anEditAtTheEndOfAnIndexedPageDoesNotRequireComparingAllEarlierStrokes() {
    class Observed(private val data: List<PenStroke>) : AbstractList<PenStroke>() {
      var reads = 0
      override val size get() = data.size
      override fun get(index: Int): PenStroke { reads++; return data[index] }
    }
    val lines = List(512) { i ->
      PenStroke(id = "s$i", brush = Brush.FOUNTAIN, width = 3f, points = InkPoints.Builder(2).apply {
        add(100f, 50f * i, 0); add(130f, 50f * i + 14, 14)
      }.buildOwned())
    }
    val first = Observed(lines)
    val second = Observed(lines.dropLast(1) + lines.last().copy(points = lines.last().points.translated(400f, 0f)))
    val page = NotePage(height = 36_000f, strokes = first)
    for (strokes in listOf(first, second, first)) {
      show(page.copy(strokes = strokes))
      sheet.inkIndex.prepareSnapshot(strokes, Rect(0, 25_200, 1080, 25_900))
      first.reads = 0
      second.reads = 0
      assertEquals(if (strokes === first) 17f else 36f, cover(25_557f).width, 0f)
      assertEquals(0, first.reads + second.reads)
    }
  }
}
