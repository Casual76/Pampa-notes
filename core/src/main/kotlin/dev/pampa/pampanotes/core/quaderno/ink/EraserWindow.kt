package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.sqrt

/** Visible paper, in local units. Scratch bounds belong to this page and this contact only. */
internal class EraserWindow(
  private val left: Double, private val right: Double,
  private val top: Double, private val bottom: Double,
) {
  var start = 0.0
    private set
  var end = 0.0
    private set

  /** Intersect a cut with the part of the nib sweep which actually paints inside this window. */
  fun clip(
    stroke: PenStroke, index: Int, x: Double, y: Double, u: Double, v: Double, from: Double, to: Double,
  ): Boolean {
    start = from
    end = to
    if (x in left..right && y in top..bottom && u in left..right && v in top..bottom) return true
    val r = stroke.tipRadius(index).toDouble()
    val s = stroke.tipRadius(minOf(index + 1, stroke.points.size - 1)).toDouble()
    if (!inside(x + r - left, u + s - left) || !inside(right - x + r, right - u + s) ||
      !inside(y + r - top, v + s - top) || !inside(bottom - y + r, bottom - v + s)) return false
    val dx = u - x
    val dy = v - y
    val dr = s - r
    if (start >= end) {
      if (from != to || start != end) return false
      // A point contact with the eraser counts for whole strokes. A nib just tangent
      // to the paper or screen edge has no visible area.
      val cx = x + start * dx
      val cy = y + start * dy
      val radius = r + start * dr
      if (cx + radius <= left || cx - radius >= right || cy + radius <= top || cy - radius >= bottom) return false
    }
    if (stroke.brush == Brush.TAPE || stroke.brush == Brush.HIGHLIGHTER) return true
    // At a corner the tip is a disk. The two sides alone would keep its whole bounding square.
    val low = corner(x, y, dx, dy, r, dr, start, end)
    val high = corner(x, y, dx, dy, r, dr, end, start)
    if (!low.isFinite() || !high.isFinite() || low > high || (low == high && from != to)) return false
    start = low
    end = high
    return true
  }

  /** Positive clearance at a sample varies linearly between consecutive nibs. */
  private fun inside(a: Double, b: Double): Boolean {
    if (a <= 0.0 && b <= 0.0) return false
    if (a <= 0.0) start = maxOf(start, a / (a - b))
    if (b <= 0.0) end = minOf(end, a / (a - b))
    return start <= end
  }

  /** First contact with the nearest corner along the surviving interval, measured from either end. */
  private fun corner(
    x: Double, y: Double, dx: Double, dy: Double, r: Double, dr: Double, first: Double, last: Double,
  ): Double {
    val cx = x + first * dx
    val cy = y + first * dy
    if (cx in left..right || cy in top..bottom) return first
    val ax = cx - cx.coerceIn(left, right)
    val ay = cy - cy.coerceIn(top, bottom)
    val radius = r + first * dr
    val c = ax * ax + ay * ay - radius * radius
    if (c < 0.0) return first
    val step = if (first < last) 1.0 else -1.0
    val a = dx * dx + dy * dy - dr * dr
    val b = step * (ax * dx + ay * dy - radius * dr)
    val d = b * b - a * c
    if (d <= 0.0) return Double.NaN
    val distance = when {
      b < 0.0 -> c / (sqrt(d) - b)
      a < 0.0 -> (-b - sqrt(d)) / a
      else -> return Double.NaN
    }
    return first + step * distance
  }
}
