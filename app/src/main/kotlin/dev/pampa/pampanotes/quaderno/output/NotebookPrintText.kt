package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.graphics.Canvas
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.clipPhotoSpaces
import dev.pampa.pampanotes.quaderno.text.paperLayout

internal class PrintText(context: Context, page: NotePage) {
  private val margin = NotebookTextView.MARGIN.toFloat()
  private val layout = page.text.paperLayout(context, page.width)
  private val hasFigures = page.text.figures.isNotEmpty()
  val lines: List<PrintBand>

  init {
    val lastItem = page.text.paragraphs.lastOrNull {
      it.style.list != ParagraphList.NONE && !it.continuation
    }
    val last = layout.getLineForOffset(maxOf(
      page.text.value.indexOfLast { !it.isWhitespace() },
      lastItem?.start ?: 0,
      page.text.figures.lastOrNull()?.offset ?: 0,
    ))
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
      if (hasFigures) layout.clipPhotoSpaces(canvas)
      layout.draw(canvas)
    } finally {
      canvas.restoreToCount(saved)
    }
  }
}
