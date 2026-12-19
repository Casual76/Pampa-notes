package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Disco a centro e raggio lineari. I due raggi includono già la gomma.
 * Come in [EdgeIndex.contacts], intervalli chiusi anche sovrapposti, arresto al primo true.
 */
internal inline fun EdgeIndex.contactsTaper(
  x0: Double, y0: Double, x1: Double, y1: Double, startRadius: Double, endRadius: Double,
  crossinline hit: (Double, Double) -> Boolean,
): Boolean = contactsWithEdge(x0, y0, x1, y1, startRadius, endRadius) { _, from, to -> hit(from, to) }

internal inline fun EdgeIndex.contactsWithEdge(
  x0: Double, y0: Double, x1: Double, y1: Double, startRadius: Double, endRadius: Double,
  crossinline hit: (Edge, Double, Double) -> Boolean,
): Boolean {
  if (!startRadius.isFinite() || !endRadius.isFinite() || startRadius < 0.0 || endRadius < 0.0) return false
  // Anche x ± r e y ± r sono lineari, quindi bastano i due dischi estremi.
  val left = minOf(x0 - startRadius, x1 - endRadius)
  val top = minOf(y0 - startRadius, y1 - endRadius)
  val right = maxOf(x0 + startRadius, x1 + endRadius)
  val bottom = maxOf(y0 + startRadius, y1 + endRadius)
  if (outside(left, top, right, bottom)) return false
  return any(left, top, right, bottom) { edge ->
    if (startRadius == endRadius) {
      return@any edgeContactsDisk(edge, x0, y0, x1 - x0, y1 - y0, startRadius) { a, b -> hit(edge, a, b) }
    }
    val ax0 = x0 - edge.a.x
    val ay0 = y0 - edge.a.y
    val ax1 = x1 - edge.a.x
    val ay1 = y1 - edge.a.y
    val a0 = edge.dx * ax0 + edge.dy * ay0
    val a1 = edge.dx * ax1 + edge.dy * ay1
    if (edge.length == 0.0 || a0 < 0.0 || a1 < 0.0) {
      if (taperPoint(edge.a, x0, y0, x1, y1, startRadius, endRadius) { a, b -> hit(edge, a, b) }) return@any true
      if (edge.length == 0.0 || (a0 < 0.0 && a1 < 0.0)) return@any false
    }
    val bx0 = x0 - edge.b.x
    val by0 = y0 - edge.b.y
    val bx1 = x1 - edge.b.x
    val by1 = y1 - edge.b.y
    val b0 = -edge.dx * bx0 - edge.dy * by0
    val b1 = -edge.dx * bx1 - edge.dy * by1
    if (b0 < 0.0 || b1 < 0.0) {
      if (taperPoint(edge.b, x0, y0, x1, y1, startRadius, endRadius) { a, b -> hit(edge, a, b) }) return@any true
      if (b0 < 0.0 && b1 < 0.0) return@any false
    }

    // Proiezione sul segmento e distanza con segno fra -r(t) e +r(t).
    var low = 0.0
    var high = 1.0
    if (a0 < 0.0) low = a0 / (a0 - a1)
    if (a1 < 0.0) high = a0 / (a0 - a1)
    if (b0 < 0.0) low = b0 / (b0 - b1)
    if (b1 < 0.0) high = b0 / (b0 - b1)
    val d0 = taperArea(edge.a, edge.b.x, edge.b.y, x0, y0) / edge.length
    val d1 = taperArea(edge.a, edge.b.x, edge.b.y, x1, y1) / edge.length
    for (side in 0..1) {
      val gap0 = if (side == 0) startRadius - d0 else startRadius + d0
      val gap1 = if (side == 0) endRadius - d1 else endRadius + d1
      if (gap0 < 0.0) {
        if (gap1 < 0.0) return@any false
        low = maxOf(low, gap0 / (gap0 - gap1))
      } else if (gap1 < 0.0) {
        high = minOf(high, gap0 / (gap0 - gap1))
      }
    }
    low <= high && hit(edge, low, high)
  }
}

/**
 * Rispetto a un punto della gomma, con u = 1 - t, il contatto è
 * a u² + 2 b u t + c t² <= 0. Le radici in t/u evitano di dividere per
 * velocità² - variazioneRaggio², anche quando i dischi sono annidati.
 */
private inline fun taperPoint(
  p: SheetPoint, x0: Double, y0: Double, x1: Double, y1: Double, r0: Double, r1: Double,
  hit: (Double, Double) -> Boolean,
): Boolean {
  // Per grandezze estreme riscalare separatamente i due vettori omogenei
  // evita overflow e underflow nei prodotti di quarto grado.
  val k0 = taperScale(x0 - p.x, y0 - p.y, r0)
  val k1 = taperScale(x1 - p.x, y1 - p.y, r1)
  val dx0 = (x0 - p.x) * k0
  val dy0 = (y0 - p.y) * k0
  val dx1 = (x1 - p.x) * k1
  val dy1 = (y1 - p.y) * k1
  val radius0 = r0 * k0
  val radius1 = r1 * k1
  val a = taperNorm(dx0, dy0, radius0)
  val c = taperNorm(dx1, dy1, radius1)
  if (a <= 0.0 && c <= 0.0) return hit(0.0, 1.0)
  val b = dx0 * dx1 + dy0 * dy1 - radius0 * radius1
  if (a > 0.0 && c > 0.0) {
    if (b >= 0.0) return false
    // b² - ac perderebbe il raggio su tratti lunghi. Si cancellano prima i termini di quarto grado in x,y.
    val rx = radius1 * dx0 - radius0 * dx1
    val ry = radius1 * dy0 - radius0 * dy1
    val cross = if (k0 == 1.0 && k1 == 1.0) taperArea(p, x0, y0, x1, y1) else dx0 * dy1 - dx1 * dy0
    val radial = rx * rx + ry * ry
    val area = cross * cross
    val delta = radial - area
    val error = 8.0 * Math.ulp(maxOf(radial, area))
    if (delta < -error) return false
    if (delta <= error) {
      val t = taperRatio(a, -b, k0, k1)
      return hit(t, t)
    }
    val q = sqrt(delta) - b
    val low = taperRatio(a, q, k0, k1)
    // Se il contatto è più corto di un ulp, gli arrotondamenti possono invertire i limiti.
    return hit(low, maxOf(low, taperRatio(q, c, k0, k1)))
  }

  // Un estremo dentro e uno fuori. b² e -ac si sommano, si sceglie la radice senza sottrazioni.
  val root = sqrt(b * b - a * c)
  if (a > 0.0) {
    val low = when {
      b < 0.0 -> taperRatio(a, root - b, k0, k1)
      c == 0.0 -> 1.0
      else -> taperRatio(root + b, -c, k0, k1)
    }
    return hit(low, 1.0)
  }
  val high = when {
    b < 0.0 -> taperRatio(root - b, c, k0, k1)
    a == 0.0 -> 0.0
    else -> taperRatio(-a, root + b, k0, k1)
  }
  return hit(0.0, high)
}

private fun taperScale(x: Double, y: Double, r: Double): Double {
  if (r > 1e70) return 1.0 / r
  if (r >= 1e-70 || abs(x) >= 1e-70 || abs(y) >= 1e-70) return 1.0
  return 1.0 / maxOf(1e-280, maxOf(abs(x), abs(y)), r)
}

private fun taperRatio(t: Double, u: Double, k0: Double, k1: Double): Double {
  if (k0 == k1) return t / (t + u)
  val scale = maxOf(k0, k1)
  val numerator = t * (k1 / scale)
  return numerator / (numerator + u * (k0 / scale))
}

private fun taperNorm(x: Double, y: Double, r: Double): Double {
  val major = maxOf(abs(x), abs(y))
  val minor = minOf(abs(x), abs(y))
  val small = minor * minor
  val value = (major - r) * (major + r) + small
  return if (abs(value) <= 8.0 * Math.ulp(small)) 0.0 else value
}

// Il determinante può sottrarre due prodotti di ordine 10^14 per ricavare una distanza
// piccola. Solo in caso di cancellazione recuperiamo le parti perse (TwoDiff e Dekker).
private fun taperArea(p: SheetPoint, x0: Double, y0: Double, x1: Double, y1: Double): Double {
  val x = x0 - p.x
  val y = y0 - p.y
  val u = x1 - p.x
  val v = y1 - p.y
  val left = x * v
  val right = y * u
  val area = left - right
  if (abs(area) >= 1e-3 * maxOf(abs(left), abs(right))) return area
  val products = productTail(x, v, left) - productTail(y, u, right)
  val first = v * differenceTail(x0, p.x, x) - u * differenceTail(y0, p.y, y)
  val second = x * differenceTail(y1, p.y, v) - y * differenceTail(x1, p.x, u)
  return area + (products + first + second)
}

private fun differenceTail(a: Double, b: Double, diff: Double): Double {
  val part = a - diff
  return (a - (diff + part)) + (part - b)
}

private fun productTail(a: Double, b: Double, product: Double): Double {
  val x = 134217729.0 * a // 2^27 + 1
  val y = 134217729.0 * b
  val ah = x - (x - a)
  val bh = y - (y - b)
  val al = a - ah
  val bl = b - bh
  return (((ah * bh - product) + al * bh) + ah * bl) + al * bl
}
