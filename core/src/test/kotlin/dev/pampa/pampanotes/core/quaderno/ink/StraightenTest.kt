package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class StraightenTest {
  private fun drawn(vararg xy: Int) = PenStroke("shape", Brush.MONOLINE, 37, 3f, InkPoints.Builder().apply {
    for (i in xy.indices step 2) {
      add(xy[i].toFloat(), xy[i + 1].toFloat(), i * 5, i.toFloat() / xy.size, 0f, if (i == 0) null else -1f)
    }
  }.build(), AudioAnchor("part", 100, 100 + xy.size * 5L))

  private fun regularized(stroke: PenStroke): InkPoints {
    val result = InkEdits.straighten(stroke)
    assertNotSame(stroke, result)
    assertEquals(stroke.copy(points = result.points), result)
    assertEquals(stroke.points.size, result.points.size)
    for (i in 0 until stroke.points.size) {
      assertEquals(stroke.points.timeMs(i), result.points.timeMs(i))
      assertEquals(stroke.points.pressure(i), result.points.pressure(i))
      assertEquals(stroke.points.tilt(i), result.points.tilt(i))
      assertEquals(stroke.points.orientation(i), result.points.orientation(i))
    }
    return result.points
  }

  private fun assertClosed(points: InkPoints) {
    assertEquals(points.x(0), points.x(points.size - 1), 0.0001f)
    assertEquals(points.y(0), points.y(points.size - 1), 0.0001f)
  }

  @Test fun lineKeepsBothEndpointsAndSamplingOrder() {
    val line = drawn(4, 5, 15, 17, 44, 44, 64, 65, 64, 65)
    val points = regularized(line)
    assertEquals(4f, points.x(0), 0f)
    assertEquals(65f, points.y(4), 0f)
    for (i in 1 until points.size) {
      assertTrue(points.x(i) >= points.x(i - 1))
      assertEquals(1f, points.y(i) - points.x(i), 0.0001f)
    }
    assertEquals(17f, line.points.y(1), 0f)
  }

  @Test fun projectionOfAResumedDiagonalPreservesTimingAnglesAndSampleOrder() {
    val b = InkPoints.Builder()
    b.add(5f, 9f, 0)
    b.add(45f, 38f, 200, .7f, .3f)
    repeat(8) { b.add(45f, 38f, 201 + it) }
    b.add(44f, 37f, 952, .9f)
    b.add(64f, 51f, 1000, null, null, -.7f)
    b.add(105f, 79f, 1100, .6f, .5f, .2f)
    val raw = b.snapshot()
    val excerpt = b.snapshot(13, listOf(2..9))
    val line = regularized(PenStroke(id = "held", points = excerpt))
    assertEquals(5, line.size)
    val expected = (40.0 * 100 + 29.0 * 70) / 14900.0
    assertEquals((5 + expected * 100).toFloat(), line.x(1), 0f)
    assertEquals((9 + expected * 70).toFloat(), line.y(1), 0f)
    assertEquals(line.x(1), line.x(2), 0f)
    assertEquals(line.y(1), line.y(2), 0f)
    assertEquals(105f, line.x(4), 0f)
    assertEquals(79f, line.y(4), 0f)
    assertEquals(38f, raw.y(1), 0f)
    assertEquals(37f, excerpt.y(2), 0f)
  }

  @Test fun wobblyRectangleClosesWithFourRightAnglesEvenWhenStartedOnASide() {
    val points = regularized(drawn(41, 1, 80, 0, 81, 25, 80, 49, 40, 50, 0, 51, 1, 25, 0, 0, 40, 2))
    assertClosed(points)
    assertEquals(points.x(1), points.x(2), 0.001f)
    assertEquals(points.x(1), points.x(3), 0.001f)
    assertEquals(points.y(3), points.y(5), 0.001f)
    assertEquals(points.x(5), points.x(7), 0.001f)
    assertEquals(points.y(7), points.y(1), 0.001f)
    assertEquals(points.y(1), points.y(0), 0.001f)
    assertEquals(80f, points.x(1) - points.x(5), 3f)
  }

  @Test fun triangleFollowsTheOriginalTraversal() {
    val points = regularized(drawn(0, 0, 19, 32, 40, 60, 61, 31, 80, 0, 42, 1, 1, 0))
    assertClosed(points)
    for (i in 0..4 step 2) {
      val cross = (points.x(i + 1) - points.x(i)) * (points.y(i + 2) - points.y(i)) -
        (points.y(i + 1) - points.y(i)) * (points.x(i + 2) - points.x(i))
      assertEquals(0f, cross, 0.001f)
    }
    assertEquals(60f, points.y(2), 2f)
  }

  @Test fun circleAndEllipseCloseWithoutLosingSampleChannels() {
    for (ry in listOf(25, 50)) {
      val xy = (0..32).flatMap { i ->
        val angle = (i % 32) * PI / 16
        val noise = if (i % 2 == 0 || i % 8 == 1 || i % 8 == 7) 0 else 1
        listOf((50 * cos(angle)).roundToInt() + noise, (ry * sin(angle)).roundToInt() - noise)
      }
      val points = regularized(drawn(*xy.toIntArray()))
      assertClosed(points)
      for (i in 0 until points.size) {
        assertEquals(1.0, hypot(points.x(i) / 50.0, points.y(i) / ry.toDouble()), 0.001)
      }
    }
  }

  @Test fun smallWritingReversalsDotsOpenCurvesAndScribblesStayUntouched() {
    for (stroke in listOf(
      drawn(0, 2), drawn(0, 2, 0, 2, 0, 2), drawn(0, 0, 7, 1, 10, 0),
      drawn(0, 0, 40, 1, 12, 0, 80, 1), drawn(0, 0, 40, 21, 80, 1),
      drawn(0, 0, 55, 55, 55, 0, 0, 55, 0, 0),
      drawn(0, 0, 60, 10, 25, 28, 40, 42, 10, 57, 0, 32, 1, 1),
    )) assertSame(stroke, InkEdits.straighten(stroke))
  }
}
