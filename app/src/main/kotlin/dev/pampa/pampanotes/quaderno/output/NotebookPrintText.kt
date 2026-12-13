package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.graphics.Canvas
import android.text.StaticLayout
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.checkboxAt
import dev.pampa.pampanotes.quaderno.text.clipPhotoSpaces
import dev.pampa.pampanotes.quaderno.text.drawExtraMargins
import dev.pampa.pampanotes.quaderno.text.paperLayout

internal class PrintText(context: Context, page: NotePage, dark: Boolean = false) {
  private val margin = NotebookTextView.MARGIN.toFloat()
  internal val staticLayout: StaticLayout = page.text.paperLayout(context, page.width, dark = dark)
  private val layout get() = staticLayout
  private val hasFigures = page.text.figures.isNotEmpty()
  val lines: List<PrintBand>

  /** N2b (H3) · Trova la casella di controllo sotto (x, y) in coordinate foglio anche su una pagina visibile non attiva. */
  fun checkboxAt(x: Float, y: Float): Int? {
    if (!x.isFinite() || !y.isFinite()) return null
    return (layout.text as? android.text.Spanned)?.checkboxAt(layout, x - margin, (y - margin).toInt())
  }

  init {
    val lastItem = page.text.paragraphs.lastOrNull {
      it.style.quote || it.style.list != ParagraphList.NONE && !it.continuation
    }
    val decoration = when {
      lastItem == null -> 0
      !lastItem.style.quote -> lastItem.start
      else -> page.text.value.indexOf('\n', lastItem.start).takeIf { it >= 0 } ?: page.text.value.length
    }
    val last = layout.getLineForOffset(maxOf(
      page.text.value.indexOfLast { !it.isWhitespace() },
      decoration,
      page.text.figures.lastOrNull()?.offset ?: 0,
    ))
    require(last < 32_768) { "Troppe righe sul foglio" }
    lines = List(last + 1) { PrintBand(layout.getLineTop(it) + margin, layout.getLineBottom(it) + margin) }
  }

  fun intersects(slice: PrintSlice): Boolean =
    slice.top < lines.last().bottom && slice.bottom > lines.first().top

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
      if (hasFigures) layout.clipPhotoSpaces(canvas)
      layout.draw(canvas)
      layout.drawExtraMargins(canvas)
    } finally {
      canvas.restoreToCount(saved)
    }
  }
}
