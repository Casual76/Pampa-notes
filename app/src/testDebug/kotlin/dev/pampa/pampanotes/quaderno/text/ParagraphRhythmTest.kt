package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.text.Layout
import android.text.style.LineHeightSpan
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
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
class ParagraphRhythmTest {
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val paperWidth = 520

  private fun editor(page: PageText) = NotebookTextView(context).apply {
    layoutParams = ViewGroup.LayoutParams(paperWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
    lines(page)
  }

  private fun NotebookTextView.lines(page: PageText): Layout {
    assertTrue(bind(page, false))
    measure(MeasureSpec.makeMeasureSpec(paperWidth, MeasureSpec.EXACTLY), 0)
    layout(0, 0, measuredWidth, measuredHeight)
    return requireNotNull(layout)
  }

  private fun checkLines(plain: Layout, view: NotebookTextView, page: PageText) {
    val live = view.lines(page)
    val print = page.paperLayout(context, paperWidth.toFloat())
    assertEquals(plain.lineCount, live.lineCount)
    assertEquals(plain.lineCount, print.lineCount)
    var shift = 0
    for (line in 0 until plain.lineCount) {
      val start = plain.getLineStart(line)
      val end = plain.getLineEnd(line)
      val paragraph = page.value.lastIndexOf('\n', start - 1) + 1
      val percent = page.paragraphs.firstOrNull { it.start == paragraph }?.style?.lineSpacing ?: 100
      val height = plain.getLineBottom(line) - plain.getLineTop(line) +
        (if (line == 0) plain.topPadding else 0) - (if (line == plain.lineCount - 1) plain.bottomPadding else 0)
      val extra = if (start == end) 0 else (height * (percent - 100) + 50) / 100
      val space = page.figures.singleOrNull { it.offset in start until end }?.height ?: 0
      for (layout in listOf(live, print)) {
        val label = "${layout.javaClass.simpleName} line $line at $percent%"
        assertEquals(label, start, layout.getLineStart(line))
        assertEquals(label, end, layout.getLineEnd(line))
        assertEquals(label, plain.getLineTop(line) + shift, layout.getLineTop(line))
        assertEquals(label, plain.getLineBaseline(line) + shift, layout.getLineBaseline(line))
        assertEquals(label, plain.getLineBottom(line) + shift + extra, layout.textBottom(line))
        assertEquals(label, plain.getLineBottom(line) + shift + extra + space, layout.getLineBottom(line))
      }
      shift += extra + space
    }
  }

  @Test fun changingSpacingAfterLayingOutPhotosScalesEachWrappedLineOnceAndKeepsTheEditable() {
    val value = "\n" + "Lungo testo da mandare a capo ".repeat(6) + "\r\n\nZ\n"
    val plain = PageText(value, spans = listOf(TextSpan(1, value.indexOf('\r'), TextStyle(fontSize = 42f, bold = true))))
    val reference = editor(plain).layout!!
    val breaks = value.indices.filter { value[it] == '\n' }
    assertTrue(reference.lineCount > breaks.size + 5)
    val photos = plain.copy(figures = breaks.mapIndexed { i, at -> TextFigure(at, 173 + i) })
    val view = editor(photos)
    val editable = view.text
    val spaces = editable.getSpans(0, value.length, LineHeightSpan::class.java)
    view.setSelection(value.length, 0)
    for (percent in listOf(200, 115, 150, 100)) {
      val page = photos.copy(paragraphs = (listOf(0) + breaks.map { it + 1 }).map {
        ParagraphSpan(it, ParagraphStyle(lineSpacing = percent))
      })
      checkLines(reference, view, page)
      assertSame(editable, view.text)
      assertEquals(breaks, spaces.map { editable.getSpanStart(it) })
      assertEquals(value.length, view.selectionStart)
      assertEquals(0, view.selectionEnd)
    }
  }

  @Test fun adjacentStylesUseEachLinesOwnMetricsIncludingTheLastLineWithoutLf() {
    val value = "Uno\n" + "due tre quattro ".repeat(7) + "\nFine"
    val last = value.lastIndexOf('\n') + 1
    val plain = PageText(value, spans = listOf(
      TextSpan(8, 24, TextStyle(fontSize = 58f)),
      TextSpan(48, 86, TextStyle(fontSize = 48f, script = TextScript.SUBSCRIPT)),
      TextSpan(last, value.length, TextStyle(fontSize = 36f, italic = true))))
    val photos = plain.copy(figures = listOf(TextFigure(last - 1, 237)))
    val page = photos.copy(paragraphs = listOf(
      ParagraphSpan(0, ParagraphStyle(lineSpacing = 115)),
      ParagraphSpan(4, ParagraphStyle(lineSpacing = 150)),
      ParagraphSpan(last, ParagraphStyle(lineSpacing = 200))))
    val reference = editor(plain).layout!!
    val view = editor(page)
    checkLines(reference, view, page)
    checkLines(reference, view, photos)
  }

  @Test fun wrappedRtlFallbackAndFinalLfKeepTheNativeFontPadding() {
    val plain = PageText("אחד שניים ".repeat(9) + "\n")
    val page = plain.copy(paragraphs = listOf(
      ParagraphSpan(0, ParagraphStyle(lineSpacing = 200)),
      ParagraphSpan(plain.value.length, ParagraphStyle(quote = true, lineSpacing = 115))))
    val view = editor(page)
    val reference = editor(plain).layout!!
    checkLines(reference, view, page)
    checkLines(reference, view, plain)
    checkLines(reference, view, page)
    view.text.append("abc")
    val last = view.lines(view.pageText)
    assertEquals(32f, last.getPrimaryHorizontal(plain.value.length), 1f)
  }

  @Test fun quoteFollowsTheLeadingEdgeOfEveryLineOutsideTheCheckboxAndStopsAtThePhoto() {
    val value = "uno due tre ".repeat(6) + "\n" + "אחד שניים ".repeat(6)
    val lf = value.indexOf('\n')
    val style = ParagraphStyle(indent = 1, list = ParagraphList.CHECKLIST, quote = true, lineSpacing = 150)
    val page = PageText(value, paragraphs = listOf(ParagraphSpan(0, style), ParagraphSpan(lf + 1, style)),
      figures = listOf(TextFigure(lf, 160)))
    val view = editor(page)
    val layout = view.layout!!
    val print = PrintText(context, NotePage(width = paperWidth.toFloat(), text = page))
    val margin = NotebookTextView.MARGIN
    assertTrue(layout.lineCount > 3)
    val bitmap = Bitmap.createBitmap(paperWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
    try {
      for (draw in listOf(view::draw, print::draw)) {
        bitmap.eraseColor(Color.TRANSPARENT)
        draw(Canvas(bitmap))
        for (line in 0 until layout.lineCount) {
          val start = layout.getLineStart(line)
          val dir = layout.getParagraphDirection(line)
          if (Build.VERSION.SDK_INT >= 28) assertEquals(if (start <= lf) 1 else -1, dir)
          val edge = if (dir == 1) 0 else layout.width
          val x = edge + dir * (42 + 16)
          val y = layout.getLineBaseline(line)
          val alpha = Color.alpha(bitmap.getPixel(margin + x, margin + y))
          assertTrue("line $line x=$x y=$y alpha=$alpha", alpha in 1..254)
          assertNull(view.text.checkboxAt(layout, x.toFloat(), y))
          if (start == 0 || start == lf + 1) {
            assertEquals((edge + dir * (42 + 32 + 42)).toFloat(), layout.getPrimaryHorizontal(start), 1f)
            assertEquals(start, view.text.checkboxAt(layout, layout.getPrimaryHorizontal(start) - dir * 21, y))
          }
          if (layout.getLineEnd(line) == lf + 1) {
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(margin + x, margin + layout.textBottom(line) + 40))
          }
        }
      }
    } finally {
      bitmap.recycle()
    }
    view.setSelection(value.length, 0)
    val x = margin + layout.getPrimaryHorizontal(0) - 21
    val y = margin + layout.getLineBaseline(0).toFloat()
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
      val event = MotionEvent.obtain(0, 0, action, x, y, 0)
      try { assertTrue(view.onTouchEvent(event)) } finally { event.recycle() }
    }
    assertEquals(style.copy(checked = true), view.pageText.paragraphs.first().style)
    assertEquals(value.length, view.selectionStart)
    assertEquals(0, view.selectionEnd)
  }
}
