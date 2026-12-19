package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkBlocks
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class CutNibsTest {
  private val turn = listOf(SheetPoint(490.0, 612.0), SheetPoint(540.0, 612.0), SheetPoint(540.0, 550.0))

  private fun roundTrip(strokes: List<PenStroke>): List<PenStroke> =
    InkBlocks.decode(InkBlocks.encode(strokes), InkBlocks.Budget(128, 4096))

  private fun line(brush: Brush): PenStroke = PenStroke(
    id = "ink", brush = brush, width = 12f, audio = AudioAnchor("part", 5000, 6000),
    points = InkPoints.Builder().apply {
      if (brush == Brush.BRUSH) {
        add(490f, 600f, 0, .05f, 0f, 0f)
        add(590f, 600f, 1000)
      } else {
        add(490f, 600f, 0, .2f, 0f, 0f)
        add(590f, 600f, 1000, .4f, 0f, 3.14f)
      }
    }.build(),
  )

  @Test fun anLShapedPassLeavesBothBranchesClearAndPreservesAudioAtTheSecondPass() {
    for (brush in listOf(Brush.BRUSH, Brush.FOUNTAIN)) {
      val source = line(brush)
      val page = NotePage(id = "page", strokes = listOf(source))
      val once = InkEdits.erase(page, turn, 8f, false, false)
      assertEquals(2, once.strokes.size)
      val left = once.strokes.first()
      val x = left.points.x(1)
      val expected = source.tipRadius(0) + (source.tipRadius(1) - source.tipRadius(0)) * (x - 490f) / 100f
      // The centre is stored as a Float. Its radius compensates for up to half
      // a horizontal sample step, plus rounding the radius itself.
      assertEquals(expected, left.tipRadius(1), Math.ulp(x) / 2 + 2 * Math.ulp(expected))
      assertTrue(left.tipRadius(1) + 8f <= 12.0001f)
      assertEquals(540f, x + left.tipRadius(1) + 8f, .0001f)
      if (brush == Brush.BRUSH) assertNull(left.points.pressure(1))
      val restored = once.copy(strokes = roundTrip(once.strokes))
      assertEquals(once, restored)
      assertEquals(once, InkEdits.erase(restored, turn, 8f, false, false))
      for (n in listOf(1, 2, turn.size)) {
        val live = EraseGesture(page, 8f, false, false)
        turn.chunked(n).forEach { live.extend(it) }
        assertEquals(once, live.result())
      }
    }
  }

  @Test fun thePenSampleNextToACutRetainsItsPaintedWidthAndOrientation() {
    val ink = line(Brush.FOUNTAIN).copy(points = InkPoints.Builder().apply {
      add(524f, 610f, 0, 1f, 0f, -1.57f)
      add(524f, 600f, 200, 1f, 0f, -.15f)
      add(590f, 600f, 1000, 1f, 0f, -.15f)
    }.build())
    val path = listOf(SheetPoint(540.0, 550.0), SheetPoint(540.0, 650.0))
    val cut = InkEdits.erase(NotePage(strokes = listOf(ink)), path, 8f, false, false)
    val part = roundTrip(cut.strokes).first()
    assertEquals(3, part.points.size)
    assertEquals(ink.tipRadius(1), part.tipRadius(1), .00001f)
    assertEquals(ink.points.orientation(1), part.points.orientation(1))
    assertEquals(cut, InkEdits.erase(cut, path, 8f, false, false))
  }

  @Test fun aSecondCutAtTheOtherEndUsesBothPaintedRadiiEvenAfterResizing() {
    val source = line(Brush.FOUNTAIN)
    val first = InkEdits.erase(NotePage(strokes = listOf(source)), turn, 8f, false, false).strokes.first()
    val resized = first.copy(width = 18f)
    assertEquals(first.tipRadius(1) * 1.5f, resized.tipRadius(1), .00001f)
    val page = NotePage(strokes = roundTrip(listOf(resized)))
    val path = listOf(SheetPoint(499.0, 565.0), SheetPoint(499.0, 630.0))
    val last = roundTrip(InkEdits.erase(page, path, 6f, false, false).strokes).last()
    assertEquals(resized.tipRadius(1), last.tipRadius(1), .00001f)
    assertEquals(resized.audio?.endMs, last.audio?.endMs)
    assertEquals(505f, last.points.x(0) - last.tipRadius(0), .0001f)
    assertEquals(1, last.storedAttributes.count { it.first == "ink.cutRadii" })
  }

  @Test fun attributesRemainReadableWhenUnknownFullOrIgnoredByTheNewBrush() {
    val raw = line(Brush.FOUNTAIN)
    val attrs = listOf("other" to "v3", "other" to "v4")
    for (extra in listOf(attrs, List(32) { "unknown" to it.toString() },
      listOf("ink.cutRadii" to "future"), listOf("ink.cutRadii" to "FOUNTAIN/2/0.8/NaN"))) {
      val ink = raw.copy(storedAttributes = extra)
      assertEquals(raw.tipRadius(0), ink.tipRadius(0), 0f)
      val result = InkEdits.erase(NotePage(strokes = listOf(ink)), turn, 8f, false, false)
      assertEquals(2, result.strokes.size)
      for (part in roundTrip(result.strokes)) {
        assertTrue(part.storedAttributes.size <= 32)
        assertEquals(extra, part.storedAttributes.take(extra.size))
        val other = part.copy(brush = Brush.PENCIL)
        assertEquals(other.copy(storedAttributes = emptyList()).tipRadius(1), other.tipRadius(1), 0f)
      }
    }
  }

  @Test fun groupingTheVerticalPassLeavesEvenTheEncodedRadiiAlone() {
    val ink = line(Brush.PENCIL).copy(points = InkPoints.Builder().apply {
      add(50f, 100f, 0, .05f, 0f, 0f)
      add(150f, 100f, 1000)
    }.build())
    val path = List(51) { SheetPoint(100.0, 100 + 110.0 * (it / 50.0 - .5)) }
    val page = NotePage(strokes = listOf(ink))
    val once = InkEdits.erase(page, path, 8f, false, false)
    for (n in listOf(1, 2, 7, 51)) {
      val live = EraseGesture(page, 8f, false, false)
      path.chunked(n).forEach { live.extend(it) }
      assertArrayEquals(InkBlocks.encode(once.strokes), InkBlocks.encode(live.result().strokes))
    }
  }

  @Test fun onlyAContactWithTheVisibleOriginalCanCutAPressureStroke() {
    val ink = line(Brush.BRUSH).copy(points = InkPoints.Builder().apply {
      add(60f, 135.9f, 0, 0f, 1.56f, 0f)
      add(112f, 155.9f, 1000, 1f, 0f, 0f)
    }.build())
    val page = NotePage(strokes = listOf(ink))
    val window = EraserWindow(0.0, 240.0, 0.0, 140.0)
    val path = listOf(SheetPoint(100.0, 100.0), SheetPoint(100.0, 139.0))
    for (whole in listOf(false, true)) {
      assertNotSame(page, Eraser(path, 8f, whole).erase(page, false, false))
      assertSame(page, Eraser(path, 8f, whole, window).erase(page, false, false))
    }
  }

  @Test fun twoTangentPassesCannotRoundToAnIslandAtAnExistingSample() {
    val ink = line(Brush.BRUSH).copy(width = 8f, points = InkPoints.Builder().apply {
      add(50f, 100f, 0, 0f)
      add(100f, 100f, 500, .49999997f)
      add(150f, 100f, 1000, 1f)
    }.build())
    val path = listOf(SheetPoint(88.0, 50.0), SheetPoint(88.0, 150.0),
      SheetPoint(112.0, 150.0), SheetPoint(112.0, 50.0))
    val page = NotePage(strokes = listOf(ink))
    val live = EraseGesture(page, 8f, false, false)
    path.forEach { live.extend(listOf(it)) }
    val parts = live.result().strokes
    assertEquals(2, parts.size)
    assertTrue(parts.all { abs(it.points.x(1) - it.points.x(0)) > 1f })
    assertEquals(parts, InkEdits.erase(page, path, 8f, false, false).strokes)
    val stationary = InkPoints.Builder().apply { add(100f, 100f, 0, .2f); add(100f, 100f, 0, .8f) }.build()
    assertFalse(stationary.collapsedBetweenCuts(.3, .7))
  }

  private fun longLine(brush: Brush) = line(brush).copy(
    points = InkPoints.Builder().apply {
      add(490f, 600f, 0, .05f, 0f, 0f)
      add(790f, 600f, 3000)
    }.build(), audio = AudioAnchor("part", 5000, 8000),
  )

  private fun cut(stroke: PenStroke, x: Double, whole: Boolean = false): List<PenStroke> {
    val page = NotePage(strokes = listOf(stroke))
    val path = listOf(SheetPoint(x, 550.0), SheetPoint(x, 650.0))
    val result = InkEdits.erase(page, path, 8f, false, whole)
    return if (result.strokes.isEmpty()) emptyList() else roundTrip(result.strokes)
  }

  private fun restyle(stroke: PenStroke, brush: Brush): PenStroke = checkNotNull(SelectionEdits.adjust(
    NotePage(strokes = listOf(stroke)), setOf(stroke.id), 1f, 0f, null, null, brush,
  )).strokes.single()

  @Test fun changingThePenBeforeASecondCutCannotRetainOrReviveItsOldCap() {
    val pencil = cut(longLine(Brush.PENCIL), 680.0).first()
    assertTrue(pencil.storedAttributes.isNotEmpty())
    for (brush in listOf(Brush.BRUSH, Brush.FOUNTAIN)) {
      val stroke = restyle(pencil, brush)
      val left = cut(stroke, 540.0).first()
      assertEquals(532f, left.points.x(1) + left.tipRadius(1), .0001f)
      assertEquals(listOf(left), cut(left, 540.0))
    }
    val right = cut(longLine(Brush.BRUSH), 540.0).last()
    val piece = cut(restyle(right, Brush.MONOLINE), 730.0).last()
    val brush = restyle(piece, Brush.BRUSH)
    assertEquals(6f, brush.tipRadius(0), .0001f)
    assertTrue(cut(brush, 731.0, whole = true).isEmpty())
  }

  @Test fun foreignExtensionsStayInOrderAndCannotRestoreAnObsoleteProfile() {
    val ink = longLine(Brush.BRUSH)
    for (attrs in listOf(List(32) { "attr" + it to "value" }, listOf("ink.cutRadii" to "future"))) {
      val left = cut(ink.copy(storedAttributes = attrs), 540.0).first()
      val ratio = (left.points.x(1) - 490f) / 300f
      assertEquals(ink.tipRadius(0) + ratio * (ink.tipRadius(1) - ink.tipRadius(0)), left.tipRadius(1), .0001f)
      assertEquals(ink.points.pressure(0), left.points.pressure(0))
      assertTrue(left.points.x(1) + left.tipRadius(1) <= 532.0001f)
      assertEquals(attrs, left.storedAttributes.take(attrs.size))
      assertEquals(listOf(left), cut(left, 540.0))
    }
    val wrongCount = ink.copy(points = InkPoints.Builder().apply {
      add(490f, 600f, 0, .05f)
      add(600f, 600f, 1100, .05f)
      add(790f, 600f, 3000, .05f)
    }.build(), storedAttributes = listOf("ink.cutRadii" to "BRUSH/2/1.1/1.1"))
    val left = cut(wrongCount, 540.0).first()
    assertEquals(1.464f, left.tipRadius(0), .00001f)
  }
}
