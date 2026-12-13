package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.graphics.Canvas
import android.text.StaticLayout
import dev.antigravity.fluidengine.ui.R as EngineR
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.checkboxAt
import dev.pampa.pampanotes.quaderno.text.clipPhotoSpaces
import dev.pampa.pampanotes.quaderno.text.drawExtraMargins
import dev.pampa.pampanotes.quaderno.text.drawTables
import dev.pampa.pampanotes.quaderno.text.linkAt
import dev.pampa.pampanotes.quaderno.text.paperLayout
import dev.pampa.pampanotes.quaderno.text.tableAt
import kotlin.math.roundToInt

internal class PrintText(context: Context, page: NotePage, private val dark: Boolean = false) {
  private val margin = NotebookTextView.MARGIN.toFloat()
  private val regularFace = context.resources.getFont(EngineR.font.inter_regular)
  private val boldFace = context.resources.getFont(EngineR.font.inter_bold)
  private val tableWidth = (page.width.roundToInt() - 2 * NotebookTextView.MARGIN).coerceAtLeast(120)
  private val tables = page.text.tables
  internal val staticLayout: StaticLayout = page.text.paperLayout(context, page.width, dark = dark)
  private val layout get() = staticLayout
  private val hasBlocks = page.text.figures.isNotEmpty() || tables.isNotEmpty()
  val lines: List<PrintBand>

  /** N2b (H3) · Trova la casella di controllo sotto (x, y) in coordinate foglio anche su una pagina visibile non attiva. */
  fun checkboxAt(x: Float, y: Float): Int? {
    if (!x.isFinite() || !y.isFinite()) return null
    return (layout.text as? android.text.Spanned)?.checkboxAt(layout, x - margin, (y - margin).toInt())
  }

  /** N6 · Trova un URL sicuro sotto (x, y) in coordinate foglio anche su una pagina visibile non attiva. */
  fun linkAt(x: Float, y: Float): String? {
    if (!x.isFinite() || !y.isFinite()) return null
    return (layout.text as? android.text.Spanned)?.linkAt(layout, x - margin, (y - margin).toInt())
  }

  /** N6 · Trova una tabella sotto (x, y) in coordinate foglio anche su una pagina visibile non attiva. */
  fun tableAt(x: Float, y: Float): TextTable? {
    if (tables.isEmpty() || !x.isFinite() || !y.isFinite()) return null
    return layout.tableAt(tables, tableWidth, x - margin, y - margin)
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
      tables.lastOrNull()?.offset ?: 0,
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
    val outer = canvas.save()
    try {
      canvas.translate(margin, margin)
      // B1 · Isola clipPhotoSpaces in un livello separato prima di drawTables, altrimenti TableSpace ritaglia la tabella!
      val textLayer = canvas.save()
      try {
        if (hasBlocks) layout.clipPhotoSpaces(canvas)
        layout.draw(canvas)
        layout.drawExtraMargins(canvas)
      } finally {
        canvas.restoreToCount(textLayer)
      }
      if (tables.isNotEmpty()) {
        layout.drawTables(canvas, tables, tableWidth, regularFace, boldFace, dark = dark)
      }
    } finally {
      canvas.restoreToCount(outer)
    }
  }
}
