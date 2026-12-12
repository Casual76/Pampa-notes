package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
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
      val dx = x1 - x0
      val dy = y1 - y0
      val x = x0 - edge.a.x
      val y = y0 - edge.a.y
      if (clipDisk(x, y, dx, dy, radius, hit)) return@any true
      if (edge.length == 0.0) return@any false
      val u = edge.dx / edge.length
      val v = edge.dy / edge.length
      clipBox(u * x + v * y, u * y - v * x, u * dx + v * dy, u * dy - v * dx,
        0.0, edge.length, -radius, radius, hit) ||
        clipDisk(x0 - edge.b.x, y0 - edge.b.y, dx, dy, radius, hit)
    }
  }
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
