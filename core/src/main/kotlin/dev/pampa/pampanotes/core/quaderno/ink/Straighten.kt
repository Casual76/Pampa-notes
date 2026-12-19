package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.*

private const val MIN_SPAN = 14.0

internal fun regularize(stroke: PenStroke): PenStroke {
  val points = stroke.points
  if (points.size < 3) return stroke
  val fitted = points.straightLine() ?: points.closedShape() ?: points.arrow() ?: return stroke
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
  return result.buildOwned()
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
  var previousX = start.x
  var previousY = start.y
  for (i in 1 until size) {
    val x = x(i).toDouble()
    val y = y(i).toDouble()
    val cross = direction.x * (y - start.y) - direction.y * (x - start.x)
    if (abs(cross) > 0.055 * length * length) return null
    val dx = x - previousX
    val dy = y - previousY
    travelled += sqrt(dx * dx + dy * dy)
    if (travelled > length * 1.12) return null
    previousX = x
    previousY = y
  }
  return projectedOntoSegment()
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

/**
 * N6b · Riconosce una freccia disegnata in un solo tratto continuo: asta diritta fino alla punta seguita da due ali
 * simmetriche (chevron o punta triangolare) su lati opposti dell'asta. L'asta entro ~4° dagli assi si raddrizza su
 * orizzontale/verticale e le due ali vengono rese nitide e simmetriche a 30°.
 */
private fun InkPoints.arrow(): InkPoints? {
  if (size < 10) return null
  val tail = point(0)
  var tipIdx = -1
  var maxDistSq = 0.0
  for (i in 2 until size - 3) {
    val d = point(i) - tail
    val distSq = d.dot(d)
    if (distSq > maxDistSq) {
      maxDistSq = distSq
      tipIdx = i
    }
  }
  if (tipIdx < 2) return null
  val shaftLen = sqrt(maxDistSq)
  if (shaftLen < MIN_SPAN * 2.0) return null
  val tip = point(tipIdx)
  val u = (tip - tail) * (1.0 / shaftLen)
  val n = SheetPoint(-u.y, u.x)

  // Verifica che l'asta [0..tipIdx] sia diritta e progressiva senza ghirigori.
  var shaftTravel = 0.0
  var maxForward = 0.0
  var prev = tail
  for (i in 1..tipIdx) {
    val cur = point(i)
    val rel = cur - tail
    val forward = rel.dot(u)
    val perp = abs(rel.dot(n))
    if (perp > 0.065 * shaftLen) return null
    if (forward < maxForward - 0.08 * shaftLen) return null
    if (forward > maxForward) maxForward = forward
    shaftTravel += (cur - prev).length()
    if (shaftTravel > shaftLen * 1.15) return null
    prev = cur
  }

  // Analizza la testa [tipIdx..size-1]: richiede due ali ben distinte sui due lati opposti dell'asta.
  var maxPos = 0.0
  var posIdx = -1
  var maxNeg = 0.0
  var negIdx = -1
  var maxBack = 0.0
  var headTravel = 0.0
  prev = tip
  for (i in tipIdx + 1 until size) {
    val cur = point(i)
    headTravel += (cur - prev).length()
    prev = cur
    val rel = cur - tip
    val back = -rel.dot(u)
    val side = rel.dot(n)
    if (back < -0.12 * shaftLen || back > 0.55 * shaftLen) return null
    if (abs(side) > 0.45 * shaftLen) return null
    if (back > maxBack) maxBack = back
    if (side > maxPos) {
      maxPos = side
      posIdx = i
    }
    if (-side > maxNeg) {
      maxNeg = -side
      negIdx = i
    }
  }
  val minWingSide = maxOf(5.0, 0.045 * shaftLen)
  if (posIdx < 0 || negIdx < 0 || maxPos < minWingSide || maxNeg < minWingSide) return null
  if (minOf(maxPos, maxNeg) < 0.40 * maxOf(maxPos, maxNeg)) return null

  val wingPos = point(posIdx) - tip
  val wingNeg = point(negIdx) - tip
  val backPos = -wingPos.dot(u)
  val backNeg = -wingNeg.dot(u)
  if (backPos <= 0.35 * maxPos || backPos >= 3.5 * maxPos) return null
  if (backNeg <= 0.35 * maxNeg || backNeg >= 3.5 * maxNeg) return null
  // M10 · Rifiuta anelli/riccioli («lecca-lecca») che rientrano ben oltre le estremità delle due ali.
  if (maxBack > maxOf(backPos, backNeg) * 1.35 + 4.0) return null

  val lenPos = wingPos.length()
  val lenNeg = wingNeg.length()
  val minWingLen = maxOf(8.0, 0.09 * shaftLen)
  val maxWingLen = 0.55 * shaftLen
  if (lenPos !in minWingLen..maxWingLen || lenNeg !in minWingLen..maxWingLen) return null
  if (headTravel > 3.6 * maxOf(lenPos, lenNeg)) return null

  // Raddrizza leggermente l'asse entro ~4° su orizzontale o verticale.
  val snappedU = when {
    abs(u.y) < 0.07 -> SheetPoint(sign(u.x), 0.0)
    abs(u.x) < 0.07 -> SheetPoint(0.0, sign(u.y))
    else -> u
  }
  val snappedN = SheetPoint(-snappedU.y, snappedU.x)
  val snappedTip = tail + snappedU * shaftLen
  // BLOCKER #1 · Garantisce sempre minHead <= maxHead anche per frecce corte (shaftLen in [28, 34.3)).
  val maxHead = 0.35 * shaftLen
  val minHead = minOf(maxOf(12.0, 0.12 * shaftLen), maxHead)
  val headLen = ((lenPos + lenNeg) * 0.5).coerceIn(minHead, maxHead)
  val cosHead = 0.8660254 // cos(30°)
  val sinHead = 0.5       // sin(30°)
  val leftWing = snappedTip - snappedU * (headLen * cosHead) + snappedN * (headLen * sinHead)
  val rightWing = snappedTip - snappedU * (headLen * cosHead) - snappedN * (headLen * sinHead)
  val firstWing = if (posIdx < negIdx) leftWing else rightWing
  val secondWing = if (posIdx < negIdx) rightWing else leftWing

  val vertices = listOf(tail, snappedTip, firstWing, snappedTip, secondWing)
  val segmentSteps = intArrayOf(6, 3, 3, 3)
  val totalPoints = 1 + segmentSteps.sum()

  // Media delle metriche di stilo per mantenere spessore/pressione coerenti col tratto originale.
  var pSum = 0.0
  var pCount = 0
  var tSum = 0.0
  var tCount = 0
  var oFirst: Float? = null
  for (i in 0 until size) {
    pressure(i)?.let { pSum += it; pCount++ }
    tilt(i)?.let { tSum += it; tCount++ }
    if (oFirst == null) oFirst = orientation(i)
  }
  val avgPressure = if (pCount > 0) (pSum / pCount).toFloat().coerceIn(0f, 1f) else null
  val avgTilt = if (tCount > 0) (tSum / tCount).toFloat().coerceIn(0f, 1.571f) else null
  val startTime = timeMs(0).coerceAtLeast(0)
  val endTime = maxOf(startTime, timeMs(size - 1))
  val duration = (endTime - startTime).toLong()

  val builder = InkPoints.Builder(totalPoints)
  var emitted = 0
  fun emit(pt: SheetPoint): Boolean {
    val x = pt.x.toFloat()
    val y = pt.y.toFloat()
    if (x !in -10_000_000f..10_000_000f || y !in -10_000_000f..10_000_000f) return false
    val time = if (totalPoints <= 1) startTime else startTime + ((emitted.toLong() * duration) / (totalPoints - 1)).toInt()
    builder.add(x, y, time, avgPressure, avgTilt, oFirst)
    emitted++
    return true
  }
  if (!emit(vertices[0])) return null
  for (seg in segmentSteps.indices) {
    val a = vertices[seg]
    val b = vertices[seg + 1]
    val steps = segmentSteps[seg]
    for (k in 1..steps) {
      val frac = k.toDouble() / steps
      if (!emit(a + (b - a) * frac)) return null
    }
  }
  return builder.build()
}
