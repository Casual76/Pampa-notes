package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class NotebookPrintTextTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()

  @Test fun listMarginsAndScriptPositionsUseTheSameLinesAsTheEditorIncludingRtl() {
    val value = "אחד\n" + "testo lungo ".repeat(9) + "\nx2\nH2O"
    val source = PageTextEditor(PageText(value))
    source.select(0, value.length)
    source.toggleList(ParagraphList.NUMBERED)
    source.changeIndent(1)
    source.select(0, 3)
    source.applyPreset(TextPreset.TITLE)
    source.select(4)
    source.setAlignment(ParagraphAlignment.CENTER)
    source.select(value.length - 5, value.length - 4)
    source.toggleScript(TextScript.SUPERSCRIPT)
    source.toggleList(ParagraphList.CHECKLIST)
    source.toggleChecked()
    source.select(value.length - 2, value.length - 1)
    source.toggleScript(TextScript.SUBSCRIPT)
    source.toggleList(ParagraphList.BULLET)
    val page = NotePage(width = 520f, text = source.page)
    val body = PrintText(context, page)
    val enlarged = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
      fontScale = 2f
    })
    val editor = NotebookTextView(enlarged)
    editor.bind(source.page, dark = false)
    editor.measure(MeasureSpec.makeMeasureSpec(520, MeasureSpec.EXACTLY), 0)
    editor.layout(0, 0, editor.measuredWidth, editor.measuredHeight)
    val lines = requireNotNull(editor.layout)
    assertTrue(lines.getPrimaryHorizontal(0) < lines.width - 70)
    assertTrue(lines.getPrimaryHorizontal(value.length - 3) > 70)
    assertEquals(lines.lineCount, body.lines.size)
    body.lines.forEachIndexed { index, line ->
      assertEquals(lines.getLineBottom(index) + NotebookTextView.MARGIN.toFloat(), line.bottom, 0f)
    }
    val bitmap = Bitmap.createBitmap(520, editor.measuredHeight, Bitmap.Config.ARGB_8888)
    body.draw(Canvas(bitmap))
    fun ink(line: Int, xs: IntRange): Boolean {
      val band = body.lines[line]
      return (band.top.toInt() until band.bottom.toInt()).any { y ->
        xs.any { x -> bitmap.getPixel(x, y) != Color.TRANSPARENT }
      }
    }
    assertTrue(ink(0, 375..413))
    assertTrue(ink(lines.lineCount - 2, 106..146))
    assertTrue(ink(lines.lineCount - 1, 106..146))
    val previousCursor = editor.cursorRect()
    editor.bind(source.page, dark = true)
    assertEquals(previousCursor, editor.cursorRect())
    assertEquals(source.page, editor.pageText)
    bitmap.eraseColor(Color.TRANSPARENT)
    editor.draw(Canvas(bitmap))
    val last = body.lines.last()
    assertTrue((last.top.toInt() until last.bottom.toInt()).any { y ->
      (106..146).any { x -> Color.red(bitmap.getPixel(x, y)) > 240 }
    })
    bitmap.recycle()
  }

  @Test fun ilTaglioSegueLeRigheMisurateConDimensioniEStiliDelleditor() {
    val value = List(25) { "Una riga" }.joinToString("\n")
    val text = PageText(value, listOf(
      TextSpan(0, value.length, TextStyle(bold = true, fontSize = 48f)),
      TextSpan(0, 3, TextStyle(italic = true, color = Color.RED, highlight = Color.YELLOW)),
    ))
    val page = NotePage(width = 595f, height = 2200f, text = text)
    val body = PrintText(context, page)
    val editor = NotebookTextView(context)
    editor.bind(text, dark = false)
    editor.measure(MeasureSpec.makeMeasureSpec(595, MeasureSpec.EXACTLY), 0)
    editor.layout(0, 0, editor.measuredWidth, editor.measuredHeight)
    val layout = requireNotNull(editor.layout)
    assertEquals(25, body.lines.size)
    body.lines.forEachIndexed { index, line ->
      assertEquals((NotebookTextView.MARGIN + layout.getLineTop(index)).toFloat(), line.top, 0f)
    }
    val cut = printSlices(page, false, body.lines).first().bottom
    assertTrue(body.lines.any { it.bottom == cut })
    val bitmap = Bitmap.createBitmap(595, 200, Bitmap.Config.ARGB_8888)
    body.draw(Canvas(bitmap))
    assertEquals(Color.TRANSPARENT, bitmap.getPixel(60, 80))
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    assertTrue(Color.RED in pixels)
    assertTrue(Color.YELLOW in pixels)
    bitmap.recycle()
  }

  @Test fun continuousTextCanGrowForPrintingEvenIfTheEditorWasNeverOpened() {
    val page = NotePage(text = PageText("Appunti\n".repeat(150)))
    val text = PrintText(context, page)
    val print = text.forPrint(page, paginated = false)
    assertTrue(print.height > page.height)
    assertTrue(printSlices(print, false, text.lines).size > 1)
    assertThrows(IllegalArgumentException::class.java) { text.forPrint(page, paginated = true) }
    assertEquals(1528f, page.height, .0f)
  }

  @Test fun smallRasterPagesCanShareTheMemoryPoolWithoutArtificiallyUpscaling() {
    val asset = Asset("a".repeat(64), 100, "image/png")
    val page = NotePage(width = 100f, height = 100f, images = listOf(
      PageImage(asset = asset, width = 8f, height = 8f, left = 1f, top = 1f)))
    val budget = PrintBudget()
    repeat(66) { budget.include(page, true) }
    repeat(66) {
      assertTrue(budget.rasterPixels(40_000f) >= 40_000f)
      budget.reserve(160_000)
    }
  }

  @Test fun denseInkUsesOnlyAsManyRasterStripsAsThePdfBudgetRequires() = kotlinx.coroutines.runBlocking {
    val page = syntheticLongSheet()
    val slices = printSlices(page, false)
    val budget = PrintBudget(96L shl 20)
    budget.include(page, true)
    val plan = budget.plan(page, slices)
    budget.allocate(plan)
    assertTrue(plan.any { it.rasterInk })
    assertTrue(plan.any { !it.rasterInk })
    for (layer in plan.filter { it.rasterInk }) {
      val pixels = budget.rasterPixels(layer.desiredPixels)
      assertTrue(pixels >= minOf(384000f, layer.desiredPixels))
      budget.reserve(minOf(pixels, layer.desiredPixels).toLong() * 4)
    }
  }

  @Test fun tinyDrawingsDoNotStealTheMinimumSizeForALargePage() = kotlinx.coroutines.runBlocking {
    val small = NotePage(width = 100f, height = 100f, images = listOf(PageImage(
      asset = Asset("a".repeat(64), 100, "image/png"), width = 8f, height = 8f, left = 1f, top = 1f)))
    val big = small.copy(width = 1200f, height = 2000f)
    val pool = PrintBudget(2500000L)
    val layers = listOf(big, small, small, small).flatMap { page ->
      pool.include(page, true)
      pool.plan(page, printSlices(page, true))
    }
    pool.allocate(layers)
    for (layer in layers) {
      val count = minOf(pool.rasterPixels(layer.desiredPixels), layer.desiredPixels)
      assertTrue(count >= minOf(layer.desiredPixels, 384000f))
      pool.reserve(count.toLong() * 4)
    }
  }
  @Test fun rasterizingDoesNotWaiveThePeakCostOfASingleVeryLargePath() = kotlinx.coroutines.runBlocking {
    val points = InkPoints.Builder(200_000).apply {
      repeat(200_000) { add(40f + it % 50, 25f + it % 100, it) }
    }.build()
    val page = NotePage(strokes = listOf(PenStroke(points = points)))
    val budget = PrintBudget(32L shl 20)
    budget.include(page, true)
    val layers = budget.plan(page, printSlices(page, false))
    assertThrows(IllegalArgumentException::class.java) { budget.allocate(layers) }
    Unit
  }
}

internal fun syntheticLongSheet(): NotePage {
  val strokes = List(5500) { number ->
    val points = InkPoints.Builder(125).apply {
      repeat(125) { i ->
        add(35f + (number % 20) * 70f + i * .4f, 80f + (number / 20) * 138f + (i % 22), i)
      }
    }.build()
    PenStroke(points = points, width = 4f)
  }
  return NotePage(width = 1600f, height = 38454f, text = PageText("Formule"), strokes = strokes)
}
