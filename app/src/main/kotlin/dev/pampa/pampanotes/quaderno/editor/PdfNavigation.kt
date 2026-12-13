package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.ui.geometry.Rect
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.quaderno.media.PdfNotePage

internal data class PdfJump(val page: PdfNotePage, val bounds: List<Rect> = emptyList(), val top: Float = 0f)

/** Transient search paint belongs to the interactive sheet only. It never enters the PN or a print. */
internal class PdfNavigation(private val sheet: NotebookSheet) {
  private var pending: PdfJump? = null
  private var rectangles = emptyList<Rect>()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
  val hasMark get() = rectangles.isNotEmpty()

  fun visit(location: PdfJump, tint: Int): Boolean {
    if (location.page.id != sheet.page.id || location.page.source != sheet.page.pdf) return false
    pending = location
    paint.color = tint
    paint.alpha = 76
    rectangles = location.bounds
    laidOut()
    sheet.invalidate()
    return true
  }

  fun laidOut() {
    val destination = pending ?: return
    val view = sheet.transform ?: return
    if (sheet.width <= 0 || sheet.height <= 0) return
    pending = null
    val first = destination.bounds.firstOrNull()
    val x = first?.center?.x ?: .5f
    val y = first?.center?.y ?: destination.top
    val point = SheetPoint(sheet.page.width * x.toDouble(), sheet.page.height * y.toDouble())
    val now = sheet.pageToScreen(point)
    val ratio = if (first == null) .1 else .35
    sheet.display(view.panBy(view.viewport.center.x - now.x, sheet.height * ratio - now.y))
  }

  fun draw(canvas: Canvas, matrix: Matrix) {
    if (!hasMark) return
    val saved = canvas.save()
    try {
      canvas.concat(matrix)
      val width = sheet.page.width
      val height = sheet.page.height
      for (rect in rectangles) {
        canvas.drawRect(rect.left * width, rect.top * height, rect.right * width, rect.bottom * height, paint)
      }
    } finally { canvas.restoreToCount(saved) }
  }

  fun clear() {
    pending = null
    if (!hasMark) return
    rectangles = emptyList()
    sheet.invalidate()
  }
}
