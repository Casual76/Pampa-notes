package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.withMatrix
import dev.pampa.pampanotes.core.quaderno.editing.TextMatch
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint

/** Searching in reading mode must not replace the writer's selection or request an IME. */
internal class ReadingMatch(private val sheet: NotebookSheet) {
  private val highlight = Path()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  private var pending: TextMatch? = null
  val visible get() = !highlight.isEmpty

  fun visit(hit: TextMatch, tint: Int) {
    if (!sheet.readingOnly || sheet.page.id != hit.pageId || sheet.page.text != hit.source) return
    pending = hit
    paint.color = tint
    paint.alpha = 88
    if (sheet.isLayoutRequested) sheet.requestLayout() else laidOut()
  }

  fun laidOut() {
    val hit = pending ?: return
    val view = sheet.transform ?: return
    val editor = sheet.editor
    val layout = editor.layout ?: return
    pending = null
    if (!sheet.readingOnly || sheet.page.id != hit.pageId || sheet.page.text != hit.source ||
      editor.pageText != hit.source || hit.end > layout.text.length) return
    highlight.rewind()
    layout.getSelectionPath(hit.start, hit.end, highlight)
    highlight.offset(editor.totalPaddingLeft.toFloat(), editor.totalPaddingTop.toFloat())
    val row = layout.getLineForOffset(hit.start)
    val x = editor.totalPaddingLeft + layout.getPrimaryHorizontal(hit.start).toDouble()
    val y = editor.totalPaddingTop + layout.getLineTop(row).toDouble()
    val current = sheet.pageToScreen(SheetPoint(x, y))
    sheet.display(view.panBy(view.viewport.center.x - current.x, sheet.height * .35 - current.y))
    sheet.invalidate()
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (visible) canvas.withMatrix(matrix) { drawPath(highlight, paint) }
  }

  fun clear() {
    pending = null
    if (!visible) return
    highlight.rewind()
    sheet.invalidate()
  }
}
