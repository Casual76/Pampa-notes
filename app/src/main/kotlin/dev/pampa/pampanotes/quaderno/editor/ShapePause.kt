package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import kotlin.math.abs
import kotlin.math.hypot

/** Real pen positions in screen pixels, independent of clipping and zoom. */
internal class ShapePause {
  private var last = ScreenPoint(0.0, 0.0)
  private var first = last
  private var left = 0.0
  private var right = 0.0
  private var top = 0.0
  private var bottom = 0.0
  // Half a second at 480 Hz. Always retain the start of the hold as well.
  private val recent = DoubleArray(2 * 256)
  private var next = 0
  private var used = 0
  private var movingCount = 0
  private var held = 0
  private var travelled = 0.0
  private val rests = ArrayList<IntRange>()

  fun clear() {
    movingCount = 0
    held = 0
    rests.clear()
  }

  private fun startAt(point: ScreenPoint) {
    first = point
    left = point.x
    right = point.x
    top = point.y
    bottom = point.y
    last = point
    next = 0
    used = 0
    travelled = 0.0
  }

  private fun staysNear(point: ScreenPoint, limit: Double): Boolean {
    val dx = maxOf(abs(point.x - left), abs(point.x - right))
    val dy = maxOf(abs(point.y - top), abs(point.y - bottom))
    if (dx * dx + dy * dy < limit) return true
    // A corner of the bounding box might never have been touched. Check
    // the actual samples, including diagonal motion between non-extremes.
    fun far(x: Double, y: Double): Boolean {
      val xGap = point.x - x
      val yGap = point.y - y
      return xGap * xGap + yGap * yGap >= limit
    }
    if (far(first.x, first.y)) return false
    for (i in 0 until used step 2) if (far(recent[i], recent[i + 1])) return false
    return true
  }

  fun moved(point: ScreenPoint, tolerance: Float, previousSize: Int): Boolean {
    if (previousSize > 0 && point == last) return false
    if (movingCount != 0 && staysNear(point, tolerance.toDouble() * tolerance)) {
      left = minOf(left, point.x)
      right = maxOf(right, point.x)
      top = minOf(top, point.y)
      bottom = maxOf(bottom, point.y)
      recent[next++] = point.x
      recent[next++] = point.y
      used = maxOf(used, next)
      if (next == recent.size) next = 0
      travelled += hypot(point.x - last.x, point.y - last.y) / tolerance
      last = point
      return false
    }
    if (held in 1 until previousSize) rests.add(held until previousSize)
    held = 0
    startAt(point)
    movingCount = previousSize + 1
    return true
  }

  /** One short step can complete a figure previously too small to recognize. */
  fun notRecognized() {
    movingCount = 0
    held = 0
  }

  /** Fit to the last motion. Pressure-only changes stay in the original
   * regardless of which side of the timer their MOVE reached the app on. */
  private fun beforeTremor(points: InkPoints): Int {
    var end = points.size
    while (end > movingCount && points.x(end - 1) == points.x(end - 2) && points.y(end - 1) == points.y(end - 2)) end--
    // A short final step can double back slightly. Only trim longer paths
    // within the same small area, starting at their first turn back.
    if (travelled <= 1.5 || movingCount !in 2 until end) return end
    val directionX = points.x(movingCount - 1) - points.x(movingCount - 2)
    val directionY = points.y(movingCount - 1) - points.y(movingCount - 2)
    for (i in movingCount until end) {
      val dx = points.x(i) - points.x(i - 1)
      val dy = points.y(i) - points.y(i - 1)
      if (dx == 0f && dy == 0f) continue
      if (dx * directionX + dy * directionY <= 0f) return i
    }
    return end
  }

  fun forRecognition(points: InkPoints, drawing: InkPoints.Builder): InkPoints? {
    // Movement outside the page can reset the timer without adding a single
    // point. Do not fit the previous line again or reuse its trimmed tail.
    if (movingCount !in 1..points.size) return null
    if (held == 0) {
      held = beforeTremor(points)
      // After recognition the next movement starts at the actual tip.
      startAt(last)
    }
    if (rests.isEmpty() && held == points.size) return points
    return drawing.snapshot(held, rests)
  }
}
