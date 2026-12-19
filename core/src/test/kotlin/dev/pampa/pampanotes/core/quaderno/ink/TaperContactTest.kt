package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class TaperContactTest {
  private data class Span(val low: Double, val high: Double)
  private data class Sweep(
    val x0: Double, val y0: Double, val x1: Double, val y1: Double, val r0: Double, val r1: Double,
  ) {
    fun reversed() = Sweep(x1, y1, x0, y0, r1, r0)
  }

  private fun point(x: Double, y: Double) = listOf(SheetPoint(x, y))
  private fun line(x0: Double, y0: Double, x1: Double, y1: Double) =
    listOf(SheetPoint(x0, y0), SheetPoint(x1, y1))

  private fun collect(path: List<SheetPoint>, s: Sweep): List<Span> {
    val result = mutableListOf<Span>()
    val index = EdgeIndex(path, false)
    assertFalse(index.contactsTaper(s.x0, s.y0, s.x1, s.y1, s.r0, s.r1) { low, high ->
      assertTrue("[$low, $high] $s $path", 0.0 <= low && low <= high && high <= 1.0)
      result.add(Span(low, high))
      false
    })
    return result
  }

  private fun union(spans: List<Span>): List<Span> {
    val result = mutableListOf<Span>()
    for (span in spans.sortedBy { it.low }) {
      val last = result.lastOrNull()
      if (last == null || span.low > last.high + 1e-14) result.add(span)
      else result[result.lastIndex] = Span(last.low, maxOf(last.high, span.high))
    }
    return result
  }

  private fun expect(path: List<SheetPoint>, s: Sweep, low: Double, high: Double, tolerance: Double = 1e-13) {
    for (reverse in listOf(false, true)) {
      val actual = union(collect(if (reverse) path.reversed() else path, if (reverse) s.reversed() else s))
      val msg = "$s $path reversed=$reverse $actual"
      assertEquals(msg, 1, actual.size)
      assertEquals(msg, if (reverse) 1.0 - high else low, actual.single().low, tolerance)
      assertEquals(msg, if (reverse) 1.0 - low else high, actual.single().high, tolerance)
      if (low == high) assertEquals(msg, actual.single().low, actual.single().high, 0.0)
    }
  }

  @Test fun constantRadiusKeepsTheOriginalCallbacks() {
    val path = line(4.0, -1.0, 4.0, 1.0) + point(4.0, 1.0) + point(9.0, -1.0)
    for (radius in listOf(0.0, 1.0, 3.0)) {
      val original = mutableListOf<Span>()
      assertFalse(EdgeIndex(path, false).contacts(0.0, 0.0, 10.0, 0.0, radius) { a, b ->
        original.add(Span(a, b))
        false
      })
      assertEquals(original, collect(path, Sweep(0.0, 0.0, 10.0, 0.0, radius, radius)))
    }
  }

  @Test fun projectsOnTheSideAndBothCaps() {
    val sweep = Sweep(0.0, 0.0, 10.0, 0.0, 1.0, 3.0)
    expect(point(5.0, 0.0), sweep, 1.0 / 3, 0.75)
    expect(line(5.0, 0.0, 5.0, 0.0), sweep, 1.0 / 3, 0.75)
    expect(line(5.0, -9.0, 5.0, 9.0), sweep, 1.0 / 3, 0.75)
    expect(line(4.0, 0.0, 6.0, 0.0), sweep, 0.25, 0.875)
    expect(line(-5.0, 2.0, 15.0, 2.0), sweep, 0.5, 1.0)
    expect(line(-5.0, 0.0, 15.0, 0.0), sweep.copy(y0 = 1.0, y1 = 3.0), 0.0, 1.0)
    expect(point(7.0, 0.0), sweep, 0.5, 1.0)
    expect(point(13.0, 0.0), sweep, 1.0, 1.0)
  }

  @Test fun nestedDisksStationaryCenterAndEqualRates() {
    expect(point(3.0, 4.0), Sweep(0.0, 0.0, 0.0, 0.0, 2.0, 6.0), 0.75, 1.0)
    expect(point(3.0, 0.0), Sweep(0.0, 0.0, 1.0, 0.0, 0.0, 4.0), 0.6, 1.0)
    expect(point(0.0, 0.0), Sweep(0.0, 0.0, 3.0, 4.0, 0.0, 5.0), 0.0, 1.0)
    expect(point(0.0, 0.0), Sweep(0.0, 0.0, 3.0, 4.0, 0.0, 4.99), 0.0, 0.0)
    for (endRadius in listOf(4.99999999999, 5.0, 5.00000000001)) {
      expect(point(4.0, 0.0), Sweep(0.0, 0.0, 5.0, 0.0, 0.0, endRadius), 4.0 / (5 + endRadius), 1.0)
    }
  }

  @Test fun tangenciesAreSingleContacts() {
    val sweep = Sweep(0.0, 0.0, 5.0, 0.0, 1.0, 4.0)
    expect(point(1.0, 2.0), sweep, 0.5, 0.5)
    expect(line(1.0, 2.0, 1.0, 7.0), sweep, 0.5, 0.5)
    assertTrue(collect(point(1.0, 2.0 + 1e-10), sweep).isEmpty())
    val near = collect(point(1.0, 2.0 - 1e-10), sweep).single()
    assertTrue(near.low < 0.5 && near.high > 0.5)
    expect(point(-1.0, 0.0), sweep, 0.0, 0.0)
    expect(point(-0.6, 0.8), sweep.copy(r1 = 2.0), 0.0, 0.0)
    expect(line(-5.0, 0.0, 10.0, 0.0), sweep.copy(y0 = 0.0, y1 = 5.0, r0 = 0.0), 0.0, 0.0)
  }

  @Test fun shortContactsAtDocumentScale() {
    val far = 10_000_000.0
    val sweep = Sweep(-far, 0.0, far, 0.0, 0.125, 0.375)
    expect(point(0.0, 0.0), sweep, (far - 0.125) / (2 * far + 0.25), (far + 0.125) / (2 * far - 0.25), 2e-16)
    assertTrue(collect(point(0.0, 0.250001), sweep).isEmpty())
    expect(line(-far, -far, far, far), Sweep(1.0, 1.0, 1.0, 1.0, 0.0, 1.0), 0.0, 1.0)
    expect(point(far - 5, far), Sweep(far - 10, far, far, far, 1.0, 3.0), 1.0 / 3, 0.75)
    val diagonal = Sweep(-6e6, -8e6, 6e6, 8e6, 0.125, 0.375)
    val d = 0.25 + 1e-10
    assertTrue(collect(point(-0.8 * d, 0.6 * d), diagonal).isEmpty())
    expect(point(0.0, 0.0), diagonal, (far - 0.125) / (2 * far + 0.25), (far + 0.125) / (2 * far - 0.25), 2e-16)
  }

  @Test fun earlyExitAtACapDoesNotVisitTheRestOfTheSameEdge() {
    val index = EdgeIndex(line(4.0, 0.0, 6.0, 0.0), false)
    var calls = 0
    assertTrue(index.contactsTaper(0.0, 0.0, 10.0, 0.0, 1.0, 3.0) { _, _ ->
      calls++
      true
    })
    assertEquals(1, calls)
  }

  @Test fun traversesTheIndexAndStopsExactlyWhenRequested() {
    val path = List(35) { i -> SheetPoint(50.0 + i, 50.0 + i) } +
      line(8.0, 10.0, 8.0, -10.0) + line(2.0, -10.0, 2.0, 10.0)
    val index = EdgeIndex(path, false)
    val sweep = Sweep(0.0, 0.0, 10.0, 0.0, 0.5, 1.0)
    val contacts = union(collect(path, sweep))
    assertEquals(2, contacts.size)
    assertEquals(1.5 / 10.5, contacts[0].low, 1e-14)
    assertEquals(2.5 / 9.5, contacts[0].high, 1e-14)
    assertEquals(7.5 / 10.5, contacts[1].low, 1e-14)
    assertEquals(8.5 / 9.5, contacts[1].high, 1e-14)
    for (stop in 1..3) {
      var calls = 0
      val found = index.contactsTaper(0.0, 0.0, 10.0, 0.0, 0.5, 1.0) { _, _ -> ++calls == stop }
      assertEquals(stop <= 2, found)
      assertEquals(minOf(stop, 2), calls)
    }
    assertFalse(index.contactsTaper(-5.0, 0.0, -3.0, 1.0, 0.0, 1.0) { _, _ -> error("outside") })
  }

  // Oracolo indipendente: distanza euclidea al punto più vicino del segmento finito.
  // La distanza da un convesso meno una funzione affine è convessa. Cerchiamo il minimo
  // per trisezione, poi i due zeri per bisezione, senza usare l'equazione della punta.
  private fun oracle(a: SheetPoint, b: SheetPoint, s: Sweep): Span? {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val norm2 = dx * dx + dy * dy
    fun gap(t: Double): Double {
      val x = (s.x0 - a.x) * (1 - t) + (s.x1 - a.x) * t
      val y = (s.y0 - a.y) * (1 - t) + (s.y1 - a.y) * t
      val u = if (norm2 == 0.0) 0.0 else ((x * dx + y * dy) / norm2).coerceIn(0.0, 1.0)
      return hypot(x - u * dx, y - u * dy) - (s.r0 * (1 - t) + s.r1 * t)
    }
    fun boundary(outside: Double, inside: Double): Double {
      var out = outside
      var within = inside
      repeat(56) {
        val t = (out + within) / 2
        if (gap(t) > 0) out = t else within = t
      }
      return within
    }
    if (gap(0.0) <= 0) return Span(0.0, if (gap(1.0) <= 0) 1.0 else boundary(1.0, 0.0))
    if (gap(1.0) <= 0) return Span(boundary(0.0, 1.0), 1.0)
    var left = 0.0
    var right = 1.0
    repeat(88) {
      val third = (right - left) / 3
      if (gap(left + third) < gap(right - third)) right -= third else left += third
    }
    val t = (left + right) / 2
    if (gap(t) > 0) return null
    return Span(boundary(0.0, t), boundary(1.0, t))
  }

  @Test fun differentialAgainstDistanceToFiniteSegments() {
    val random = Random(4147)
    fun coord() = random.nextDouble(-20.0, 20.0)
    fun radius() = random.nextDouble(0.01, 12.0)
    repeat(10_000) { i ->
      val ox = if (i % 3 == 0) 9_999_950.0 else 0.0
      val oy = if (i % 4 == 0) -9_999_950.0 else 0.0
      val size = when {
        i % 97 == 0 -> 26
        i % 5 == 0 -> 1
        else -> 2
      }
      val path = List(size) { SheetPoint(ox + coord(), oy + coord()) }
      val x = ox + coord()
      val y = oy + coord()
      val s = Sweep(x, y, if (i % 7 == 0) x else ox + coord(), if (i % 7 == 0) y else oy + coord(),
        if (i % 11 == 0) 0.0 else radius(), if (i % 13 == 0 && i % 11 != 0) 0.0 else radius())
      val expected = union((0 until maxOf(1, path.lastIndex)).mapNotNull { j ->
        oracle(path[j], path[minOf(j + 1, path.lastIndex)], s)
      })
      val actual = union(collect(path, s))
      val msg = "case $i $path $s $expected $actual"
      assertEquals(msg, expected.size, actual.size)
      expected.forEachIndexed { j, span ->
        assertEquals(msg, span.low, actual[j].low, 1e-11)
        assertEquals(msg, span.high, actual[j].high, 1e-11)
      }
    }
  }

  @Test fun obliqueLineAcrossTheDocumentAndVerySmallRadiusChange() {
    val edge = line(-7_500_000.0, -10_000_000.0, 7_500_000.0, 10_000_000.0)
    // Normale unitaria (-4/5, 3/5). La distanza del punto (0, 1/8) è 3/40.
    expect(edge, Sweep(0.0, 0.125, 0.0, 0.125, 0.0749999, 0.0750001), 0.5, 1.0, 1e-9)
    // Anche con punto non rappresentabile esattamente sul reticolo dei milioni.
    val y = 0.123456789
    val distance = 0.6 * y
    expect(edge, Sweep(0.0, y, 0.0, y, distance - 1e-7, distance + 1e-7), 0.5, 1.0, 1e-9)
  }

  @Test fun veryLargeFiniteRadiusDoesNotOverflow() {
    val sweep = Sweep(2.0, 2.0, 2.0, 2.0, 1.0, Double.MAX_VALUE)
    expect(point(0.0, 0.0), sweep, (hypot(2.0, 2.0) - 1.0) / Double.MAX_VALUE, 1.0, 1e-320)
  }

  @Test fun intervalsAreOrderedEvenBelowOneUlpOfTime() {
    val sweep = Sweep(-1465663.205820173, 0.0, 5459625.7041745875, 0.0, 1e-10, 2e-10)
    val t = -sweep.x0 / (sweep.x1 - sweep.x0)
    val contact = collect(point(0.0, 0.0), sweep).single()
    assertEquals(t, contact.low, 2e-16)
    assertEquals(t, contact.high, 2e-16)
    expect(point(1e-200, 2e-200), Sweep(0.0, 0.0, 5e-200, 0.0, 1e-200, 4e-200), 0.5, 0.5)
  }
}
