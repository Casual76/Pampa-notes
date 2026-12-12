package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.*

private const val MIN_SPAN = 14.0

internal fun regularize(stroke: PenStroke): PenStroke {
  val points = stroke.points
  if (points.size < 3) return stroke
  val fitted = points.straightLine() ?: points.closedShape() ?: return stroke
  return if (fitted == points) stroke else stroke.copy(points = fitted)
}

private inline fun InkPoints.remap(position: (Int) -> SheetPoint): InkPoints? {
  val result = InkPoints.Builder(size)
  for (i in 0 until size) {
    val point = position(i)
    val x = point.x.toFloat()
    val y = point.y.toFloat()
    if (x !in -10_000_000f..10_000_000f || y !in -10_000_000f..10_000_000f) return null
    result.add(x, y, timeMs(i), pressure(i), tilt(i), orientation(i))
  }
  return result.build()
}

private fun InkPoints.point(i: Int) = SheetPoint(x(i).toDouble(), y(i).toDouble())
private operator fun SheetPoint.minus(other: SheetPoint) = SheetPoint(x - other.x, y - other.y)
private operator fun SheetPoint.plus(other: SheetPoint) = SheetPoint(x + other.x, y + other.y)
private operator fun SheetPoint.times(scale: Double) = SheetPoint(x * scale, y * scale)
private fun SheetPoint.dot(other: SheetPoint) = x * other.x + y * other.y
private fun SheetPoint.cross(other: SheetPoint) = x * other.y - y * other.x
private fun SheetPoint.length() = sqrt(dot(this))

private fun InkPoints.straightLine(): InkPoints? {
  val start = point(0)
  val direction = point(size - 1) - start
  val length = direction.length()
  if (length < MIN_SPAN) return null
  var travelled = 0.0
  var previous = start
  for (i in 1 until size) {
    val current = point(i)
    if (abs(direction.cross(current - start)) > 0.055 * length * length) return null
    travelled += (current - previous).length()
    if (travelled > length * 1.12) return null
    previous = current
  }
  var fraction = 0.0
  return remap { i ->
    fraction = (direction.dot(point(i) - start) / direction.dot(direction)).coerceIn(fraction, 1.0)
    start + direction * fraction
  }
}

private fun InkPoints.closedShape(): InkPoints? {
  if (size < 4) return null
  val first = point(0)
  val last = point(size - 1)
  var left = first.x
  var right = first.x
  var top = first.y
  var bottom = first.y
  for (i in 1 until size) {
    left = minOf(left, x(i).toDouble())
    right = maxOf(right, x(i).toDouble())
    top = minOf(top, y(i).toDouble())
    bottom = maxOf(bottom, y(i).toDouble())
  }
  val span = minOf(right - left, bottom - top)
  val diagonal = hypot(right - left, bottom - top)
  if (span < MIN_SPAN || (last - first).length() > minOf(0.16 * diagonal, 0.32 * span)) return null
  val loop = Array(size - 1) { if (it == 0) (first + last) * 0.5 else point(it) }
  val corners = loop.corners(minOf(0.05 * diagonal, 0.14 * span))
  val shape = if (corners != null) {
    loop.polygon(corners)
  } else {
    val center = SheetPoint((left + right) * 0.5, (top + bottom) * 0.5)
    loop.ellipse(center, (right - left) * 0.5, (bottom - top) * 0.5)
  } ?: return null
  return remap { shape[it % shape.size] }
}

private fun Array<SheetPoint>.corners(tolerance: Double): List<Int>? {
  fun farthest(from: Int) = indices.maxBy { (this[it] - this[from]).length() }
  val first = farthest(0)
  val second = farthest(first)
  val vertices = mutableListOf<Int>()

  fun simplify(start: Int, end: Int, depth: Int): Boolean {
    if (vertices.size == 4 || depth > 2) return false
    val origin = this[start % size]
    val side = this[end % size] - origin
    val length = side.length()
    if (length <= tolerance) return false
    var furthest = -1
    var error = tolerance * length
    for (i in start + 1 until end) {
      val distance = abs(side.cross(this[i % size] - origin))
      if (distance > error) {
        furthest = i
        error = distance
      }
    }
    if (furthest == -1) return vertices.add(start % size)
    return simplify(start, furthest, depth + 1) && simplify(furthest, end, depth + 1)
  }

  val a = minOf(first, second)
  val b = maxOf(first, second)
  if (!simplify(a, b, 0) || !simplify(b, a + size, 0)) return null
  return vertices.sorted().takeIf { it.size in 3..4 }
}

private fun Array<SheetPoint>.polygon(indices: List<Int>): Array<SheetPoint>? {
  val vertices = indices.map { this[it] }
  val fitted = if (vertices.size == 4) rectangle(vertices) ?: return null else vertices
  for (i in indices.indices) {
    val next = (i + 1) % indices.size
    val a = indices[i]
    val b = if (next == 0) indices.first() + size else indices[next]
    val direction = vertices[next] - vertices[i]
    val length = direction.length()
    if (length < MIN_SPAN * 0.5) return null
    var travelled = 0.0
    var previous = vertices[i]
    var t = 0.0
    for (index in a until b) {
      val current = this[index % size]
      travelled += (current - previous).length()
      previous = current
      t = (direction.dot(current - vertices[i]) / direction.dot(direction)).coerceIn(t, 1.0)
      this[index % size] = fitted[i] + (fitted[next] - fitted[i]) * t
    }
    if (travelled + (vertices[next] - previous).length() > 1.18 * length) return null
  }
  return this
}

private fun rectangle(vertices: List<SheetPoint>): List<SheetPoint>? {
  val (a, b, c, d) = vertices
  val center = (a + b + c + d) * 0.25
  val horizontal = (b - a + (c - d)) * 0.25
  val vertical = (d - a + (c - b)) * 0.25
  val w = horizontal.length()
  val h = vertical.length()
  if (minOf(w, h) < MIN_SPAN * 0.35 || abs(horizontal.dot(vertical)) > 0.18 * w * h) return null
  val u = when {
    abs(horizontal.y) < 0.07 * w -> SheetPoint(sign(horizontal.x), 0.0)
    abs(horizontal.x) < 0.07 * w -> SheetPoint(0.0, sign(horizontal.y))
    else -> horizontal * (1.0 / w)
  }
  val v = SheetPoint(-u.y, u.x)
  val x = u * u.dot(horizontal)
  val y = v * v.dot(vertical)
  val fit = listOf(center - x - y, center + x - y, center + x + y, center - x + y)
  return fit.takeIf { vertices.indices.all { i -> (vertices[i] - fit[i]).length() <= 0.24 * minOf(w, h) } }
}

private fun Array<SheetPoint>.ellipse(center: SheetPoint, rx: Double, ry: Double): Array<SheetPoint>? {
  if (size < 8) return null
  val circle = abs(rx - ry) <= 0.05 * maxOf(rx, ry)
  val w = if (circle) (rx + ry) * 0.5 else rx
  val h = if (circle) w else ry
  fun relative(p: SheetPoint) = SheetPoint((p.x - center.x) / w, (p.y - center.y) / h)
  var previous = relative(last())
  var turn = 0.0
  var total = 0.0
  var error = 0.0
  for (i in indices) {
    val p = relative(this[i])
    val length = p.length()
    if (abs(length - 1.0) > 0.16) return null
    error += (length - 1.0) * (length - 1.0)
    val angle = atan2(previous.cross(p), previous.dot(p))
    if (abs(angle) > 1.1) return null
    turn += angle
    total += abs(angle)
    previous = p
    this[i] = center + (this[i] - center) * (1.0 / length)
  }
  return takeIf { abs(abs(turn) - 2 * PI) < 0.01 && total < 2.2 * PI && error < 0.008 * size }
}
