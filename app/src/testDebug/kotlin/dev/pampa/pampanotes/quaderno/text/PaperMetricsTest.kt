package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.View.MeasureSpec
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.quaderno.output.PrintText
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PaperMetricsTest {
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val width = 420

  private fun editor(context: Context, page: PageText) = NotebookTextView(context).apply {
    val w = this@PaperMetricsTest.width
    layoutParams = ViewGroup.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT)
    assertTrue(bind(page, false))
    measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), 0)
    layout(0, 0, measuredWidth, measuredHeight)
  }

  private fun assertGeometry(context: Context, page: PageText) {
    val view = editor(context, page)
    val print = page.paperLayout(context, width.toFloat())
    val live = requireNotNull(view.layout)
    if (Build.VERSION.SDK_INT >= 35) {
      assertFalse(view.isLocalePreferredLineHeightForMinimumUsed)
      assertFalse(view.useBoundsForWidth)
    }
    assertEquals(print.lineCount, live.lineCount)
    for (i in 0 until live.lineCount) {
      assertEquals("line $i", print.getLineStart(i), live.getLineStart(i))
      assertEquals("baseline $i", print.getLineBaseline(i), live.getLineBaseline(i))
    }
    for (i in 0..page.value.length) {
      assertEquals("position $i", print.getPrimaryHorizontal(i), live.getPrimaryHorizontal(i), .5f)
    }
  }

  @Test fun fiftyLinesKeepThePrintedBaselineInEachDocumentFont() {
    val value = List(50) { "12 × 3 = 36" }.joinToString("\n")
    for (font in TextFont.entries) {
      val span = TextSpan(0, value.length, TextStyle(font = font.id))
      assertGeometry(app, PageText(value, spans = listOf(span)))
    }
  }

  @Test fun systemBoldDoesNotMoveWordsRelativeToTheInk() {
    val config = Configuration(app.resources.configuration).apply { fontWeightAdjustment = 300 }
    val context = ContextThemeWrapper(app.createConfigurationContext(config), android.R.style.Theme_Material_Light_NoActionBar)
    val value = "الدرس الأول في الرياضيات، لنحسب ١٢ × ٣. ".repeat(6)
    assertGeometry(context, PageText(value))
    assertGeometry(context, PageText(value, spans = listOf(TextSpan(1, 21, TextStyle(bold = true)))))
    assertEquals(300, context.resources.configuration.fontWeightAdjustment)
  }

  @Test @Config(sdk = [30, 34, 35])
  fun overhangingLettersAreVisibleAtBothPaperMargins() {
    for ((value, font, align) in listOf(
      Triple("j", TextFont.DEFAULT, ParagraphAlignment.START),
      Triple("f", TextFont.SERIF, ParagraphAlignment.START),
      Triple("12 + 5 = 17", TextFont.DEFAULT, ParagraphAlignment.END),
      Triple("√", TextFont.SERIF, ParagraphAlignment.END),
    )) {
      val page = PageText(value, spans = if (value == "j") emptyList() else listOf(TextSpan(0, value.length,
        TextStyle(font = font.id, fontSize = 48f, italic = value != "√"))),
        paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(alignment = align))))
      val view = editor(app, page)
      val paper = PrintText(app, NotePage(width = width.toFloat(), text = page))
      val expected = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
      val actual = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
      try {
        paper.draw(Canvas(expected))
        view.draw(Canvas(actual))
        assertTrue("$value $font $align", expected.sameAs(actual))
      } finally {
        expected.recycle()
        actual.recycle()
      }
    }
  }

  @Test fun changingBoldOnTheSameViewKeepsThePrintedLayout() {
    val context = ContextThemeWrapper(app.createConfigurationContext(Configuration(app.resources.configuration).apply {
      fontWeightAdjustment = 0
    }), android.R.style.Theme_Material_Light_NoActionBar)
    val page = PageText("الدرس الأول في الرياضيات، لنحسب ١٢ × ٣. ".repeat(3))
    val view = editor(context, page)
    for (weight in listOf(300, 0, 300)) {
      val config = Configuration(context.resources.configuration).apply { fontWeightAdjustment = weight }
      @Suppress("DEPRECATION")
      context.resources.updateConfiguration(config, context.resources.displayMetrics)
      view.dispatchConfigurationChanged(config)
      view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), 0)
      view.layout(0, 0, view.measuredWidth, view.measuredHeight)
      val paper = page.paperLayout(context, width.toFloat())
      assertEquals(paper.paint.typeface, view.paint.typeface)
      assertEquals(paper.lineCount, view.layout.lineCount)
      assertEquals(paper.height, view.layout.height)
    }
  }

  @Test @Config(sdk = [30, 35])
  fun selectionHighlightStaysInsideTheMarginsEvenAtATrailingSpace() {
    val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
    try {
      val host = activity.get()
      val holder = android.widget.FrameLayout(host)
      host.setContentView(holder)
      val view = editor(host, PageText("Hello"))
      holder.addView(view)
      assertTrue(view.focusForTyping(false))
      view.highlightColor = android.graphics.Color.MAGENTA
      view.dispatchWindowFocusChanged(true)
      view.isCursorVisible = false
      for ((w, word) in listOf(375 to "ABCD", 450 to "الرياضيات", 395 to "שלום", 404 to "1234")) {
        val value = List(12) { word }.joinToString(" ")
        assertTrue(view.bind(PageText(value), false))
        view.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), 0)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        view.scrollTo(0, 0)
        fun rendered() = Bitmap.createBitmap(w, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        view.setSelection(0)
        val plain = rendered()
        view.setSelection(0, value.length)
        val selected = rendered()
        try {
          assertFalse("Expected visible selection for $word", plain.sameAs(selected))
          val margin = NotebookTextView.MARGIN
          for (x in 0 until w) {
            if (x in margin until w - margin) continue
            for (y in 0 until selected.height) {
              if (plain.getPixel(x, y) != selected.getPixel(x, y)) fail("$word selection at $x,$y")
            }
          }
        } finally { plain.recycle(); selected.recycle() }
      }
    } finally { activity.pause().stop().destroy() }
  }
}
