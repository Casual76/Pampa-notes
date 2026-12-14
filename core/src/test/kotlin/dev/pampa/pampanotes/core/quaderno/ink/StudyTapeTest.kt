package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class StudyTapeTest {
  private fun tape(id: String, vararg xy: Int) = PenStroke(id, Brush.TAPE, width = 4f,
    points = InkPoints.Builder(xy.size / 2).apply {
      for (i in xy.indices step 2) add(xy[i].toFloat(), xy[i + 1].toFloat(), 500 + i * 500)
    }.build())

  private val strip = tape("strip", 0, 0, 100, 0)
  private val pen = strip.copy(id = "pen", brush = Brush.PENCIL)
  private val marker = strip.copy(id = "marker", brush = Brush.HIGHLIGHTER)
  private val photo = PageImage("photo", Asset("a".repeat(64), 100, "image/png"), 5f, 0f, 5f, 4f)
  private val page = NotePage("page", text = PageText("Q\nA", figures = listOf(TextFigure(1, 10, photo.id))),
    strokes = listOf(pen, strip, marker), images = listOf(photo),
    pdf = PdfBackground(Asset("b".repeat(64), 80, "application/pdf"), 1))
  private val tap = listOf(SheetPoint(50.0, 0.0))
  private val sweep = listOf(SheetPoint(50.0, -30.0), SheetPoint(50.0, 30.0))

  @Test fun directHitsTakePriorityThenTheLastTapeWinsEvenWhenTransparent() {
    val top = strip.copy(id = "top", color = 0)
    val near = tape("near", 0, 5, 100, 5)
    val strokes = listOf(strip, top, near, pen, marker)
    assertEquals("top", StudyTape.hit(strokes, tap.single(), tolerance = 4.0))
    assertEquals("near", StudyTape.hit(strokes, SheetPoint(50.0, 2.25), 1.0))
    assertNull(StudyTape.hit(strokes, SheetPoint(50.0, 2.25)))
    assertNull(StudyTape.hit(listOf(pen, marker), tap.single(), 10.0))
    assertNull(StudyTape.hit(emptyList(), tap.single()))
    for (invalid in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
      assertNull(StudyTape.hit(strokes, tap.single(), invalid))
    }
  }

  @Test fun squareDotsAndLineEndsUseEuclideanToleranceAtTheCorners() {
    for (stroke in listOf(tape("dot", 0, 0), tape("still", 0, 0, 0, 0, 0, 0), strip)) {
      val strokes = listOf(stroke)
      assertEquals(stroke.id, StudyTape.hit(strokes, SheetPoint(-2.0, 2.0)))
      assertNull(StudyTape.hit(strokes, SheetPoint(-2.01, 0.0)))
      assertNull(StudyTape.hit(strokes, SheetPoint(-5.0, 6.0), 4.99))
      assertEquals(stroke.id, StudyTape.hit(strokes, SheetPoint(-5.0, 6.0), 5.0))
    }
    assertEquals("strip", StudyTape.hit(listOf(strip), SheetPoint(102.0, -2.0)))
  }

  @Test fun diagonalStripsSweepAnUprightNonRotatingSquare() {
    val diagonal = listOf(tape("d", 0, 0, 0, 0, 10, 10, 10, 10))
    // Upright square [-2, 2]^2 swept along (0, 0) -> (10, 10): corners stay upright at (-2, -2) and (12, 12).
    assertEquals("d", StudyTape.hit(diagonal, SheetPoint(-2.0, -2.0)))
    assertEquals("d", StudyTape.hit(diagonal, SheetPoint(12.0, 12.0)))
    assertEquals("d", StudyTape.hit(diagonal, SheetPoint(3.0, 7.0)))
    assertEquals("d", StudyTape.hit(diagonal, SheetPoint(7.0, 3.0)))
    // The old rotated 45° diamond tips (-2.8, 0) and (10, 12.8) are outside the upright square.
    assertNull(StudyTape.hit(diagonal, SheetPoint(-2.8, 0.0)))
    assertNull(StudyTape.hit(diagonal, SheetPoint(10.0, 12.8)))
    // Outside the lower-left diagonal edge by 0.0707 (at (3.0, 7.1), distance to x - y = -4 is 0.1/sqrt(2) ≈ 0.0707).
    assertNull(StudyTape.hit(diagonal, SheetPoint(3.0, 7.1)))
    assertNull(StudyTape.hit(diagonal, SheetPoint(3.0, 7.1), 0.05))
    assertEquals("d", StudyTape.hit(diagonal, SheetPoint(3.0, 7.1), 0.08))
  }

  @Test fun aDiagonalCornerOnTheBoundaryStillCountsAsADirectHit() {
    val corner = SheetPoint(52.0, 52.0)
    val strokes = listOf(tape("under", 53, 52), tape("over", 0, 0, 50, 50))
    assertEquals("over", StudyTape.hit(strokes, corner, 1.0))
    assertEquals("under", StudyTape.hit(strokes, corner.copy(x = corner.x + 0.0001), 1.0))
  }

  @Test fun bendsKeepTheExactUprightSquareWithoutRoundingOrRotating() {
    val corner = listOf(tape("elbow", 0, 0, 10, 0, 10, 0, 10, 10))
    assertEquals("elbow", StudyTape.hit(corner, SheetPoint(11.4, -1.4)))
    assertEquals("elbow", StudyTape.hit(corner, SheetPoint(11.8, -1.8)))
    assertNull(StudyTape.hit(corner, SheetPoint(12.01, -1.8)))
    assertEquals("elbow", StudyTape.hit(corner, SheetPoint(12.01, -1.8), 0.02))
    assertEquals("elbow", StudyTape.hit(corner, SheetPoint(12.0, 12.0)))
  }

  @Test fun clearAndWholeStrokeEraserShareFiltersAndPreserveTheRestOfThePage() {
    fun check(highlighter: Boolean, tape: Boolean, kept: List<PenStroke>) {
      val cleared = StudyTape.clear(page, highlighterOnly = highlighter, tapeOnly = tape)
      assertEquals(page.copy(strokes = kept), cleared)
      assertSame(page.images, cleared.images)
      assertSame(page.text, cleared.text)
      assertSame(cleared, StudyTape.clear(cleared, highlighter, tape))
      for (path in listOf(tap, sweep)) {
        assertEquals(cleared, InkEdits.erase(page, path, 0f, highlighter, wholeStroke = true, tapeOnly = tape))
      }
    }
    check(false, false, emptyList())
    check(true, false, listOf(pen, strip))
    check(false, true, listOf(pen, marker))
    check(true, true, listOf(pen))
  }

  @Test fun singleSampleTapeCanBeErasedByATapOrSweepInEitherMode() {
    val dot = tape("dot", 50, 0)
    val far = tape("far", 60, 0)
    val original = page.copy(strokes = listOf(pen, dot, far, marker))
    for (path in listOf(tap, sweep)) for (whole in listOf(true, false)) {
      val result = InkEdits.erase(original, path, 1f, false, whole, tapeOnly = true)
      assertEquals(listOf(pen, far, marker), result.strokes)
      assertSame(result, InkEdits.erase(result, path, 1f, false, whole, tapeOnly = true))
    }
  }

  @Test fun partialCutsPreserveBrushIdentityAndRebaseSampleAndAudioTimes() {
    val timed = strip.copy(audio = AudioAnchor("part", 8000, 9000))
    val original = page.copy(strokes = listOf(pen, timed, marker))
    for (path in listOf(tap, sweep)) {
      val result = InkEdits.erase(original, path, 8f, false, false, tapeOnly = true)
      val (first, left, right, last) = result.strokes
      assertSame(pen, first)
      assertSame(marker, last)
      assertEquals(timed.id, left.id)
      assertEquals(mapOf(right.id to timed.id), (result.strokes as ErasedStrokes).parents)
      assertEquals(4, result.strokes.map { it.id }.distinct().size)
      assertEquals(40f, left.points.x(1), 0f)
      assertEquals(60f, right.points.x(0), 0f)
      assertEquals(AudioAnchor("part", 8000, 8400), left.audio)
      assertEquals(AudioAnchor("part", 8600, 9000), right.audio)
      for (piece in listOf(left, right)) {
        assertEquals(Brush.TAPE, piece.brush)
        assertEquals(0, piece.points.timeMs(0))
        assertEquals(400, piece.points.timeMs(1))
      }
      assertNull(StudyTape.hit(result.strokes, tap.single()))
      assertSame(result, InkEdits.erase(result, path, 8f, false, false, tapeOnly = true))
      val both = InkEdits.erase(original, path, 8f, true, false, tapeOnly = true)
      assertEquals(listOf(pen, left, right), both.strokes.take(3))
      assertEquals(listOf(Brush.HIGHLIGHTER, Brush.HIGHLIGHTER), both.strokes.drop(3).map { it.brush })
    }
  }

  @Test fun lassoFiltersTapeIndependentlyAndOldCallsFollowThePenSetting() {
    val box = listOf(SheetPoint(-5.0, -5.0), SheetPoint(105.0, -5.0),
      SheetPoint(105.0, 5.0), SheetPoint(-5.0, 5.0))
    assertEquals(setOf("pen", "strip"), InkEdits.select(page, box, true, false, false, false))
    assertEquals(setOf("marker"), InkEdits.select(page, box, false, true, false, false))
    assertEquals(setOf("strip"), InkEdits.select(page, box, false, false, false, false, tapes = true))
    assertEquals(setOf("pen", "marker", "photo"), InkEdits.select(page, box, true, true, true, false, tapes = false))
    val crossing = box.map { SheetPoint(it.x + 50, it.y) }
    assertTrue(InkEdits.select(page, crossing, false, false, false, false, tapes = true).isEmpty())
    assertEquals(setOf("strip"), InkEdits.select(page, crossing, false, false, false, true, tapes = true))
  }

  @Test fun mixedPageWithTenThousandStrokesFindsEvenTheBottomTape() {
    val mixed = page.copy(strokes = List(10_000) { i ->
      val brush = when (i % 4) {
        0 -> Brush.TAPE
        1 -> Brush.HIGHLIGHTER
        else -> Brush.MONOLINE
      }
      PenStroke("s$i", brush, width = 4f, points = InkPoints.Builder(16).apply {
        repeat(16) { add(it * 10f, i * 10f, it) }
      }.build())
    })
    assertEquals("s0", StudyTape.hit(mixed.strokes, tap.single(), 1.0))
    assertNull(StudyTape.hit(mixed.strokes, SheetPoint(50.0, 10.0), 1.0))
    val result = InkEdits.erase(mixed, sweep, 1f, false, true, tapeOnly = true)
    assertEquals(9999, result.strokes.size)
    assertSame(mixed.strokes[1], result.strokes.first())
    assertEquals(7500, StudyTape.clear(mixed, false, true).strokes.size)
  }

  @Test fun anOverlappingTapeCanBeSkippedWithoutChangingTheStack() {
    val strips = listOf(tape("base", 10, 10, 40, 10), tape("top", 38, 10, 64, 10))
    val where = SheetPoint(39.0, 10.0)
    assertEquals("top", StudyTape.hit(strips, where))
    assertEquals("base", StudyTape.hit(strips, where, skip = setOf("top")))
    assertNull(StudyTape.hit(strips, where, skip = setOf("top", "base")))
  }

  @Test fun theSquareCornersOfATapeDotRespondToEraserAndLassoAtExactlyTheirPaintedExtent() {
    val dot = tape("dot", 200, 200).copy(width = 144f)
    val source = NotePage(strokes = listOf(dot))
    val target = SheetPoint(270.0, 270.0)
    assertEquals("dot", StudyTape.hit(source.strokes, target))
    for (whole in listOf(true, false)) {
      val cleared = InkEdits.erase(source, listOf(target), 16f, false, whole, true)
      assertTrue(cleared.strokes.isEmpty())
      val missed = InkEdits.erase(source, listOf(SheetPoint(285.0, 285.0)), 16f, false, whole, true)
      assertSame(source, missed)
    }
    fun select(min: Double, max: Double, partial: Boolean) = InkEdits.select(source, listOf(
      SheetPoint(min, min), SheetPoint(max, min), SheetPoint(max, max), SheetPoint(min, max)),
      false, false, false, partial, true)
    assertEquals(setOf("dot"), select(268.0, 271.0, true))
    assertTrue(select(274.0, 285.0, true).isEmpty())
    val clipped = listOf(SheetPoint(100.0, 100.0), SheetPoint(300.0, 100.0),
      SheetPoint(300.0, 223.0), SheetPoint(223.0, 300.0), SheetPoint(100.0, 300.0))
    assertTrue(InkEdits.select(source, clipped, false, false, false, false, true).isEmpty())
  }

  @Test fun aDiagonalUprightSquareCanBeErasedAndSelectedAtItsCornersAndFlanks() {
    for (reverse in listOf(true, false)) {
      val coords = if (reverse) intArrayOf(200, 200, 100, 100) else intArrayOf(100, 100, 200, 200)
      val strip = tape("strip", *coords).copy(width = 80f)
      val source = NotePage(strokes = listOf(strip))
      // Upright top-left corner at (60, 60): touching (61, 61) hits and trims cleanly.
      val corner = SheetPoint(61.0, 61.0)
      val hit = InkEdits.erase(source, listOf(corner), 1f, false, true, true)
      assertTrue(hit.strokes.isEmpty())
      val trim = InkEdits.erase(source, listOf(corner), 1f, false, false, true)
      assertEquals(1, trim.strokes.size)
      assertNull(StudyTape.hit(trim.strokes, corner))
      assertEquals(strip.id, StudyTape.hit(trim.strokes, SheetPoint(192.0, 192.0)))
      // Diagonal flank at (185, 115) is >40 from (150, 150) radially, yet inside the upright square [110..190]^2.
      val flank = SheetPoint(185.0, 115.0)
      assertEquals(strip.id, StudyTape.hit(source.strokes, flank))
      assertTrue(InkEdits.erase(source, listOf(flank), 1f, false, true, true).strokes.isEmpty())
      val split = InkEdits.erase(source, listOf(flank), 1f, false, false, true)
      assertEquals(2, split.strokes.size)
      assertNull(StudyTape.hit(split.strokes, flank))
      // The old rotated diamond tip at (50, 100) is strictly outside the upright square [60..240]^2.
      assertSame(source, InkEdits.erase(source, listOf(SheetPoint(50.0, 100.0)), 1f, false, true, true))
      val cornerBox = listOf(SheetPoint(58.0, 58.0), SheetPoint(63.0, 58.0),
        SheetPoint(63.0, 63.0), SheetPoint(58.0, 63.0))
      assertEquals(setOf(strip.id), InkEdits.select(source, cornerBox, false, false, false, true, true))
      val flankBox = listOf(SheetPoint(183.0, 113.0), SheetPoint(187.0, 113.0),
        SheetPoint(187.0, 117.0), SheetPoint(183.0, 117.0))
      assertEquals(setOf(strip.id), InkEdits.select(source, flankBox, false, false, false, true, true))
      val rotatedTipBox = listOf(SheetPoint(47.0, 98.0), SheetPoint(55.0, 98.0),
        SheetPoint(55.0, 103.0), SheetPoint(47.0, 103.0))
      assertTrue(InkEdits.select(source, rotatedTipBox, false, false, false, true, true).isEmpty())

      // Highlighters share the exact same upright-square erase and lasso footprint.
      val marker = strip.copy(id = "marker", brush = Brush.HIGHLIGHTER)
      val markerPage = NotePage(strokes = listOf(marker))
      assertTrue(InkEdits.erase(markerPage, listOf(flank), 1f, true, true, false).strokes.isEmpty())
      assertEquals(setOf("marker"), InkEdits.select(markerPage, flankBox, false, true, false, true, false))
      assertTrue(InkEdits.select(markerPage, rotatedTipBox, false, true, false, true, false).isEmpty())
    }
  }

  @Test fun nonFiniteOrNonPositiveWidthNeverProducesAFalseHitOrSelection() {
    val box = listOf(SheetPoint(-10.0, -10.0), SheetPoint(20.0, -10.0),
      SheetPoint(20.0, 20.0), SheetPoint(-10.0, 20.0))
    for (badWidth in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -10f, 0f)) {
      val badTape = tape("bad", 0, 0, 10, 10).copy(width = badWidth)
      assertNull("badWidth=$badWidth", StudyTape.hit(listOf(badTape), SheetPoint(0.0, 0.0), 5.0))
      assertTrue("badWidth=$badWidth",
        InkEdits.select(NotePage(strokes = listOf(badTape)), box, true, true, true, true, true).isEmpty())
    }
  }
}
