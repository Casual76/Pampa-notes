package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class InkEditsTest {
  private val text = PageText("a", listOf(TextSpan(0, 1, TextStyle(bold = true))))
  private val photo = PageImage("photo", Asset("a".repeat(64), 100, "image/png"),
    2f, 3f, 5f, 4f, Crop(0.1f, 0.1f, 0.8f, 1f))
  private val page = NotePage(text = text, images = listOf(photo, photo.copy(id = "locked", locked = true)),
    pdf = PdfBackground(Asset("b".repeat(64), 80, "application/pdf"), 1))
  private val box = listOf(SheetPoint(0.0, 0.0), SheetPoint(10.0, 0.0),
    SheetPoint(10.0, 10.0), SheetPoint(0.0, 10.0))
  private val crossing = listOf(SheetPoint(50.0, -50.0), SheetPoint(50.0, 50.0))
  private val pen = PenStroke("ink", Brush.PENCIL, 42, 2f, InkPoints.Builder().apply {
    add(0f, 0f, 0, 0f, 0.2f, -1f)
    add(100f, 0f, 1000, 1f, 1.2f, 1f)
  }.build(), AudioAnchor("part", 8000, 9000))

  // Exact tangencies and the distance oracle below use a fixed one-unit radius.
  private val monoline = pen.copy(brush = Brush.MONOLINE)

  private fun stroke(id: String, vararg xy: Int) = PenStroke(id, width = 2f,
    points = InkPoints.Builder().apply {
      for (i in xy.indices step 2) add(xy[i].toFloat(), xy[i + 1].toFloat(), i * 10)
    }.build())

  private fun fixed(id: String, vararg xy: Int) = stroke(id, *xy).copy(brush = Brush.MONOLINE)

  @Test fun wholeStrokeUsesContinuousPathsAndTheBrushFilter() {
    val marker = pen.copy(id = "marker", brush = Brush.HIGHLIGHTER)
    val tape = pen.copy(id = "tape", brush = Brush.TAPE)
    val original = page.copy(strokes = listOf(pen, marker, tape))
    val result = InkEdits.erase(original, crossing, 9f, highlighterOnly = true, wholeStroke = true)
    assertEquals(page.copy(strokes = listOf(pen, tape)), result)
    assertSame(pen, result.strokes.first())
    assertEquals(page, InkEdits.erase(original, crossing, 9f, false, true))
    assertSame(original, InkEdits.erase(original, emptyList(), 9f, false, true))
    assertSame(result, InkEdits.erase(result, crossing, 9f, true, false))
  }

  @Test fun isolatedDotsStationarySamplesAndTangenciesCountAsContact() {
    val dot = fixed("dot", 53, 0)
    val still = fixed("still", 53, 1, 53, 1)
    val outside = fixed("outside", 54, 2)
    val original = page.copy(strokes = listOf(dot, still, outside))
    for (whole in listOf(false, true)) {
      assertEquals(listOf(outside), InkEdits.erase(original, crossing, 2f, false, whole).strokes)
    }
    val line = page.copy(strokes = listOf(monoline))
    val tangent = listOf(SheetPoint(50.0, 3.0))
    assertEquals(page, InkEdits.erase(line, tangent, 2f, false, true))
    assertSame(line, InkEdits.erase(line, tangent, 2f, false, false))
    assertSame(line, InkEdits.erase(line, listOf(SheetPoint(50.0, 3.01)), 2f, false, true))
  }

  @Test fun partialEraseInterpolatesSparseSamplesAndRebasesBothAudioAndPointTimes() {
    val marker = pen.copy(id = "marker", brush = Brush.HIGHLIGHTER)
    val original = page.copy(strokes = listOf(pen, marker))
    val result = InkEdits.erase(original, crossing, 9f, highlighterOnly = true, wholeStroke = false)
    assertSame(pen, result.strokes.first())
    assertEquals(3, result.strokes.size)
    val (_, left, right) = result.strokes
    assertNotEquals(left.id, right.id)
    assertEquals(marker.copy(points = InkPoints.Builder().apply {
      add(0f, 0f, 0, 0f, 0.2f, -1f)
      add(40f, 0f, 400, 0.4f, 0.6f, -0.2f)
    }.build(), audio = AudioAnchor("part", 8000, 8400)), left)
    assertEquals(marker.copy(id = right.id, points = InkPoints.Builder().apply {
      add(60f, 0f, 0, 0.6f, 0.8f, 0.2f)
      add(100f, 0f, 400, 1f, 1.2f, 1f)
    }.build(), audio = AudioAnchor("part", 8600, 9000)), right)
    assertEquals(page.copy(strokes = result.strokes), result)
    assertEquals(1000, original.strokes.last().points.timeMs(1))
    assertSame(result, InkEdits.erase(result, crossing, 9f, true, false))
    val part = RecordingPart("part", Asset("c".repeat(64), 45, "audio/mp4"), 9500)
    NotebookDocument(pages = listOf(result), recordings = listOf(Recording(parts = listOf(part)))).validate()
  }

  @Test fun erasingOverMultipleSamplesKeepsOriginalChannelsAndMissingSensors() {
    val points = InkPoints.Builder().apply {
      add(0f, 0f, 0)
      add(10f, 0f, 40, 0f, null, -2f)
      add(20f, 0f, 50, null, 0f)
      add(30f, 0f, 80, 0.75f)
      add(40f, 0f, 95)
    }.build()
    val original = page.copy(strokes = listOf(pen.copy(points = points, audio = AudioAnchor("part", 10, 100))))
    val path = listOf(SheetPoint(20.0, 0.0))
    val (left, right) = InkEdits.erase(original, path + path, 4f, false, false).strokes
    assertEquals(3, left.points.size)
    assertEquals(3, right.points.size)
    assertEquals(0f, left.points.pressure(1))
    assertNull(left.points.tilt(1))
    assertEquals(-2f, left.points.orientation(1))
    assertNull(right.points.pressure(0))
    assertNull(right.points.orientation(0))
    assertEquals(0.75f, right.points.pressure(1))
    assertEquals(15, right.points.timeMs(1))
    assertEquals(AudioAnchor("part", 75, 100), right.audio)
    assertEquals(points, original.strokes.single().points)
  }

  @Test fun disjointAndOverlappingCutsAreMergedInStrokeOrder() {
    val original = page.copy(strokes = listOf(monoline))
    val path = listOf(SheetPoint(75.0, -20.0), SheetPoint(75.0, 20.0), SheetPoint(25.0, 20.0),
      SheetPoint(25.0, 0.0), SheetPoint(20.0, 0.0))
    val pieces = InkEdits.erase(original, path + path.reversed(), 4f, false, false).strokes
    assertEquals(listOf(0f, 15f, 30f, 70f, 80f, 100f), pieces.flatMap { listOf(it.points.x(0), it.points.x(1)) })
    assertEquals(3, pieces.map { it.id }.distinct().size)
    assertEquals(AudioAnchor("part", 8300, 8700), pieces[1].audio)
    assertEquals(page, InkEdits.erase(original, listOf(SheetPoint(50.0, 0.0)), 50f, false, false))
  }

  @Test fun aSingleTapCanTrimTheStartAtAnExistingPoint() {
    val original = page.copy(strokes = listOf(fixed("x", 0, 0, 5, 0, 10, 0)))
    val result = InkEdits.erase(original, listOf(SheetPoint(0.0, 0.0)), 4f, false, false)
    assertEquals(fixed("x", 5, 0, 10, 0), result.strokes.single())
    assertSame(original, InkEdits.erase(original, listOf(SheetPoint(-20.0, 0.0)), 4f, false, false))
  }

  @Test fun diagonalSweepsDoNotDependOnSamplingDirectionOrPathDensity() {
    val original = page.copy(strokes = listOf(monoline))
    val path = (-100..100).map { SheetPoint(50.0 + it, it.toDouble()) }
    val sparse = InkEdits.erase(original, listOf(path.first(), path.last()), 4f, false, false)
    val dense = InkEdits.erase(original, path.reversed(), 4f, false, false)
    for (result in listOf(sparse, dense)) {
      val (left, right) = result.strokes
      assertEquals(2, result.strokes.size)
      assertEquals(42.92893f, left.points.x(1), 0.0001f)
      assertEquals(57.07107f, right.points.x(0), 0.0001f)
      assertEquals(429, right.points.timeMs(1))
      assertEquals(AudioAnchor("part", 8571, 9000), right.audio)
    }
    assertEquals(dense, InkEdits.erase(original, path.reversed(), 4f, false, false))
    assertSame(dense, InkEdits.erase(dense, path, 4f, false, false))
  }

  @Test fun erasedGapsFollowDistanceToTheGestureOnIrregularPaths() {
    val random = Random(107)
    // With no change of tilt the stored pressure and the painted radii both interpolate linearly.
    val varying = pen.copy(points = InkPoints.Builder().apply {
      add(0f, 0f, 0, 0f, .2f, -1f)
      add(100f, 0f, 1000, 1f, .2f, 1f)
    }.build())
    for (sample in listOf(monoline, varying)) {
      val firstRadius = sample.tipRadius(0).toDouble()
      val slope = (sample.tipRadius(1) - firstRadius) / 100
      val original = page.copy(strokes = listOf(sample))
      repeat(24) {
        val path = List(16) { SheetPoint(random.nextDouble(-5.0, 105.0), random.nextDouble(-40.0, 40.0)) }
        val edges = path.zipWithNext()
        val pieces = InkEdits.erase(original, path, 1f, false, false).strokes
        for (x in 0..100) {
          val distance = edges.minOf { (a, b) ->
            val dx = b.x - a.x
            val dy = b.y - a.y
            val t = (((x - a.x) * dx - a.y * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
            hypot(a.x + t * dx - x, a.y + t * dy)
          }
          val reach = 1.0 + firstRadius + slope * x
          if (abs(distance - reach) < 0.0001) continue
          val kept = pieces.any { x >= it.points.x(0) && x <= it.points.x(it.points.size - 1) }
          assertEquals("x=$x, distance=$distance", distance > reach, kept)
        }
      }
    }
  }

  @Test fun repeatedCutsKeepExistingIdsDistinctAndAudioInsideTheOriginalInterval() {
    val original = page.copy(strokes = listOf(pen.copy(audio = AudioAnchor("part", 20))))
    val first = InkEdits.erase(original, crossing, 9f, false, false)
    val second = InkEdits.erase(first, listOf(SheetPoint(14.0, 0.0)), 1f, false, false)
    assertEquals(3, second.strokes.map { it.id }.distinct().size)
    assertSame(first.strokes.last(), second.strokes.last())
    assertTrue(second.strokes.all { it.audio == AudioAnchor("part", 20) && it.points.timeMs(0) == 0 })
  }

  @Test fun nonZeroSampleClockStillUsesTheFirstSampleAsAudioOrigin() {
    val samples = InkPoints.Builder().apply {
      add(0f, 0f, 500)
      add(100f, 0f, 1500)
    }.build()
    val original = page.copy(strokes = listOf(pen.copy(points = samples)))
    val (left, right) = InkEdits.erase(original, crossing, 9f, false, false).strokes
    assertEquals(AudioAnchor("part", 8000, 8400), left.audio)
    assertEquals(AudioAnchor("part", 8600, 9000), right.audio)
    assertEquals(0, left.points.timeMs(0))
    assertEquals(400, right.points.timeMs(1))
  }

  @Test fun orientationUsesTheShortArcAndUnmeasuredChannelsStayAbsent() {
    val samples = InkPoints.Builder().apply {
      add(0f, 0f, 0, tilt = 0f, orientation = 3.1f)
      add(100f, 0f, 100, orientation = -3.1f)
    }.build()
    val original = page.copy(strokes = listOf(pen.copy(points = samples)))
    val (left, right) = InkEdits.erase(original, crossing, 9f, false, false).strokes
    assertTrue(left.points.orientation(1)!! > 3.1f)
    assertTrue(right.points.orientation(0)!! < -3.1f)
    assertNull(left.points.pressure(1))
    assertNull(right.points.tilt(0))
  }

  @Test fun rectangularSelectionSeparatesBrushesAndDoesNotIncludeLockedImages() {
    val dot = stroke("dot", 2, 4)
    val marker = stroke("marker", 1, 1, 8, 7).copy(brush = Brush.HIGHLIGHTER)
    val across = stroke("across", -4, 5, 20, 5)
    val tangent = stroke("tangent", 11, 5)
    val original = page.copy(strokes = listOf(dot, marker, across, tangent))
    assertEquals(setOf("dot"), InkEdits.select(original, box, true, false, false, false))
    assertEquals(setOf("marker"), InkEdits.select(original, box.reversed(), false, true, false, false))
    assertEquals(setOf("photo"), InkEdits.select(original, box, false, false, true, false))
    assertEquals(setOf("dot", "marker", "photo", "across", "tangent"),
      InkEdits.select(original, box + box.first(), true, true, true, true))
    assertTrue(InkEdits.select(original, box, false, false, false, true).isEmpty())
    assertTrue(InkEdits.select(original, listOf(box.first(), box.first(), box.last()), true, true, true, true).isEmpty())
  }

  @Test fun concaveLassoRejectsBridgesEvenWhenAllSamplesOrCornersAreInside() {
    val notch = listOf(SheetPoint(6.0, 10.0), SheetPoint(6.0, 3.0), SheetPoint(4.0, 3.0), SheetPoint(4.0, 10.0))
    val contour = box.take(3) + notch + box.last()
    val original = page.copy(strokes = listOf(stroke("bridge", 2, 6, 8, 6)),
      images = listOf(photo.copy(width = 6f, top = 5f)))
    assertTrue(InkEdits.select(original, contour, true, true, true, false).isEmpty())
    assertEquals(setOf("bridge", "photo"), InkEdits.select(original, contour, true, true, true, true))
  }

  @Test fun partialLassoDetectsEnclosingPhotosThinCrossingsAndRotation() {
    val inside = photo.copy(id = "inside", left = -10f, top = -10f, width = 40f, height = 40f)
    val stripe = photo.copy(id = "stripe", left = -20f, width = 50f, height = 1f)
    val away = photo.copy(id = "away", left = 7f, width = 12f, height = 1f, rotation = 90f)
    val toward = photo.copy(id = "toward", left = -2f, top = -4.5f, width = 12f, height = 1f, rotation = 90f)
    val original = page.copy(images = listOf(inside, stripe, away, toward))
    assertEquals(setOf("inside", "stripe", "toward"), InkEdits.select(original, box, false, false, true, true))
    assertTrue(InkEdits.select(original, box, true, true, true, false).isEmpty())
  }

  @Test fun moveIsAtomicForMixedSelectionsAndReusesUnchangedData() {
    val other = stroke("other", 2, 3)
    val original = page.copy(strokes = listOf(pen, other))
    val selected = setOf("ink", "photo", "locked", "stale")
    val moved = InkEdits.move(original, selected, 10f, -25f)
    assertEquals(original.copy(strokes = listOf(pen.copy(points = pen.points.translated(10f, -25f)), other),
      images = listOf(photo.copy(left = 12f, top = -22f), page.images.last())), moved)
    assertSame(text, moved.text)
    assertSame(other, moved.strokes.last())
    assertSame(page.images.last(), moved.images.last())
    assertSame(original, InkEdits.move(original, setOf("locked", "unknown"), 10f, 20f))
    assertSame(original, InkEdits.move(original, selected, 0f, 0f))
    assertSame(original, InkEdits.move(original, selected, 100_000f, 0f))
    assertSame(original, InkEdits.move(original, selected, 0f, Float.NaN))
  }
}
