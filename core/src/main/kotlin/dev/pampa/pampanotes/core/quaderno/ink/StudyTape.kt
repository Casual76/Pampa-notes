package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.abs
import kotlin.math.hypot

// Allow for projection rounding at diagonal corners, even on long sheets.
private const val EDGE_EPSILON = 1e-8

object StudyTape {
  /** The topmost exact hit wins. Only fall back to a nearby tape if none covers [at]. */
  fun hit(
    strokes: List<PenStroke>, at: SheetPoint, tolerance: Double = 0.0, skip: Set<String> = emptySet(),
  ): String? {
    if (!tolerance.isFinite() || tolerance < 0.0) return null
    val limit = tolerance + EDGE_EPSILON
    var nearby: String? = null
    val iterator = strokes.listIterator(strokes.size)
    while (iterator.hasPrevious()) {
      val stroke = iterator.previous()
      if (stroke.brush != Brush.TAPE || stroke.id in skip) continue
      val distance = stroke.distanceToTape(at, if (nearby == null) limit else EDGE_EPSILON, 0, stroke.points.size - 1)
      if (distance <= EDGE_EPSILON) return stroke.id
      if (nearby == null && distance <= limit) nearby = stroke.id
    }
    return nearby
  }

  /** Inspect only the segments in a candidate window of the spatial index. */
  fun intersects(
    stroke: PenStroke, at: SheetPoint, tolerance: Double, firstPoint: Int, lastPoint: Int,
  ): Boolean {
    if (stroke.brush != Brush.TAPE || !tolerance.isFinite() || tolerance < 0 ||
      firstPoint !in 0 until stroke.points.size || lastPoint !in firstPoint until stroke.points.size) return false
    val limit = tolerance + EDGE_EPSILON
    return stroke.distanceToTape(at, limit, firstPoint, lastPoint) <= limit
  }

  fun canClear(page: NotePage, highlighterOnly: Boolean, tapeOnly: Boolean) =
    page.strokes.any { it.brush.matchesEraser(highlighterOnly, tapeOnly) }

  fun clear(page: NotePage, highlighterOnly: Boolean, tapeOnly: Boolean): NotePage {
    if (page.strokes.isEmpty()) return page
    if (!highlighterOnly && !tapeOnly) return page.copy(strokes = emptyList())
    val kept = page.strokes.filterNot { it.brush.matchesEraser(highlighterOnly, tapeOnly) }
    return if (kept.size == page.strokes.size) page else page.copy(strokes = kept)
  }
}

// Match InkPaths.addSquareSweep and TapeShape: every sample and segment sweeps the exact same
// upright axis-aligned square `[-r, +r]^2` without rotating with stroke direction.
private fun PenStroke.distanceToTape(at: SheetPoint, tolerance: Double, from: Int, to: Int): Double {
  val p = points
  val r = width * 0.5
  if (!r.isFinite() || r <= 0.0) return Double.POSITIVE_INFINITY
  val end = minOf(p.size - 1, to)
  val reach = r + tolerance
  var distance = Double.POSITIVE_INFINITY
  var anySegment = false
  for (i in from + 1..end) {
    val x = p.x(i - 1).toDouble()
    val y = p.y(i - 1).toDouble()
    val nextX = p.x(i).toDouble()
    val nextY = p.y(i).toDouble()
    if (x == nextX && y == nextY) continue
    anySegment = true
    if (at.x < minOf(x, nextX) - reach || at.x > maxOf(x, nextX) + reach ||
      at.y < minOf(y, nextY) - reach || at.y > maxOf(y, nextY) + reach) continue
    val gap = distanceToSweptSquare(at.x - x, at.y - y, nextX - x, nextY - y, r)
    if (gap <= 0.0) return 0.0
    if (gap < distance) distance = gap
  }
  if (!anySegment) return outsideSquare(at.x - p.x(from), at.y - p.y(from), r)
  return distance
}

/**
 * Exact Euclidean distance from `(px, py)` to the Minkowski sum of segment `(0, 0) -> (dx, dy)`
 * and the upright square `[-r, +r]^2`. Zero allocations; piecewise-quadratic convex minimum over `[0, 1]`.
 */
private fun distanceToSweptSquare(px: Double, py: Double, dx: Double, dy: Double, r: Double): Double {
  // Fast exact interior check: ∃ t ∈ [0, 1] such that |px - t*dx| <= r and |py - t*dy| <= r.
  var tLow = 0.0
  var tHigh = 1.0
  var inside = true
  if (dx == 0.0) {
    if (abs(px) > r) inside = false
  } else {
    val a = (px - r) / dx
    val b = (px + r) / dx
    tLow = maxOf(tLow, minOf(a, b))
    tHigh = minOf(tHigh, maxOf(a, b))
    if (tLow > tHigh) inside = false
  }
  if (inside) {
    if (dy == 0.0) {
      if (abs(py) > r) inside = false
    } else {
      val a = (py - r) / dy
      val b = (py + r) / dy
      tLow = maxOf(tLow, minOf(a, b))
      tHigh = minOf(tHigh, maxOf(a, b))
      if (tLow > tHigh) inside = false
    }
  }
  if (inside) return 0.0

  var best = minOf(outsideSquare(px, py, r), outsideSquare(px - dx, py - dy, r))
  fun test(rawT: Double) {
    val t = rawT.coerceIn(0.0, 1.0)
    val d = outsideSquare(px - t * dx, py - t * dy, r)
    if (d < best) best = d
  }
  if (dx != 0.0) {
    test((px - r) / dx)
    test((px + r) / dx)
  }
  if (dy != 0.0) {
    test((py - r) / dy)
    test((py + r) / dy)
  }
  val d2 = dx * dx + dy * dy
  if (d2 > 0.0) {
    val dot = px * dx + py * dy
    val rx = r * dx
    val ry = r * dy
    test((dot - rx - ry) / d2)
    test((dot - rx + ry) / d2)
    test((dot + rx - ry) / d2)
    test((dot + rx + ry) / d2)
  }
  return best
}

private fun outsideSquare(x: Double, y: Double, radius: Double): Double =
  hypot(maxOf(0.0, abs(x) - radius), maxOf(0.0, abs(y) - radius))
