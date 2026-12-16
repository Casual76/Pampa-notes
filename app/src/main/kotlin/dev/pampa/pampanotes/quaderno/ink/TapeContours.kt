package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Path
import kotlin.math.abs
import kotlin.math.round

/**
 * L'unione contiene soltanto segmenti. Da API 26 approximate(0) ne restituisce i vertici
 * senza ricampionare. Un moveTo ha la frazione di lunghezza del punto precedente. Verifichiamo
 * anche la chiusura, perché su un percorso lungo due frazioni vicine possono coincidere in Float.
 */
internal object TapeContours {
  // Le intersezioni calcolate a livelli diversi di UNION possono distare qualche ULP.
  // Griglia binaria di 1/8192 di unità del foglio (spostamento per asse <= 1/2048 px a 8×).
  private const val GRID = 8192.0
  private const val EPS = 2.0 / GRID

  private fun snap(x: Float): Float = (round(x * GRID) / GRID).toFloat().let { if (it == 0f) 0f else it }

  private data class Vertex(val x: Float, val y: Float) : Comparable<Vertex> {
    override fun compareTo(other: Vertex): Int = if (y != other.y) y.compareTo(other.y) else x.compareTo(other.x)
  }

  private class Ring(val points: List<Vertex>, val area: Double)

  fun canonical(source: Path, out: Path): Path {
    if (source.isEmpty) return source
    val polygon = source.approximate(0f)
    val rings = ArrayList<Ring>()
    val vertices = ArrayList<Vertex>()
    var first = 0
    for (i in polygon.indices step 3) {
      if (i > first && polygon[i] == polygon[i - 3] &&
        polygon[i - 2] == polygon[first + 1] && polygon[i - 1] == polygon[first + 2]) {
        ring(vertices)?.let { rings.add(it) }
        vertices.clear()
        first = i
      }
      val point = Vertex(snap(polygon[i + 1]), snap(polygon[i + 2]))
      if (point != vertices.lastOrNull()) vertices.add(point)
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
    if (points.size > 1 && points.first() == points.last()) points.removeAt(points.lastIndex)
    if (points.size < 3) return null
    // Anche la riduzione deve procedere nello stesso ordine quando più punti sono quasi allineati.
    // Antiorario sullo schermo (area negativa), come molti contorni storici a mano libera.
    if (area(points) > 0.0) points.reverse()
    val start = origin(points)
    val reduced = ArrayList<Vertex>(points.size)
    for (i in points.indices) {
      val next = points[(start + i) % points.size]
      while (reduced.size >= 2 && between(reduced[reduced.lastIndex - 1], reduced.last(), next)) {
        reduced.removeAt(reduced.lastIndex)
      }
      reduced.add(next)
    }
    // Chiude la pila anche a cavallo dell'origine, senza spostare ogni volta l'intero array.
    var lo = 0
    var hi = reduced.lastIndex
    while (hi - lo >= 2) {
      when {
        between(reduced[hi - 1], reduced[hi], reduced[lo]) -> hi--
        between(reduced[hi], reduced[lo], reduced[lo + 1]) -> lo++
        else -> break
      }
    }
    if (hi - lo < 2) return null
    val ring = reduced.subList(lo, hi + 1)
    java.util.Collections.rotate(ring, -origin(ring))
    return Ring(ring, abs(area(ring)))
  }

  // B proiettato fra A e C, distanza dalla retta AC <= EPS. Mai cancellare un'inversione.
  private fun between(a: Vertex, b: Vertex, c: Vertex): Boolean {
    val dx = b.x.toDouble() - a.x
    val dy = b.y.toDouble() - a.y
    val ex = c.x.toDouble() - b.x
    val ey = c.y.toDouble() - b.y
    if (dx * ex + dy * ey < 0.0) return false
    val cross = dx * ey - dy * ex
    val x = dx + ex
    val y = dy + ey
    return cross * cross <= EPS * EPS * (x * x + y * y)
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
