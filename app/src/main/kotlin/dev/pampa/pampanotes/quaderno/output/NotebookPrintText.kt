package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.graphics.Canvas
import android.text.StaticLayout
import dev.antigravity.fluidengine.ui.R as EngineR
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.text.checkboxAt
import dev.pampa.pampanotes.quaderno.text.clipPhotoSpaces
import dev.pampa.pampanotes.quaderno.text.drawExtraMargins
import dev.pampa.pampanotes.quaderno.text.drawTables
import dev.pampa.pampanotes.quaderno.text.linkAt
import dev.pampa.pampanotes.quaderno.text.paperLayout
import dev.pampa.pampanotes.quaderno.text.tableAt
import java.util.BitSet
import kotlin.math.roundToInt

/** A highlighted or ruled run of spaces can be the only visible item on a page. */
private val TextStyle.paintsWhitespace get() = highlight != null || underline || strike

internal class PrintText(context: Context, page: NotePage, private val dark: Boolean = false) {
  private val margin = NotebookTextView.MARGIN.toFloat()
  private val regularFace = context.resources.getFont(EngineR.font.inter_regular)
  private val boldFace = context.resources.getFont(EngineR.font.inter_bold)
  private val tableWidth = (page.width.roundToInt() - 2 * NotebookTextView.MARGIN).coerceAtLeast(120)
  private val tables = page.text.tables
  internal val staticLayout: StaticLayout = page.text.paperLayout(context, page.width, dark = dark)
  private val layout get() = staticLayout
  private val hasBlocks = page.text.figures.isNotEmpty() || tables.isNotEmpty()
  private val typed = page.text
  private val capacity = a4Capacity(page.width)
  private val last: Int
  private val decorated by lazy(LazyThreadSafetyMode.NONE) {
    BitSet().apply {
      for (span in typed.spans) if (span.style.paintsWhitespace) set(span.start, span.end)
    }
  }

  // Use one predicate for both the last printed line and all the bands inside it.
  // Android can paint a styled CR in CRLF, but the LF and tab advance without ink.
  private fun painted(i: Int): Boolean {
    val ch = typed.value[i]
    if (ch == '\n' || ch == '\t') return false
    if (ch.isWhitespace()) return decorated[i]
    return ch.code < 0xad || ch.category != CharCategory.FORMAT
  }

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
    var end = typed.value.lastIndex
    while (end >= 0 && !painted(end)) end--
    last = layout.getLineForOffset(maxOf(
      end,
      decoration,
      page.text.figures.lastOrNull()?.offset ?: 0,
      tables.lastOrNull()?.offset ?: 0,
    ))
    require(last < 32_768) { "Troppe righe sul foglio" }
  }

  // The same layout is used for thumbnails and off-focus pages. Only PDF
  // pagination needs ink-free lines and the exact positions of each table row.
  val lines: List<PrintBand> by lazy(LazyThreadSafetyMode.NONE) {
    val figures = typed.figures.associateBy { layout.getLineForOffset(it.offset) }
    val grids = tables.associateBy { layout.getLineForOffset(it.offset) }
    val marked = BitSet()
    for (p in typed.paragraphs) {
      val start = layout.getLineForOffset(p.start)
      if (p.style.quote) {
        val end = typed.value.indexOf('\n', p.start).takeIf { it >= 0 } ?: typed.value.length
        marked.set(start, layout.getLineForOffset(end) + 1)
      } else if (p.style.list != ParagraphList.NONE && !p.continuation) marked.set(start)
    }
    List(last + 1) { i ->
      val top = layout.getLineTop(i) + margin
      val bottom = layout.getLineBottom(i) + margin
      val figure = figures[i]
      val table = grids[i]
      val text = marked[i] || (layout.getLineStart(i) until layout.getLineEnd(i)).any { painted(it) }
      when {
        figure != null -> PrintBand(top, bottom, BandRole.FIGURE, blockTop = bottom - figure.height, hasText = text)
        table != null -> {
          val measured = TextTableRenderer.measure(table, tableWidth, regularFace, boldFace, dark)
          val tableTop = bottom - measured.totalHeight
          val rows = if (measured.totalHeight > capacity) {
            TextTableRenderer.rowBreaks(measured).map { tableTop + it }
          } else emptyList()
          PrintBand(top, bottom, BandRole.TABLE, rows, tableTop, text)
        }
        !text -> PrintBand(top, bottom, BandRole.SPACE)
        else -> PrintBand(top, bottom)
      }
    }
  }

  fun intersects(slice: PrintSlice): Boolean =
    slice.top < layout.getLineBottom(last) + margin && slice.bottom > margin

  fun forPrint(page: NotePage, paginated: Boolean): NotePage {
    val bottom = layout.getLineBottom(last) + 2 * margin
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
