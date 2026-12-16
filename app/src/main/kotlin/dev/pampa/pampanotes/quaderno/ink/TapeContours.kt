package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Path
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import kotlin.math.abs

/**
 * L'unione contiene soltanto segmenti. Da API 26 approximate(0) ne restituisce i vertici
 * senza ricampionare. Un moveTo ha la frazione di lunghezza del punto precedente. Verifichiamo
 * anche la chiusura, perché su un percorso lungo due frazioni vicine possono coincidere in Float.
 */
internal object TapeContours {
  private const val EPS = 1.0 / 4096
  private const val EPS2 = EPS * EPS

  /** Espandere dopo la sottrazione evita di perdere precisione su un foglio lungo.
   * Foglie, unione completa e ricostruzione delle intersezioni leggono gli stessi Float. */
  class Sweep {
    var count = 0
      private set
    var straight = false
      private set
    var maxX = 0f
      private set
    var maxY = 0f
      private set
    private var xs = FloatArray(0)
    private var ys = FloatArray(0)
    private var radius = 0f

    fun set(p: InkPoints, accepted: IntArray, n: Int, left: Float, top: Float, r: Float) {
      count = n
      radius = r
      if (xs.size <= n) {
        xs = FloatArray(n + 1)
        ys = FloatArray(n + 1)
      }
      maxX = 0f
      maxY = 0f
      val end = accepted[n]
      val horizontal = p.y(end) == p.y(0)
      val forward = if (horizontal) p.x(end) > p.x(0) else p.y(end) > p.y(0)
      straight = horizontal || p.x(end) == p.x(0)
      for (j in 0..n) {
        val i = accepted[j]
        xs[j] = p.x(i) - left
        ys[j] = p.y(i) - top
        maxX = maxOf(maxX, xs[j])
        maxY = maxOf(maxY, ys[j])
        if (j == 0 || !straight) continue
        val prev = accepted[j - 1]
        straight = if (horizontal) p.y(i) == p.y(0) && (p.x(i) > p.x(prev)) == forward
          else p.x(i) == p.x(0) && (p.y(i) > p.y(prev)) == forward
      }
    }

    fun segment(a: Int, b: Int, out: Path) = addSquareSegment(xs[a], ys[a], xs[b], ys[b], radius, out)

    // Lati dei quadrati e le due tangenti esterne di ogni segmento obliquo.
    inline fun edges(visit: (Float, Float, Float, Float) -> Unit) {
      val r = radius
      for (i in 0..count) {
        val x = xs[i]
        val y = ys[i]
        visit(x - r, y - r, x + r, y - r)
        visit(x + r, y - r, x + r, y + r)
        visit(x + r, y + r, x - r, y + r)
        visit(x - r, y + r, x - r, y - r)
        if (i == 0) continue
        val u = xs[i - 1]
        val v = ys[i - 1]
        if (x == u || y == v) continue
        val dy = if ((x > u) == (y > v)) -r else r
        visit(x + r, y + dy, u + r, v + dy)
        visit(x - r, y - dy, u - r, v - dy)
      }
    }
  }

  private data class Vertex(val x: Float, val y: Float) : Comparable<Vertex> {
    override fun compareTo(other: Vertex): Int = if (y != other.y) y.compareTo(other.y) else x.compareTo(other.x)
    var side: Side? = null
    var anchor: Vertex? = null

    fun distance2(other: Vertex): Double {
      val dx = x.toDouble() - other.x
      val dy = y.toDouble() - other.y
      return dx * dx + dy * dy
    }
  }

  private class Side(val x: Double, val y: Double, val dx: Double, val dy: Double) {
    fun intersection(other: Side): Vertex? {
      val cross = dx * other.dy - dy * other.dx
      if (cross == 0.0) return null
      val t = ((other.x - x) * other.dy - (other.y - y) * other.dx) / cross
      return Vertex((x + t * dx).toFloat(), (y + t * dy).toFloat())
    }
  }

  /** Un incrocio calcolato da due UNION può differire di qualche ULP anche se il
   * poligono è lo stesso. Ritroviamo il vertice sui lati originali in ordine di tratto,
   * entro EPS per distanza. La ricerca per intervallo evita il prodotto lati × vertici. */
  private fun anchor(vertices: List<Vertex>, sweep: Sweep) {
    val horizontal = sweep.maxX >= sweep.maxY
    fun key(v: Vertex) = if (horizontal) v.x else v.y
    val sorted = vertices.sortedBy { key(it) }
    sweep.edges { x, y, u, v ->
      val lo = (if (horizontal) minOf(x, u) else minOf(y, v)) - EPS
      val hi = (if (horizontal) maxOf(x, u) else maxOf(y, v)) + EPS
      var a = 0
      var b = sorted.size
      while (a < b) {
        val mid = (a + b) ushr 1
        if (key(sorted[mid]) < lo) a = mid + 1 else b = mid
      }
      val dx = u.toDouble() - x
      val dy = v.toDouble() - y
      val length2 = dx * dx + dy * dy
      while (a < sorted.size && key(sorted[a]) <= hi) {
        val point = sorted[a++]
        if (point.anchor != null) continue
        val px = point.x.toDouble() - x
        val py = point.y.toDouble() - y
        val cross = px * dy - py * dx
        if (cross * cross > EPS2 * length2) continue
        val dot = px * dx + py * dy
        if (dot < 0 || dot > length2) continue
        val side = Side(x.toDouble(), y.toDouble(), dx, dy)
        val first = point.side
        if (first == null) point.side = side else {
          val hit = first.intersection(side)
          if (hit != null && point.distance2(hit) <= EPS2) point.anchor = hit
        }
      }
    }
  }

  private class Ring(val points: List<Vertex>, val area: Double)

  fun canonical(source: Path, out: Path, sweep: Sweep? = null): Path {
    if (source.isEmpty) return source
    val polygon = source.approximate(0f)
    val raw = List(polygon.size / 3) { i -> Vertex(polygon[3 * i + 1], polygon[3 * i + 2]) }
    if (sweep != null) anchor(raw, sweep)
    val rings = ArrayList<Ring>()
    val vertices = ArrayList<Vertex>()
    var first = 0
    for (i in raw.indices) {
      if (i > first && polygon[3 * i] == polygon[3 * i - 3] && raw[i - 1] == raw[first]) {
        ring(vertices)?.let { rings.add(it) }
        vertices.clear()
        first = i
      }
      val point = raw[i].anchor ?: raw[i]
      if (vertices.isEmpty() || point.distance2(vertices.last()) > EPS2) {
        vertices.add(point)
      } else if (point < vertices.last()) {
        vertices[vertices.lastIndex] = point
      }
    }
    ring(vertices)?.let { rings.add(it) }
    if (rings.isEmpty()) return source
    rings.sortWith { a, b ->
      val order = b.area.compareTo(a.area)
      if (order != 0) order else comparePoints(a.points, b.points)
    }

    out.rewind()
    // Stesso verso anche nei fori. EVEN_ODD conserva i vuoti indipendentemente dal verso
    // che Skia ha scelto per ciascun contorno durante le unioni.
    out.fillType = Path.FillType.EVEN_ODD
    for (ring in rings) {
      val points = ring.points
      out.moveTo(points[0].x, points[0].y)
      for (i in 1 until points.size) out.lineTo(points[i].x, points[i].y)
      out.close()
    }
    return out
  }

  private fun ring(points: MutableList<Vertex>): Ring? {
    if (points.size > 1 && points.first().distance2(points.last()) <= EPS2) {
      points[0] = minOf(points.first(), points.last())
      points.removeAt(points.lastIndex)
    }
    if (points.size < 3) return null
    if (area(points) > 0.0) points.reverse()
    java.util.Collections.rotate(points, -origin(points))
    points.add(points.first())
    // Douglas–Peucker iterativo sull'anello chiuso. Misurare tutti i punti della corda
    // impedisce di raddrizzare per accumulo un arco a curvatura lieve.
    val keep = BooleanArray(points.size)
    val stack = IntArray(points.size)
    var top = 0
    var start = 0
    keep[0] = true
    stack[top++] = points.lastIndex
    while (top > 0) {
      val end = stack[top - 1]
      val a = points[start]
      val b = points[end]
      val dx = b.x.toDouble() - a.x
      val dy = b.y.toDouble() - a.y
      val length2 = dx * dx + dy * dy
      var far = -1
      var max = EPS2
      for (i in start + 1 until end) {
        val point = points[i]
        val px = point.x.toDouble() - a.x
        val py = point.y.toDouble() - a.y
        val dot = dx * px + dy * py
        val d2 = when {
          dot <= 0.0 -> point.distance2(a)
          dot >= length2 -> point.distance2(b)
          else -> {
            val cross = dx * py - dy * px
            cross * cross / length2
          }
        }
        if (d2 > max) {
          max = d2
          far = i
        }
      }
      if (far >= 0) {
        keep[far] = true
        stack[top++] = far
      } else {
        start = end
        top--
      }
    }
    val reduced = points.filterIndexed { i, _ -> keep[i] }
    if (reduced.size < 3) return null
    return Ring(reduced, abs(area(reduced)))
  }

  /** Doppia area con segno. In coordinate schermo il verso orario è positivo. */
  private fun area(points: List<Vertex>): Double {
    var previous = points.last()
    var sum = 0.0
    for (point in points) {
      sum += previous.x.toDouble() * point.y - previous.y.toDouble() * point.x
      previous = point
    }
    return sum
  }

  private fun origin(points: List<Vertex>): Int {
    var first = 0
    for (i in 1 until points.size) {
      if (points[i] < points[first] ||
        (points[i] == points[first] && comparePoints(points, points, i, first) < 0)) first = i
    }
    return first
  }

  private fun comparePoints(a: List<Vertex>, b: List<Vertex>, startA: Int = 0, startB: Int = 0): Int {
    for (i in 0 until minOf(a.size, b.size)) {
      val order = a[(startA + i) % a.size].compareTo(b[(startB + i) % b.size])
      if (order != 0) return order
    }
    return a.size.compareTo(b.size)
  }
}
