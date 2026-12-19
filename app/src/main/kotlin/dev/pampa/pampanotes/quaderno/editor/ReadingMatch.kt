package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.withMatrix
import dev.antigravity.fluidengine.ui.R as EngineR
import dev.pampa.pampanotes.core.quaderno.editing.TextMatch
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.text.clipPhotoSpaces
import dev.pampa.pampanotes.quaderno.text.textBottom

/** Un segno sul solo foglio interattivo, indipendente dal cursore e dalla selezione di scrittura. */
internal class ReadingMatch(private val sheet: NotebookSheet) {
  private class Target(
    val pageId: String, val source: PageText, val start: Int, val end: Int,
    val table: TextTable? = null, val row: Int = 0, val column: Int = 0,
  )

  private val highlight = Path()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private var pending: Target? = null
  private var cellClip: RectF? = null
  val visible get() = !highlight.isEmpty

  fun visit(hit: TextMatch, tint: Int, fromLibrary: Boolean = false) {
    clear()
    if (!sheet.readingOnly && !fromLibrary) return
    show(Target(hit.pageId, hit.source, hit.start, hit.end), hit.source.value, tint)
  }

  /** Riga e colonna partono da zero. `[start, end)` è locale alla cella e conta unità UTF-16. */
  fun visitCell(
    pageId: String, source: PageText, tableId: String, row: Int, column: Int,
    start: Int, end: Int, tint: Int,
  ) {
    clear()
    val table = source.tables.singleOrNull { it.id == tableId } ?: return
    val value = table.rows.getOrNull(row)?.getOrNull(column) ?: return
    show(Target(pageId, source, start, end, table, row, column), value, tint)
  }

  private fun current(hit: Target) = sheet.page.id == hit.pageId && sheet.page.text == hit.source &&
    sheet.editor.pageText == hit.source && !sheet.editor.isComposingText

  private fun show(hit: Target, value: String, tint: Int) {
    if (!current(hit) || hit.start !in 0 until hit.end || hit.end > value.length ||
      value[hit.start].isLowSurrogate() || value.getOrNull(hit.end)?.isLowSurrogate() == true) return
    sheet.pdfNavigation.clear()
    sheet.scroll.stop()
    pending = hit
    paint.color = tint
    paint.alpha = 88
    paint.style = Paint.Style.FILL
    if (sheet.isLayoutRequested || sheet.transform == null) sheet.requestLayout() else laidOut()
  }

  fun laidOut() {
    val hit = pending ?: return
    val view = sheet.transform ?: return
    val editor = sheet.editor
    val body = editor.layout ?: return
    pending = null
    if (!current(hit) || body.text.length != hit.source.value.length) return
    val dx = editor.totalPaddingLeft - editor.scrollX
    val dy = editor.totalPaddingTop - editor.scrollY
    val cell = hit.table?.let { table ->
      val measured = TextTableRenderer.measure(table, body.width,
        editor.resources.getFont(EngineR.font.inter_regular), editor.resources.getFont(EngineR.font.inter_bold),
        sheet.dark && sheet.page.paperFollowsTheme)
      TextTableRenderer.cellOf(body, table, measured, hit.row, hit.column) ?: return
    }
    val lines = cell?.layout ?: body
    val left = cell?.x ?: 0f
    val top = cell?.y ?: 0f
    val first = lines.getLineForOffset(hit.start)
    var x = left + lines.getPrimaryHorizontal(hit.start)
    var y = top + (lines.getLineTop(first) + lines.textBottom(first)) / 2f
    if (cell == null && sheet.strip.continuous && dy + lines.getLineTop(first) >= sheet.page.height) return
    if (cell != null) {
      val bottom = if (sheet.strip.continuous) minOf(sheet.page.height, editor.height.toFloat()) else editor.height.toFloat()
      if (!cell.clip.intersect(-dx.toFloat(), -dy.toFloat(), (editor.width - dx).toFloat(), bottom - dy)) return
      cellClip = cell.clip
    }
    lines.getSelectionPath(hit.start, hit.end, highlight)
    highlight.offset(left, top)
    val bounds = RectF()
    highlight.computeBounds(bounds, true)
    var destinationY = sheet.height * .35
    if (cell != null && (bounds.isEmpty || !cell.clip.contains(bounds))) {
      // La parola è tagliata dal limite della tabella o della pagina. Indica solo la cella visibile.
      highlight.rewind()
      highlight.addRect(cell.clip, Path.Direction.CW)
      paint.style = Paint.Style.STROKE
      paint.strokeWidth = 5f
      paint.alpha = 210
      x = cell.clip.centerX()
      y = cell.clip.top
    } else if (!bounds.isEmpty) {
      val scale = sheet.pageScale()
      if (bounds.width() * scale <= sheet.width) x = bounds.centerX()
      if (bounds.height() * scale <= sheet.height) {
        y = bounds.centerY()
        destinationY = maxOf(destinationY, bounds.height() * scale / 2.0)
      }
    }
    val current = sheet.pageToScreen(SheetPoint((dx + x).toDouble(), (dy + y).toDouble()))
    sheet.display(view.panBy(view.viewport.center.x - current.x, destinationY - current.y))
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (!visible) return
    val editor = sheet.editor
    canvas.withMatrix(matrix) {
      translate((editor.totalPaddingLeft - editor.scrollX).toFloat(), (editor.totalPaddingTop - editor.scrollY).toFloat())
      val clip = cellClip
      if (clip != null) {
        clipRect(clip)
      } else if (editor.pageText.figures.isNotEmpty() || editor.pageText.tables.isNotEmpty()) {
        editor.layout?.clipPhotoSpaces(this)
      }
      drawPath(highlight, paint)
    }
  }

  fun clear() {
    pending = null
    cellClip = null
    if (!visible) return
    highlight.rewind()
    sheet.invalidate()
  }
}
