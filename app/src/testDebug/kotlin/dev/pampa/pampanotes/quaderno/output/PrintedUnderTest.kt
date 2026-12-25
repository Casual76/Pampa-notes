package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test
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

  @Test fun eachWordIsWhereItIsPrinted() {
    val runs = page.printedRuns(words("La luce", "rifrazione"))
    assertEquals(listOf("La", "luce", "rifrazione"), runs.map { it.text })
    assertEquals(listOf(100f, 160f, 100f), runs.map { it.box.left }.map { Math.round(it).toFloat() })
    assertEquals(240, Math.round(runs[1].box.right))
    assertTrue(runs.all { it.quarters == 0 })
    assertEquals("only of this part of the page", listOf("rifrazione"), page.printedRuns(words("La luce", "rifrazione"), top = 180f).map { it.text })
    assertTrue(page.printedRuns(FluidPageTextLayout.Empty).isEmpty())
  }

  @Test fun whatIsUnderAPhotoOrATapeStaysThere() {
    val photo = PageImage(asset = Asset("b".repeat(64), 100, "image/png"), left = 150f, top = 90f, width = 120f, height = 60f)
    val tape = PenStroke(brush = Brush.TAPE, color = Color.YELLOW, width = 60f, points = InkPoints.Builder().apply { add(90f, 220f, 0); add(320f, 220f, 9) }.build())
    val runs = page.copy(images = listOf(photo), strokes = listOf(tape)).printedRuns(words("La luce", "rifrazione", "dopo"))
    assertEquals(listOf("La", "dopo"), runs.map { it.text })
    // A pen over a word does not hide it: it is a note on it.
    assertEquals(4, page.copy(strokes = listOf(tape.copy(brush = Brush.MONOLINE))).printedRuns(words("La luce", "rifrazione", "dopo")).size)
  }

  @Test fun aTurnedPageTakesItsWordsAlong() {
    val wide = NotePage(width = 1_000f, height = 1_000f, pdf = pdf).turnedClockwise()!!
    // At the top on the left of the PDF, a quarter clockwise: at the top on the right.
    val photo = PageImage(asset = Asset("b".repeat(64), 100, "image/png"), left = 840f, top = 80f, width = 100f, height = 80f)
    assertEquals(listOf("luce"), wide.copy(images = listOf(photo)).printedRuns(words("La luce")).map { it.text })
  }

  @Test fun theyAreDrawnInTheirBox() {
    fun ink(page: NotePage, layout: FluidPageTextLayout): List<Pair<Int, Int>> {
      val bitmap = Bitmap.createBitmap(1_000, 1_000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
      Canvas(bitmap).drawPrintedRuns(page, page.printedRuns(layout), Paint(Paint.ANTI_ALIAS_FLAG))
      return buildList { for (y in 0 until 1_000 step 2) for (x in 0 until 1_000 step 2) if (Color.red(bitmap.getPixel(x, y)) < 128) add(x to y) }.also { bitmap.recycle() }
    }
    val upright = ink(page, words("rifrazione"))
    assertTrue(upright.isNotEmpty() && upright.all { (x, y) -> x in 95..305 && y in 85..160 })
    assertTrue("as wide as it is printed", upright.maxOf { it.first } - upright.minOf { it.first } > 170)
    val turned = ink(page.turnedClockwise()!!, words("rifrazione"))
    assertTrue(turned.isNotEmpty() && turned.all { (x, y) -> x in 840..915 && y in 95..305 })
  }
}
