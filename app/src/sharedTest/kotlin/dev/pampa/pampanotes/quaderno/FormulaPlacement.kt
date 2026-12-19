package dev.pampa.pampanotes.quaderno

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.text.Layout
import android.view.View.MeasureSpec
import android.view.ViewGroup
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.paperLayout
import java.util.Locale
import org.junit.Assert.*

/** Same document coordinates with the window in Italian and Arabic, both on paper and in the active editor. */
internal fun checkFormulaPlacement(context: Context, width: Int, dark: Boolean) {
  val formula = "001. 2 + 5 = 7\n(6 × 3) : (54 ÷ 3)\n2.71828"
  val value = formula + "\nالعربية 2026\n12 + 5\nEnglish\n\n"
  val arabic = formula.length + 1
  val page = PageText(value, spans = listOf(TextSpan(1, 7, TextStyle(italic = true, fontSize = 34f))),
    paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.NUMBERED, lineSpacing = 115)),
      ParagraphSpan(arabic, ParagraphStyle(quote = true))),
    figures = listOf(TextFigure(value.indexOf('\n'), 110)))
  var baseline: Layout? = null
  for (locale in listOf(Locale.ITALIAN, Locale.forLanguageTag("ar"))) {
    val config = Configuration(context.resources.configuration).apply {
      setLocale(locale)
      fontScale = if (locale == Locale.ITALIAN) 1f else 2f
    }
    val local = context.createConfigurationContext(config)
    val print = page.paperLayout(local, width.toFloat())
    val view = NotebookTextView(local).apply {
      layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
      layoutDirection = config.layoutDirection
      assertTrue(bind(page, dark))
      measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), 0)
      layout(0, 0, measuredWidth, measuredHeight)
    }
    val live = requireNotNull(view.layout)
    val expected = baseline ?: print.also { baseline = it }
    for (layout in listOf(live, print)) {
      assertEquals(expected.lineCount, layout.lineCount)
      assertEquals(Layout.DIR_RIGHT_TO_LEFT, layout.getParagraphDirection(layout.getLineForOffset(arabic)))
      for (i in 0 until expected.lineCount) {
        val label = "$locale, width $width, line $i"
        assertEquals(label, expected.getLineStart(i), layout.getLineStart(i))
        assertEquals(label, expected.getLineEnd(i), layout.getLineEnd(i))
        assertEquals(label, expected.getLineBaseline(i), layout.getLineBaseline(i))
        assertEquals(label, expected.getParagraphDirection(i), layout.getParagraphDirection(i))
        assertEquals(label, expected.getLineLeft(i), layout.getLineLeft(i), .5f)
        assertEquals(label, expected.getLineRight(i), layout.getLineRight(i), .5f)
      }
      for (offset in 0..value.length) {
        assertEquals("$locale, offset $offset", expected.getPrimaryHorizontal(offset),
          layout.getPrimaryHorizontal(offset), .5f)
      }
    }
    assertEquals(value, view.text.toString())
  }
}

/** A short formula on fifty lines makes even a one-pixel difference in line height visible. */
internal fun checkPaperBaselines(context: Context) {
  val config = Configuration(context.resources.configuration).apply {
    if (Build.VERSION.SDK_INT >= 31) fontWeightAdjustment = 300
  }
  val local = context.createConfigurationContext(config)
  val text = List(50) { "12 × 3 = 36" }.joinToString("\n")
  for (font in TextFont.entries) {
    val page = PageText(text, spans = listOf(TextSpan(0, text.length, TextStyle(font = font.id))))
    val print = page.paperLayout(local, 420f)
    val view = NotebookTextView(local).apply {
      layoutParams = ViewGroup.LayoutParams(420, ViewGroup.LayoutParams.WRAP_CONTENT)
      assertTrue(bind(page, false))
      measure(MeasureSpec.makeMeasureSpec(420, MeasureSpec.EXACTLY), 0)
      layout(0, 0, measuredWidth, measuredHeight)
    }
    val live = requireNotNull(view.layout)
    assertEquals(50, print.lineCount)
    assertEquals(print.lineCount, live.lineCount)
    for (line in 0 until print.lineCount) {
      assertEquals("baseline $font $line", print.getLineBaseline(line), live.getLineBaseline(line))
      assertEquals("right $font $line", print.getLineRight(line), live.getLineRight(line), .5f)
    }
  }
}
