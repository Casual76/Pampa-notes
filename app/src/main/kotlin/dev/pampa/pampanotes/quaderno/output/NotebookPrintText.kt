package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.StaticLayout
import android.text.TextPaint
import dev.antigravity.fluidengine.ui.R as EngineR
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.applyParagraphs
import dev.pampa.pampanotes.quaderno.text.applyRuns
import kotlin.math.roundToInt

internal class PrintText(context: Context, page: NotePage) {
  private val margin = NotebookTextView.MARGIN.toFloat()
  private val layout: StaticLayout
  val lines: List<PrintBand>

  init {
    val width = page.width.roundToInt() - 2 * NotebookTextView.MARGIN
    require(width > 0) { "Margini più grandi del foglio" }
    val body = SpannableStringBuilder(page.text.value)
    val bold = context.resources.getFont(EngineR.font.inter_bold)
    body.applyRuns(PageTextEditor(page.text).runs, bold, dark = false)
    body.applyParagraphs(page.text, width)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
      color = Color.BLACK
      typeface = context.resources.getFont(EngineR.font.inter_regular)
      textSize = NotebookTextView.BASE_SIZE
    }
    layout = StaticLayout.Builder.obtain(body, 0, body.length, paint, width)
      .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
      .apply { if (Build.VERSION.SDK_INT >= 28) setUseLineSpacingFromFallbacks(true) }
      .build()
    val lastItem = page.text.paragraphs.lastOrNull {
      it.style.list != ParagraphList.NONE && !it.continuation
    }
    val last = layout.getLineForOffset(maxOf(page.text.value.indexOfLast { !it.isWhitespace() }, lastItem?.start ?: 0))
    require(last < 32_768) { "Troppe righe sul foglio" }
    lines = List(last + 1) { PrintBand(layout.getLineTop(it) + margin, layout.getLineBottom(it) + margin) }
  }

  fun forPrint(page: NotePage, paginated: Boolean): NotePage {
    val bottom = lines.last().bottom + margin
    if (bottom <= page.height) return page
    require(!paginated && bottom <= 10_000_000f) { "Il testo supera il foglio" }
    return page.copy(height = bottom)
  }

  fun draw(canvas: Canvas) {
    val saved = canvas.save()
    try {
      canvas.translate(margin, margin)
      layout.draw(canvas)
    } finally {
      canvas.restoreToCount(saved)
    }
  }
}
