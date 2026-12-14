package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import kotlin.math.abs
import kotlin.math.sqrt

internal class Edge(val a: SheetPoint, val b: SheetPoint) {
  val dx = b.x - a.x
  val dy = b.y - a.y
  val length = sqrt(dx * dx + dy * dy)
  val left = minOf(a.x, b.x)
  val top = minOf(a.y, b.y)
  val right = maxOf(a.x, b.x)
  val bottom = maxOf(a.y, b.y)
}

internal class EdgeIndex(vertices: List<SheetPoint>, closed: Boolean) {
  private val edges = buildList(vertices.size) {
    val iterator = vertices.iterator()
    var previous = iterator.next()
    for (point in iterator) {
      add(Edge(previous, point))
      previous = point
    }
    if (closed || isEmpty()) add(Edge(previous, vertices.first()))
  }
  private val root = Node(0, edges.size)

  private inner class Node(val start: Int, val end: Int) {
    val left: Double
    val top: Double
    val right: Double
    val bottom: Double
    val first: Node?
    val second: Node?

    init {
      if (end - start <= 12) {
        first = null
        second = null
        val group = edges.subList(start, end)
        left = group.minOf { it.left }
        top = group.minOf { it.top }
        right = group.maxOf { it.right }
        bottom = group.maxOf { it.bottom }
      } else {
        val mid = (start + end) / 2
        first = Node(start, mid)
        second = Node(mid, end)
        left = minOf(first.left, second.left)
        top = minOf(first.top, second.top)
        right = maxOf(first.right, second.right)
        bottom = maxOf(first.bottom, second.bottom)
      }
    }

    fun any(x0: Double, y0: Double, x1: Double, y1: Double, test: (Edge) -> Boolean): Boolean {
      if (x1 < left || x0 > right || y1 < top || y0 > bottom) return false
      if (first != null && second != null) {
        return first.any(x0, y0, x1, y1, test) || second.any(x0, y0, x1, y1, test)
      }
      for (i in start until end) {
        val edge = edges[i]
        if (x1 >= edge.left && x0 <= edge.right && y1 >= edge.top && y0 <= edge.bottom && test(edge)) return true
      }
      return false
    }
  }

  fun any(x0: Double, y0: Double, x1: Double, y1: Double, test: (Edge) -> Boolean) =
    root.any(x0, y0, x1, y1, test)

  fun contains(x: Double, y: Double): Boolean {
    if (x < root.left || x > root.right || y < root.top || y > root.bottom) return false
    var inside = false
    any(x, y, root.right, y) { edge ->
      if ((edge.a.y > y) != (edge.b.y > y) && x < edge.a.x + edge.dx * (y - edge.a.y) / edge.dy) {
        inside = !inside
      }
      false
    }
    return inside
  }

  fun outside(left: Double, top: Double, right: Double, bottom: Double) =
    right < root.left || left > root.right || bottom < root.top || top > root.bottom

  inline fun contacts(
    x0: Double, y0: Double, x1: Double, y1: Double, radius: Double,
    crossinline hit: (Double, Double) -> Boolean,
  ): Boolean {
    val left = minOf(x0, x1) - radius
    val top = minOf(y0, y1) - radius
    val right = maxOf(x0, x1) + radius
    val bottom = maxOf(y0, y1) + radius
    if (outside(left, top, right, bottom)) return false
    return any(left, top, right, bottom) { edge ->
      edgeContactsDisk(edge, x0, y0, x1 - x0, y1 - y0, radius, hit)
    }
  }

  /**
   * Exact contact between a segment swept by an upright axis-aligned square `[-halfSide, +halfSide]^2`
   * and this gesture expanded by a circular [eraserRadius] (0 for lasso). Uses the exact Minkowski
   * decomposition `edge ⊕ ([-r, r]^2 ⊕ D_ρ)` so every side and corner matches the painted pixels.
   */
  inline fun contactsSquare(
    x0: Double, y0: Double, x1: Double, y1: Double, halfSide: Double, eraserRadius: Double = 0.0,
    crossinline hit: (Double, Double) -> Boolean,
  ): Boolean {
    if (!halfSide.isFinite() || halfSide < 0.0 || !eraserRadius.isFinite() || eraserRadius < 0.0) return false
    val pad = halfSide + eraserRadius
    val left = minOf(x0, x1) - pad
    val top = minOf(y0, y1) - pad
    val right = maxOf(x0, x1) + pad
    val bottom = maxOf(y0, y1) + pad
    if (outside(left, top, right, bottom)) return false
    val dx = x1 - x0
    val dy = y1 - y0
    return any(left, top, right, bottom) { edge ->
      if (eraserRadius == 0.0) {
        return@any clipSweptBox(x0, y0, dx, dy, edge, halfSide, halfSide, hit)
      }
      clipSweptBox(x0, y0, dx, dy, edge, halfSide + eraserRadius, halfSide, hit) ||
        clipSweptBox(x0, y0, dx, dy, edge, halfSide, halfSide + eraserRadius, hit) ||
        edgeContactsDisk(edge, x0 - halfSide, y0 - halfSide, dx, dy, eraserRadius, hit) ||
        edgeContactsDisk(edge, x0 + halfSide, y0 - halfSide, dx, dy, eraserRadius, hit) ||
        edgeContactsDisk(edge, x0 - halfSide, y0 + halfSide, dx, dy, eraserRadius, hit) ||
        edgeContactsDisk(edge, x0 + halfSide, y0 + halfSide, dx, dy, eraserRadius, hit)
    }
  }
}

internal inline fun edgeContactsDisk(
  edge: Edge, x0: Double, y0: Double, dx: Double, dy: Double, radius: Double,
  hit: (Double, Double) -> Boolean,
): Boolean {
  val x = x0 - edge.a.x
  val y = y0 - edge.a.y
  if (clipDisk(x, y, dx, dy, radius, hit)) return true
  if (edge.length == 0.0) return false
  val u = edge.dx / edge.length
  val v = edge.dy / edge.length
  return clipBox(u * x + v * y, u * y - v * x, u * dx + v * dy, u * dy - v * dx,
    0.0, edge.length, -radius, radius, hit) ||
    clipDisk(x0 - edge.b.x, y0 - edge.b.y, dx, dy, radius, hit)
}

/** Clip segment `(x0, y0) -> (x0 + dx, y0 + dy)` against the Minkowski sum `edge ⊕ [-hx, hx] × [-hy, hy]`. */
internal inline fun clipSweptBox(
  x0: Double, y0: Double, dx: Double, dy: Double,
  edge: Edge, hx: Double, hy: Double,
  hit: (Double, Double) -> Boolean,
): Boolean {
  var low = 0.0
  var high = 1.0
  val minX = edge.left - hx
  val maxX = edge.right + hx
  if (dx == 0.0) {
    if (x0 < minX || x0 > maxX) return false
  } else {
    val a = (minX - x0) / dx
    val b = (maxX - x0) / dx
    low = maxOf(low, minOf(a, b))
    high = minOf(high, maxOf(a, b))
    if (low > high) return false
  }
  val minY = edge.top - hy
  val maxY = edge.bottom + hy
  if (dy == 0.0) {
    if (y0 < minY || y0 > maxY) return false
  } else {
    val a = (minY - y0) / dy
    val b = (maxY - y0) / dy
    low = maxOf(low, minOf(a, b))
    high = minOf(high, maxOf(a, b))
    if (low > high) return false
  }
  if (edge.dx != 0.0 && edge.dy != 0.0) {
    val limit = abs(edge.dy) * hx + abs(edge.dx) * hy
    val origin = edge.dy * (x0 - edge.a.x) - edge.dx * (y0 - edge.a.y)
    val delta = edge.dy * dx - edge.dx * dy
    if (delta == 0.0) {
      if (origin < -limit || origin > limit) return false
    } else {
      val a = (-limit - origin) / delta
      val b = (limit - origin) / delta
      low = maxOf(low, minOf(a, b))
      high = minOf(high, maxOf(a, b))
      if (low > high) return false
    }
  }
  return hit(low, high)
}

internal inline fun clipBox(
  x: Double, y: Double, dx: Double, dy: Double,
  left: Double, right: Double, top: Double, bottom: Double,
  hit: (Double, Double) -> Boolean,
): Boolean {
  var start = 0.0
  var end = 1.0
  if (dx == 0.0) {
    if (x < left || x > right) return false
  } else {
    val a = (left - x) / dx
    val b = (right - x) / dx
    start = maxOf(start, minOf(a, b))
    end = minOf(end, maxOf(a, b))
  }
  if (dy == 0.0) {
    if (y < top || y > bottom) return false
  } else {
    val a = (top - y) / dy
    val b = (bottom - y) / dy
    start = maxOf(start, minOf(a, b))
    end = minOf(end, maxOf(a, b))
  }
  return start <= end && hit(start, end)
}

internal inline fun clipDisk(
  x: Double, y: Double, dx: Double, dy: Double, radius: Double,
  hit: (Double, Double) -> Boolean,
): Boolean {
  val length2 = dx * dx + dy * dy
  if (length2 == 0.0) return x * x + y * y <= radius * radius && hit(0.0, 1.0)
  val cross = x * dy - y * dx
  val discriminant = radius * radius * length2 - cross * cross
  if (discriminant < 0.0) return false
  val middle = -x * dx - y * dy
  val offset = sqrt(discriminant)
  val start = maxOf(0.0, (middle - offset) / length2)
  val end = minOf(1.0, (middle + offset) / length2)
  return start <= end && hit(start, end)
}
