package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class EraserWindowTest {
  @Test fun clippedContactMatchesTheVisibleAreaOfEachNibAcrossAllFourCorners() {
    val window = EraserWindow(15.0, 90.0, 20.0, 80.0)
    val random = Random(1977)
    for (brush in listOf(Brush.MONOLINE, Brush.BRUSH, Brush.PENCIL, Brush.FOUNTAIN, Brush.HIGHLIGHTER)) {
      repeat(600) {
        val points = InkPoints.Builder().apply {
          repeat(2) { i ->
            add(random.nextInt(-40, 141).toFloat(), random.nextInt(-40, 141).toFloat(), i * 100,
              random.nextFloat(), random.nextFloat() * 1.4f, random.nextFloat() * 3f)
          }
        }.build()
        val ink = PenStroke(id = "s", brush = brush, width = random.nextInt(1, 50).toFloat(), points = points)
        val x = points.x(0).toDouble()
        val y = points.y(0).toDouble()
        val u = points.x(1).toDouble()
        val v = points.y(1).toDouble()
        val r = ink.tipRadius(0).toDouble()
        val s = ink.tipRadius(1).toDouble()
        val a = random.nextDouble(0.0, .45)
        val b = random.nextDouble(.55, 1.0)
        val hit = window.clip(ink, 0, x, y, u, v, a, b)
        if (hit) assertTrue(window.start >= a && window.end <= b && window.start < window.end)
        for (i in 0..64) {
          val t = a + (b - a) * (i / 64.0)
          val px = x + (u - x) * t
          val py = y + (v - y) * t
          val dx = abs(px - px.coerceIn(15.0, 90.0))
          val dy = abs(py - py.coerceIn(20.0, 80.0))
          val distance = if (brush == Brush.HIGHLIGHTER) maxOf(dx, dy) else hypot(dx, dy)
          val clearance = r + t * (s - r) - distance
          if (abs(clearance) < 1e-8) continue
          val kept = hit && t >= window.start - 1e-12 && t <= window.end + 1e-12
          if (kept != (clearance > 0)) fail("$brush $x,$y to $u,$v radii $r,$s at $t clearance=$clearance")
        }
      }
    }
  }
}
