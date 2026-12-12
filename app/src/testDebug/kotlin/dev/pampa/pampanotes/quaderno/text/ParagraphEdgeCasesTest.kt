package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.quaderno.output.PrintText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 34, 35], application = Application::class)
class ParagraphEdgeCasesTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val width = 595
  private val margin = NotebookTextView.MARGIN
  private val quote = ParagraphStyle(lineSpacing = 200, quote = true)

  private fun field(text: PageText) = NotebookTextView(context).also {
    it.layoutParams = android.view.ViewGroup.LayoutParams(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
    it.bind(text, false)
    it.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), 0)
    it.layout(0, 0, it.measuredWidth, it.measuredHeight)
  }

  private fun drawn(height: Int, paint: (Canvas) -> Unit): Bitmap {
    val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    result.eraseColor(Color.WHITE)
    paint(Canvas(result))
    return result
  }

  private fun Bitmap.hasMark(x: IntRange, y: IntRange): Boolean =
    y.any { row -> x.any { col -> Color.red(getPixel(col, row)) < 225 } }

  @Test fun verticalPhotoOnAnEmptyDoubleSpacedSheetStillFitsTheFirstPage() {
    val input = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
      left = 20f, top = 60f, width = 336.8f, height = 673.6f)
    for (spaced in listOf(quote, quote.copy(quote = false), quote.copy(list = ParagraphList.CHECKLIST))) {
      val text = PageText("", paragraphs = listOf(ParagraphSpan(0, spaced)))
      val page = NotePage(width = width.toFloat(), height = 842f, text = text)
      val fitted = page.fitTextPhoto(context, input, 0, true)
      val inserted = PageTextEditor(text).apply { replace(0, 0, "\n") }.page
      val occupied = inserted.copy(figures = listOf(TextFigure(0, kotlin.math.ceil(fitted.height).toInt() + 24, fitted.id)))
      val result = page.copy(text = occupied, images = listOf(fitted)).layoutFigures(context, true)
      assertSame(result, PrintText(context, result).forPrint(result, true))
      assertEquals(2f, fitted.height / fitted.width, .001f)
      assertTrue(result.images.single().top + fitted.height < 842 - margin)
    }
  }

  @Test fun aQuotedLastEmptyLineContributesToPageBreaksAndPrintBands() {
    val text = PageText("A\n\n\n\n", paragraphs = listOf(ParagraphSpan(4, quote)))
    val page = NotePage(width = width.toFloat(), height = 187f, text = text)
    val print = PrintText(context, page)
    assertEquals(4, print.lines.size)
    assertThrows(IllegalArgumentException::class.java) { print.forPrint(page, true) }
    val fit = print.forPrint(page, false)
    val bitmap = drawn(fit.height.toInt()) { print.draw(it) }
    val band = print.lines.last()
    assertTrue(bitmap.hasMark(margin..margin + 32, band.top.toInt() until band.bottom.toInt()))
  }

  @Test fun aTrailingEmptyChecklistRemainsTappableAlignedAndVisibleInBothLayouts() {
    val style = quote.copy(list = ParagraphList.CHECKLIST)
    val text = PageText("Uno\n", paragraphs = listOf(ParagraphSpan(0, style), ParagraphSpan(4, style)))
    val editor = field(text)
    editor.setSelection(4)
    val layout = requireNotNull(editor.layout)
    val top = margin + layout.getLineTop(1)
    val bottom = margin + layout.getLineBottom(1)
    val y = (top + bottom) / 2f
    val x = margin + 32 + 21f
    assertEquals(margin + 32 + 42, editor.cursorRect()!!.left)
    val print = PrintText(context, NotePage(width = width.toFloat(), text = text))
    for (image in listOf(drawn(editor.height, editor::draw), drawn(editor.height, print::draw))) {
      assertTrue(image.hasMark(margin..margin + 30, top until bottom))
      assertTrue(image.hasMark(margin + 33..margin + 73, top until bottom))
    }
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
      val touch = MotionEvent.obtain(0, 0, action, x, y, 0)
      try { assertTrue(editor.onTouchEvent(touch)) } finally { touch.recycle() }
    }
    assertTrue(editor.pageText.paragraphs.last().style.checked)
    assertFalse(editor.pageText.paragraphs.first().style.checked)
    assertEquals("Uno\n", editor.text.toString())
  }

  @Test fun anRtlQuoteContinuedWithLatinLettersKeepsItsLogicalBorder() {
    val original = PageText("אבג abc", paragraphs = listOf(ParagraphSpan(0, quote.copy(list = ParagraphList.NUMBERED))))
    val continued = original.slice(4, 7)
    assertEquals(true, continued.paragraphs.single().rtl)
    val editor = field(continued)
    val print = PrintText(context, NotePage(width = width.toFloat(), text = continued))
    for (bitmap in listOf(drawn(editor.height, editor::draw), drawn(editor.height, print::draw))) {
      val rows = margin until margin + 5
      assertTrue(bitmap.hasMark((width - margin - 32) until width, rows))
      assertFalse(bitmap.hasMark(0..margin + 32, rows))
    }
  }
}
