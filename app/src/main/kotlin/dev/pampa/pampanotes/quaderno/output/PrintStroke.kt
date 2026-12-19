package dev.pampa.pampanotes.quaderno.output

import dev.pampa.pampanotes.core.quaderno.ink.TapeBounds
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke

internal class PrintStroke(val top: Float, val bottom: Float, val marginLine: Boolean)

/** Bound only the ink on the paper. An imported stroke can continue a long way beyond either side. */
internal fun PenStroke.forPrint(pageWidth: Float): PrintStroke? {
  if (brush != Brush.TAPE && color ushr 24 == 0) return null
  val fixed = when (brush) {
    Brush.MONOLINE, Brush.HIGHLIGHTER -> width * .5f
    Brush.TAPE -> TapeBounds.radius(width)
    else -> 0f
  }
  val limit = if (fixed > 0f) fixed else width * 1.2f
  var left = Float.POSITIVE_INFINITY
  var right = Float.NEGATIVE_INFINITY
  var top = Float.POSITIVE_INFINITY
  var bottom = Float.NEGATIVE_INFINITY
  for (i in 0 until points.size) {
    val x = points.x(i)
    val y = points.y(i)
    left = minOf(left, x)
    right = maxOf(right, x)
    // Only samples near an extremum require an exact pressure-sensitive radius.
    if (y - limit >= top && y + limit <= bottom) continue
    val radius = if (fixed > 0f) fixed else tipRadius(i)
    top = minOf(top, y - radius)
    bottom = maxOf(bottom, y + radius)
  }
  if (right + limit <= 0f || left - limit >= pageWidth) return null
  if (left < 0f || right > pageWidth) {
    val visible = clipToPaper(pageWidth, fixed) ?: return null
    top = visible.top
    bottom = visible.bottom
  }
  // D69. An A4-spanning stroke confined to a side is already much taller
  // than it is wide. A bend in the middle must not turn it into a diagram.
  val middle = (left + right) * .5f
  val atSide = middle <= pageWidth / 4f || middle >= 3f * pageWidth / 4f
  return PrintStroke(top, bottom, atSide && right - left <= pageWidth / 3f)
}

private fun PenStroke.clipToPaper(pageWidth: Float, fixed: Float): PrintBand? {
  var top = Double.POSITIVE_INFINITY
  var bottom = Double.NEGATIVE_INFINITY
  var x = points.x(0).toDouble()
  var y = points.y(0).toDouble()
  var r = (if (fixed > 0f) fixed else tipRadius(0)).toDouble()
  for (i in 0 until points.size) {
    val u = points.x(i).toDouble()
    val v = points.y(i).toDouble()
    val s = (if (fixed > 0f) fixed else tipRadius(i)).toDouble()
    // Intersect the interval swept by a variable-width segment with the sheet.
    // Endpoints alone miss a segment passing all the way through from outside.
    val a = x + r
    val b = u + s
    val c = pageWidth - x + r
    val d = pageWidth - u + s
    if (maxOf(a, b) > 0 && maxOf(c, d) > 0) {
      val start = when {
        a <= 0 -> a / (a - b)
        c <= 0 -> c / (c - d)
        else -> 0.0
      }
      val end = when {
        b <= 0 -> a / (a - b)
        d <= 0 -> c / (c - d)
        else -> 1.0
      }
      val dy = v - y
      val dr = s - r
      top = minOf(top, y - r + minOf(start * (dy - dr), end * (dy - dr)))
      bottom = maxOf(bottom, y + r + maxOf(start * (dy + dr), end * (dy + dr)))
    }
    x = u
    y = v
    r = s
  }
  if (bottom <= top) return null
  return PrintBand(top.toFloat(), bottom.toFloat())
}
