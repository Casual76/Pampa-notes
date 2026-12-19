package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Use the centre of a directly sampled PNG pixel. For averaged samples
 * require a full pixel inside the crop on that axis. Extend the first and
 * last included pixels over the remaining fractions. Filtering the boundary
 * would mix in a neighbouring pixel which the user deliberately cropped away.
 */
internal class PhotoWindow {
  private val x = Axis()
  private val y = Axis()
  private val source = Rect()
  private val destination = RectF()
  // Adjacent pieces share their edges. Anti-aliasing each rectangle separately would leave seams.
  private val inside = Paint(Paint.FILTER_BITMAP_FLAG).apply { isAntiAlias = false }
  private val edge = Paint().apply { isAntiAlias = false; isFilterBitmap = false }

  fun draw(
    canvas: Canvas, bitmap: Bitmap, area: RectF,
    left: Double, top: Double, right: Double, bottom: Double,
    header: NotebookImages.Header? = null,
  ): Boolean {
    val step = if (header == null) 1 else minOf(header.width / bitmap.width, header.height / bitmap.height)
    val point = header == null || header.mime == "image/png"
    if (!x.set(left, right, area.left, area.right, bitmap.width, header?.width, step, point) ||
        !y.set(top, bottom, area.top, area.bottom, bitmap.height, header?.height, step, point)) return false
    for (row in 0 until 3) {
      if (y.pixel[row + 1] <= y.pixel[row]) continue
      for (column in 0 until 3) {
        if (x.pixel[column + 1] <= x.pixel[column]) continue
        source.set(x.pixel[column], y.pixel[row], x.pixel[column + 1], y.pixel[row + 1])
        destination.set(x.paper[column], y.paper[row], x.paper[column + 1], y.paper[row + 1])
        canvas.drawBitmap(bitmap, source, destination, if (row == 1 && column == 1) inside else edge)
      }
    }
    return true
  }

  private class Axis {
    val pixel = IntArray(4)
    val paper = FloatArray(4)

    fun set(start: Double, end: Double, from: Float, to: Float,
            size: Int, original: Int?, step: Int, point: Boolean): Boolean {
      if (ceil(start) >= floor(end)) return false
      // Rounding the short side can force a second interpolation step on just
      // one axis. Keep the kernel inside the crop. A full-size side needs no inset.
      val scaled = original != null && size * step != original
      when {
        scaled -> {
          pixel[0] = if (start <= 0.0) 0 else ceil(start + .5).toInt()
          pixel[3] = if (end >= size) size else floor(end - .5).toInt()
        }
        point -> {
          pixel[0] = ceil(start - .5).toInt()
          pixel[3] = ceil(end - .5).toInt()
        }
        else -> {
          pixel[0] = ceil(start).toInt()
          pixel[3] = floor(end).toInt()
        }
      }
      if (pixel[0] >= pixel[3]) return false
      pixel[1] = pixel[0] + 1
      pixel[2] = maxOf(pixel[1], pixel[3] - 1)
      paper[0] = from
      paper[3] = to
      val scale = (to - from) / (end - start)
      paper[1] = if (pixel[1] == pixel[3]) to else (from + (pixel[1] - start) * scale).toFloat()
      paper[2] = if (pixel[2] == pixel[1]) paper[1] else (to - (end - pixel[2]) * scale).toFloat()
      return true
    }
  }
}
