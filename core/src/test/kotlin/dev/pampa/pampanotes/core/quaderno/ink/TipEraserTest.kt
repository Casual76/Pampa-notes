package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test

class TipEraserTest {
  private val pens = listOf(Brush.PENCIL, Brush.BRUSH, Brush.FOUNTAIN)
  private fun line(
    brush: Brush, pressure: Float, y: Float, endPressure: Float = pressure,
    width: Float = 4f, tilt: Float = 0f, id: String = "ink",
  ) = PenStroke(id = id, brush = brush, width = width, audio = AudioAnchor("part", 100, 1100),
    points = InkPoints.Builder().apply {
      add(50f, y, 0, pressure, tilt, 1.57f)
      add(150f, y, 1000, endPressure, tilt, 1.57f)
    }.build())

  private val pass = listOf(SheetPoint(70.0, 100.0), SheetPoint(130.0, 100.0))
  private val crossing = listOf(SheetPoint(100.0, 50.0), SheetPoint(100.0, 150.0))

  @Test fun wholeEraserKeepsTheLightLetterAndRemovesTheHeavyOneItTouches() {
    for (brush in pens) {
      val light = line(brush, .1f, 90f, id = "light")
      val heavy = line(brush, 1f, 111f, tilt = 1.2f, id = "heavy")
      assertTrue(light.tipRadius(0) < 2f)
      assertTrue(heavy.tipRadius(0) > 3f)
      val source = NotePage(strokes = listOf(light, heavy))
      val result = InkEdits.erase(source, pass, 8f, false, true)
      assertEquals(brush.name, listOf(light), result.strokes)
      assertSame(light, result.strokes.single())
      val gesture = EraseGesture(source, 8f, highlighterOnly = false, wholeStroke = true)
      assertTrue(gesture.extend(pass))
      assertNull(gesture.piecesOf(light))
      assertTrue(checkNotNull(gesture.piecesOf(heavy)).isEmpty())
      assertEquals(result, gesture.result())
    }
  }

  @Test fun theThinEndOfATaperDoesNotInheritTheWideEnd() {
    val ink = line(Brush.BRUSH, 0f, 100f, 1f, width = 10f)
    val page = NotePage(strokes = listOf(ink))
    for (whole in listOf(false, true)) {
      assertSame(page, InkEdits.erase(page, listOf(SheetPoint(50.0, 111.0)), 10f, false, whole))
      assertNotSame(page, InkEdits.erase(page, listOf(SheetPoint(150.0, 118.0)), 10f, false, whole))
    }
  }

  @Test fun theHoleLeavesRoomForTheInkAtEachNewEndpoint() {
    for (brush in pens) for (pressure in listOf(.1f, .8f, 1f)) {
      val ink = line(brush, pressure, 100f, tilt = 1.2f)
      val page = NotePage(strokes = listOf(ink))
      val erased = InkEdits.erase(page, crossing, 14f, false, false)
      val (left, right) = erased.strokes
      assertEquals(86f, left.points.x(1) + left.tipRadius(1), .0001f)
      assertEquals(114f, right.points.x(0) - right.tipRadius(0), .0001f)
      assertEquals(pressure, left.points.pressure(1))
      assertEquals(pressure, right.points.pressure(0))
      assertEquals("part", right.audio?.partId)
      val again = InkEdits.erase(erased, crossing, 14f, false, false)
      assertEquals(erased, again)
    }
  }

  @Test fun theCutInterpolatesTheTwoPaintedRadiiAndTrimsTheAudioAtTheSameTime() {
    val ink = line(Brush.BRUSH, 0f, 100f, 1f, width = 10f)
    val page = NotePage(strokes = listOf(ink))
    // At zero tilt the brush radius grows from 0.8 to 9.2 over 100 units.
    val a = (50.0 - 10.8) / (100.0 + 8.4)
    val b = (50.0 + 10.8) / (100.0 - 8.4)
    for (path in listOf(crossing, crossing.reversed())) {
      val (left, right) = InkEdits.erase(page, path, 10f, false, false).strokes
      assertEquals(50.0 + 100.0 * a, left.points.x(1).toDouble(), .0001)
      assertEquals(50.0 + 100.0 * b, right.points.x(0).toDouble(), .0001)
      assertEquals(a.toFloat(), checkNotNull(left.points.pressure(1)), .0001f)
      assertEquals(b.toFloat(), checkNotNull(right.points.pressure(0)), .0001f)
      assertEquals(AudioAnchor("part", 100, 100L + (1000 * a).roundToInt()), left.audio)
      assertEquals(AudioAnchor("part", 100L + (1000 * b).roundToInt(), 1100), right.audio)
      assertEquals(1000 - (1000 * b).roundToInt(), right.points.timeMs(1))
    }
  }

  @Test fun aTapOnADotUsesTheSameTipAndTheFilterStillOwnsTheDecision() {
    val ink = line(Brush.PENCIL, 1f, 111f, tilt = 1.2f).copy(points = InkPoints.Builder().apply {
      add(100f, 111f, 0, 1f, 1.2f)
    }.build())
    val page = NotePage(strokes = listOf(ink))
    for (whole in listOf(false, true)) {
      assertTrue(InkEdits.erase(page, pass, 8f, false, whole).strokes.isEmpty())
      assertSame(page, InkEdits.erase(page, pass, 8f, true, whole))
      assertSame(page, InkEdits.erase(page, pass, 8f, false, whole, true))
    }
  }

  @Test fun consecutiveCutsKeepTheOriginalNibEvenWhenTheirEdgesFallInsideTheSameSegment() {
    val pass = listOf(SheetPoint(82.0, 100.0), SheetPoint(91.0, 100.0), SheetPoint(104.0, 100.0),
      SheetPoint(109.0, 100.0), SheetPoint(121.0, 100.0))
    for (brush in pens) {
      val stroke = line(brush, .05f, 100f, .95f, width = 12f).copy(points = InkPoints.Builder().apply {
        add(50f, 100f, 0, .05f, .1f, 0f)
        add(150f, 100f, 997, .95f, 1.3f, 1.5f)
      }.build())
      val before = NotePage(strokes = listOf(stroke))
      for (route in listOf(pass, pass.reversed())) {
        val once = InkEdits.erase(before, route, 6f, false, false)
        for (size in 1..route.size) {
          val gesture = EraseGesture(before, 6f, false, false)
          for (packet in route.chunked(size)) gesture.extend(packet)
          val result = gesture.result()
          assertEquals(2, result.strokes.size)
          for (i in 0..1) {
            assertEquals("$brush, $size, $i", once.strokes[i].points, result.strokes[i].points)
            assertEquals(once.strokes[i].audio, result.strokes[i].audio)
            assertEquals(once.strokes[i].id, result.strokes[i].id)
          }
        }
      }
    }
  }

  @Test fun aLongCorrectionAcrossBendsHasTheSameInkAndAudioRegardlessOfEventPackets() {
    val path = (0..100).map { SheetPoint(70.0 + it * 2.5, 90.0 + 14 * kotlin.math.sin(.42 * it)) }
    val lines = pens.map { brush ->
      val points = InkPoints.Builder()
      for (i in 0..32) points.add(40f + 10f * i, 100f + 17f * kotlin.math.cos(i * .6f),
        i * 27, (i % 7) / 6f, (i % 5) * .3f, i * .12f - 2f)
      PenStroke(id = brush.name, brush = brush, width = 7f, points = points.build(),
        audio = AudioAnchor("part", 800, 1800))
    }
    val page = NotePage(strokes = lines)
    val expected = InkEdits.erase(page, path, 4f, false, false)
    for (packet in listOf(1, 3, 10, 100)) {
      var live = EraseGesture(page, 4f, false, false)
      val packets = path.chunked(packet)
      for ((step, group) in packets.withIndex()) {
        live.extend(group)
        if (step == packets.size / 2) live = live.rebase(page.copy(strokes = lines.map { it.copy() }))
      }
      val actual = live.result()
      assertEquals(expected.strokes.map { it.points }, actual.strokes.map { it.points })
      assertEquals(expected.strokes.map { it.audio }, actual.strokes.map { it.audio })
      assertEquals(expected.strokes.map { it.id }, actual.strokes.map { it.id })
    }
  }
}
