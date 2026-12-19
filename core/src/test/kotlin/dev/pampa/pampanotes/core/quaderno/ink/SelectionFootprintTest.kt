package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class SelectionFootprintTest {
  private val ids = setOf("ink")
  private fun page(brush: Brush) = NotePage(strokes = listOf(PenStroke(id = "ink", brush = brush, width = 20f,
    points = InkPoints.Builder().apply {
      add(1056f, 200f, 0, 1f, 1.3f, 1.5f)
      add(1056f, 500f, 50, 1f, 1.3f, 1.5f)
    }.build())))

  private fun onPaper(page: NotePage) {
    val ink = page.strokes.single()
    for (i in 0 until ink.points.size) {
      val r = ink.tipRadius(i)
      assertTrue("right edge of " + ink.brush, ink.points.x(i) + r <= page.width + .001f)
      assertTrue(ink.points.x(i) >= r - .001f)
      assertTrue(ink.points.y(i) + r <= page.height + .001f)
      assertTrue(ink.points.y(i) >= r - .001f)
    }
  }

  @Test fun changingScaleWidthOrBrushKeepsPressureAndTiltInsideThePage() {
    val page = page(Brush.PENCIL)
    onPaper(page)
    onPaper(checkNotNull(SelectionEdits.adjust(page, ids, 1f, 90f, null)))
    onPaper(checkNotNull(SelectionEdits.adjust(page, ids, 1f, 0f, null, 24f)))
    onPaper(checkNotNull(SelectionEdits.adjust(page, ids, 2f, 0f, null)))
    onPaper(checkNotNull(SelectionEdits.adjust(page(Brush.MONOLINE), ids, 1f, 0f, null, 28f, Brush.BRUSH)))
  }

  @Test fun theRotationHandlePreviewsTheSamePressureCorrectionItCommits() {
    for (tip in listOf(Brush.PENCIL, Brush.BRUSH, Brush.FOUNTAIN)) {
      val original = page(tip)
      val frame = checkNotNull(SelectionEdits.rotationFrame(original, ids))
      for (angle in listOf(-90f, 30f, 45f, 90f, 179f)) {
        val shift = checkNotNull(frame.offset(angle, 1056.0, 350.0, original.width, original.height))
        val before = checkNotNull(SelectionEdits.transformAround(original, ids, 1f, angle, 1056.0, 350.0))
        val moved = checkNotNull(SelectionEdits.rotateAround(original, ids, angle, 1056.0, 350.0))
        onPaper(moved)
        for (i in 0..1) {
          val raw = before.strokes.single().points
          val result = moved.strokes.single().points
          assertEquals(raw.x(i) + shift[0], result.x(i), .001f)
          assertEquals(raw.y(i) + shift[1], result.y(i), .001f)
        }
      }
    }
  }

  @Test fun anInteriorPointCanPreventAFartherStrokeFromFittingAfterRotation() {
    val ink = PenStroke(id = "ink", brush = Brush.FOUNTAIN, width = 8f, points = InkPoints.Builder().apply {
      add(250f, 60f, 0)
      add(250f, 760f, 1)
    }.build())
    val original = NotePage(width = 600f, height = 900f, strokes = listOf(ink))
    val frame = checkNotNull(SelectionEdits.rotationFrame(original, ids))
    // After rotation one end is within the paper and the other is well beyond it.
    assertNull(frame.offset(90f, 250.0, 60.0, original.width, original.height))
    assertNull(SelectionEdits.rotateAround(original, ids, 90f, 250.0, 60.0))
  }

  @Test fun measuringASelectionSeesJustThePublishedPrefixAndItsPrediction() {
    val raw = InkPoints.Builder(16)
    raw.add(110f, 120f, 0)
    raw.add(100f, 130f, 1)
    val part = raw.snapshot()
    val predicted = part.withTail(InkPoints.Builder().apply { add(115f, 150f, 2) }.build())
    raw.add(2000f, 1400f, 4)
    val ink = PenStroke(id = "ink", brush = Brush.MONOLINE, width = 4f, points = part)
    fun frame(points: InkPoints) = SelectionEdits.frame(NotePage(strokes = listOf(ink.copy(points = points))), ids)
    assertEquals(SelectionEdits.Frame(98f, 118f, 112f, 132f), frame(part))
    assertEquals(SelectionEdits.Frame(98f, 118f, 117f, 152f), frame(predicted))
  }

  @Test fun equalSamplesDoNotHideAChangeInPressureOrNibAngle() {
    for (brush in listOf(Brush.PENCIL, Brush.BRUSH, Brush.FOUNTAIN)) {
      val points = InkPoints.Builder().apply {
        repeat(13) {
          add(200f + it * 10, 290f, it, if (it == 7) 1f else .2f,
            if (it == 7) 1.4f else .15f, if (it == 7) 1.57f else 0f)
        }
      }.build()
      val stroke = PenStroke(id = "ink", brush = brush, width = 20f, points = points)
      val frame = checkNotNull(SelectionEdits.frame(NotePage(strokes = listOf(stroke)), ids))
      assertEquals(290f + stroke.tipRadius(7), frame.bottom, .001f)
      assertEquals(290f - stroke.tipRadius(7), frame.top, .001f)
    }
  }

  @Test fun fullWidthPencilCanTurnBackEvenWhenTheOtherAxisIsFarDownThePage() {
    for (y in listOf(740.2f, 760f, 2000f, 8000f, 32000f, 64000f, 300000f, 4000000f, 9900000f)) {
      for (w in 1..30) for (tilt in listOf(.6f, 1f, 1.3f)) {
        verifyReturn(y, w.toFloat(), tilt)
      }
    }
  }

  private fun verifyReturn(y: Float, width: Float, tilt: Float) {
    val model = PenStroke(id = "ink", brush = Brush.PENCIL, width = width,
      points = InkPoints.Builder().apply { add(10f, 10f, 0, 1f, tilt) }.build())
    val radius = model.tipRadius(0)
    val line = model.copy(points = InkPoints.Builder().apply {
      add(radius, y, 0, 1f, tilt)
      add(1080f - radius, y, 100, 1f, tilt)
    }.build())
    val first = NotePage(height = if (y < 1000f) 1528f else maxOf(y + 1000f, 80000f), strokes = listOf(line))
    val standing = checkNotNull(SelectionEdits.rotateAround(first, ids, 90f, 540.0, y.toDouble()))
    assertNotNull(SelectionEdits.adjust(standing, ids, 1f, 90f, null))
    val centre = checkNotNull(SelectionEdits.frame(standing, ids))
    val cx = (centre.left + centre.right) * .5
    val cy = (centre.top + centre.bottom) * .5
    for (angle in listOf(90f, -90f)) {
      val frame = checkNotNull(SelectionEdits.rotationFrame(standing, ids))
      assertNotNull("preview y=$y", frame.offset(angle, cx, cy, standing.width, standing.height))
      val final = SelectionEdits.rotateAround(standing, ids, angle, cx, cy)
      assertNotNull("commit y=$y", final)
      val fitted = checkNotNull(SelectionEdits.frame(checkNotNull(final), ids))
      // At y=300000 two consecutive representable coordinates are
      // 0.03125 apart. Returning must stay inside and within one such step.
      val step = maxOf(.001f, Math.ulp(y))
      assertTrue(fitted.left >= 0f && fitted.right <= first.width)
      assertEquals(0f, fitted.left, step)
      assertEquals(first.width, fitted.right, step)
    }
  }

  @Test fun anActuallyOversizedSelectionStillCannotTurnEvenOnAVeryTallPage() {
    val ink = PenStroke(id = "ink", brush = Brush.MONOLINE, width = 8f, points = InkPoints.Builder().apply {
      add(540f, 64000f, 0)
      add(540f, 65072.125f, 20)
    }.build())
    val page = NotePage(height = 80000f, strokes = listOf(ink))
    val frame = checkNotNull(SelectionEdits.rotationFrame(page, ids))
    assertNull(frame.offset(90f, 540.0, 64536.0, page.width, page.height))
    assertNull(SelectionEdits.rotateAround(page, ids, 90f, 540.0, 64536.0))
  }

  @Test fun evenOneExtraRepresentableStepStillStopsTheTurnOnVeryTallPaper() {
    for (y in listOf(4000000f, 9900000f)) {
      val ink = PenStroke(id = "ink", brush = Brush.MONOLINE, width = 8f, points = InkPoints.Builder().apply {
        add(540f, y, 0)
        add(540f, y + 1072f + Math.ulp(y), 20)
      }.build())
      val page = NotePage(height = y + 2000f, strokes = listOf(ink))
      val frame = checkNotNull(SelectionEdits.rotationFrame(page, ids))
      assertNull(frame.offset(90f, 540.0, y + 536.0, page.width, page.height))
      assertNull(SelectionEdits.rotateAround(page, ids, 90f, 540.0, y + 536.0))
    }
  }

  @Test fun straightRunsOnlyShareARadiusWhenTheNeighboursAndThePenAgree() {
    val cx = 150.0
    val cy = 264.0
    for (boundary in listOf(-1, 0, 126, 127, 128, 129, 255, 256)) {
      for (reverse in listOf(false, true)) {
        val ink = PenStroke(id = "ink", brush = Brush.FOUNTAIN, width = 20f, points = InkPoints.Builder().apply {
          repeat(257) { i ->
            val x = if (reverse) 275f - i else 25f + i
            add(x, 412f, i, if (i == boundary) 1f else .55f, 1.3f, if (i == boundary) 0f else 1.2f)
          }
        }.build())
        val page = NotePage(strokes = listOf(ink))
        val frame = checkNotNull(SelectionEdits.rotationFrame(page, ids))
        val shift = checkNotNull(frame.offset(90f, cx, cy, page.width, page.height))
        val raw = checkNotNull(SelectionEdits.transformAround(page, ids, 1f, 90f, cx, cy)).strokes.single()
        val left = (0 until raw.points.size).minOf { i ->
          raw.points.x(i) - maxOf(raw.tipRadius(i), raw.width * .5f)
        }
        assertTrue(left < 0f)
        assertEquals(-left, shift[0], .0001f)
        val result = checkNotNull(SelectionEdits.rotateAround(page, ids, 90f, cx, cy))
        onPaper(result)
      }
    }
  }
  @Test fun addingAStationaryPointCannotBlockAQuarterTurnAtThePreviewLimit() {
    for (extra in 0..1) {
      val lines = List(200) { n -> PenStroke(id = "line-$n", brush = Brush.PENCIL, width = 20f,
        points = InkPoints.Builder().apply {
          repeat(100 + if (n == 100) extra else 0) { i ->
            add(440f + 2 * minOf(99, i), 239f + 1050f * n / 199f, i * 4, .5f, 0f)
          }
        }.build())
      }
      val page = NotePage(strokes = lines)
      val all = lines.mapTo(hashSetOf()) { it.id }
      val frame = checkNotNull(SelectionEdits.rotationFrame(page, all))
      assertNotNull(SelectionEdits.rotateAround(page, all, 90f, 539.0, 764.0))
      assertNotNull(frame.offset(90f, 539.0, 764.0, page.width, page.height))
    }
  }

  @Test fun stretchingOnOneAxisMakesRoomForTheWiderTipOnTheOtherAxis() {
    val ink = PenStroke(id = "ink", brush = Brush.PENCIL, width = 20f, points = InkPoints.Builder().apply {
      add(200f, 24f, 0, 1f, 1.3f)
      add(400f, 300f, 50, 1f, 1.3f)
    }.build())
    val page = NotePage(strokes = listOf(ink))
    onPaper(page)
    val stretched = checkNotNull(SelectionEdits.stretch(page, ids, 2f, 1f, 176.66, 162.0))
    onPaper(stretched)
    assertEquals(28.28427f, stretched.strokes.single().width, .001f)
  }
}
