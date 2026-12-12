package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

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

// Match InkPaths.uniform: stationary samples form one square. Only the two ends of
// the polyline have square caps, while consecutive segments meet at round joins.
private fun PenStroke.distanceToTape(at: SheetPoint, tolerance: Double, from: Int, to: Int): Double {
  val p = points
  val r = width * 0.5
  var last = p.size - 1
  while (last > 0 && p.x(last) == p.x(last - 1) && p.y(last) == p.y(last - 1)) last--
  if (last == 0) return outsideSquare(at.x - p.x(0), at.y - p.y(0), r)

  val reach = r * sqrt(2.0) + tolerance
  var distance = Double.POSITIVE_INFINITY
  var moved = from > 0 && (p.x(from) != p.x(0) || p.y(from) != p.y(0))
  if (from > 0 && !moved) moved = (1..from).any { p.x(it) != p.x(0) || p.y(it) != p.y(0) }
  for (i in from + 1..minOf(last, to)) {
    val x = p.x(i - 1).toDouble()
    val y = p.y(i - 1).toDouble()
    val nextX = p.x(i).toDouble()
    val nextY = p.y(i).toDouble()
    if (x == nextX && y == nextY) continue
    val first = !moved
    moved = true
    if (at.x < minOf(x, nextX) - reach || at.x > maxOf(x, nextX) + reach ||
      at.y < minOf(y, nextY) - reach || at.y > maxOf(y, nextY) + reach) continue

    val dx = nextX - x
    val dy = nextY - y
    val length = sqrt(dx * dx + dy * dy)
    val px = at.x - x
    val py = at.y - y
    val along = (px * dx + py * dy) / length
    val gap = when {
      along < 0.0 && !first -> hypot(px, py) - r
      along > length && i != last -> hypot(at.x - nextX, at.y - nextY) - r
      else -> {
        val across = (px * dy - py * dx) / length
        outsideSquare(along - along.coerceIn(0.0, length), across, r)
      }
    }
    if (gap <= 0.0) return 0.0
    distance = minOf(distance, gap)
  }
  return distance
}

private fun outsideSquare(x: Double, y: Double, radius: Double): Double =
  hypot(maxOf(0.0, abs(x) - radius), maxOf(0.0, abs(y) - radius))
