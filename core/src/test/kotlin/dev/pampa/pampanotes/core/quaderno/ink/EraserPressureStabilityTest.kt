package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class EraserPressureStabilityTest {
  private val crossing = listOf(SheetPoint(100.0, 45.0), SheetPoint(100.0, 155.0))

  private fun page(brush: Brush, variant: Int): NotePage {
    val ink = InkPoints.Builder().apply {
      when (variant) {
        0 -> { add(50f, 100f, 0, 1f, 0f, 0f); add(150f, 100f, 1000, .05f, 1.56f, 3.14f) }
        1 -> { add(50f, 100f, 0, .2f, 0f, 0f); add(150f, 100f, 1000, .4f, 0f, 3.14f) }
        2 -> { add(50f, 100f, 0, .05f, 0f, 0f); add(150f, 100f, 1000) }
        else -> { add(50f, 100f, 0, .05f, .1f, 0f); add(150f, 100f, 1000, .95f, 1.3f, 1.5f) }
      }
    }.build()
    return NotePage(id = "page", strokes = listOf(PenStroke("ink", brush, width = 12f, points = ink,
      audio = AudioAnchor("part", 5000, 6000))))
  }

  @Test fun theCutEndsStayClearOnTheirOwnAndRepeatingThePassPreservesAudio() {
    for (brush in listOf(Brush.PENCIL, Brush.BRUSH, Brush.FOUNTAIN)) for (variant in 0..3) {
      val source = page(brush, variant)
      val first = InkEdits.erase(source, crossing, 8f, false, false)
      assertEquals(2, first.strokes.size)
      for ((i, part) in first.strokes.withIndex()) {
        val end = 1 - i
        val intrusion = 8f + part.tipRadius(end) - abs(100f - part.points.x(end))
        assertTrue("$brush variant $variant intrusion $intrusion", intrusion < .0001f)
        if (variant == 2) {
          assertNull(part.points.pressure(end))
          assertNull(part.points.tilt(end))
          assertNull(part.points.orientation(end))
        }
      }
      val again = InkEdits.erase(first, crossing.reversed(), 8f, false, false)
      assertEquals("$brush variant $variant", first.strokes.map { it.audio }, again.strokes.map { it.audio })
      assertEquals(first.strokes.map { it.points }, again.strokes.map { it.points })
    }
  }

  @Test fun missingReadingsAtOneEndCannotChangeACollinearCutOrItsAudioTime() {
    for (brush in listOf(Brush.PENCIL, Brush.BRUSH, Brush.FOUNTAIN)) {
      val source = page(brush, 2)
      fun path(n: Int) = List(n + 1) { step ->
        val fraction = step.toDouble() / n - .5
        SheetPoint(100 + 110 * fraction, 100 + 50 * fraction)
      }
      val expected = InkEdits.erase(source, path(1), 8f, false, false)
      for (n in listOf(7, 11, 50, 100)) for (pack in listOf(1, n + 1)) {
        val pass = EraseGesture(source, 8f, false, false)
        for (samples in path(n).chunked(pack)) pass.extend(samples)
        val actual = pass.result()
        assertEquals("$brush n=$n packet=$pack", expected.strokes.map { it.audio }, actual.strokes.map { it.audio })
        assertEquals(expected.strokes.map { it.points }, actual.strokes.map { it.points })
      }
    }
  }

  @Test fun twoObliqueCutsMeetingAtAFloatCoordinateCannotLeaveAnInkDot() {
    val stroke = PenStroke("ink", Brush.BRUSH, width = 8f,
      points = InkPoints.Builder().apply { add(50f, 100f, 0, 0f); add(150f, 100f, 1000, 1f) }.build(),
      audio = AudioAnchor("part", 5000, 6000))
    val source = NotePage(id = "page", strokes = listOf(stroke))
    for (n in listOf(1, 3, 9, 11, 13, 50)) {
      fun side(x: Double, i: Int) = SheetPoint(x - 30 + 60.0 * i / n, 60 + 80.0 * i / n)
      val path = List(n + 1) { side(85.0, it) } + List(n + 1) { side(115.0, n - it) }
      for (size in listOf(1, path.size)) {
        val pass = EraseGesture(source, 8f, false, false)
        for (packet in path.chunked(size)) pass.extend(packet)
        val result = pass.result()
        assertEquals("n=$n size=$size", 2, result.strokes.size)
        assertTrue(result.strokes.all { it.points.x(0) != it.points.x(1) })
        assertEquals(result, InkEdits.erase(source, path, 8f, false, false))
      }
    }
  }
}
