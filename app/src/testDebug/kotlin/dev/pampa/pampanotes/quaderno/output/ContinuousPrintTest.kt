package dev.pampa.pampanotes.quaderno.output

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class ContinuousPrintTest {
  private val asset = Asset("a".repeat(64), 100, "image/png")
  private val capacity = a4Capacity(1080f)
  private val lines = List(190) { PrintBand(18f + 37 * it, 55f + 37 * it) }

  private fun line(x: Float, y: Float, bottom: Float, width: Float = 3f) =
    PenStroke(brush = Brush.MONOLINE, width = width, points = InkPoints.Builder().apply {
      add(x, y, 0)
      add(x, bottom, 1)
    }.build())

  @Test fun aLeftOrRightMarginLineNeverShrinksTheLessonInFit() {
    for (x in listOf(100f, 980f)) {
      val source = NotePage(height = 7600f, strokes = listOf(line(x, 60f, 7460f)))
      val parts = printSlices(source, false, lines, oversizedPolicy = OversizedPolicy.FIT_PAGE)
      assertEquals(5, parts.size)
      assertEquals(printSlices(source, false, lines), parts)
      assertTrue(parts.none { it.fitToPage })
      assertTrue(parts.all { it.bottom - it.top <= capacity + .001f })
      assertTrue(parts.zipWithNext().all { (a, b) -> a.bottom == b.top })
      assertTrue(parts.dropLast(1).all { p -> lines.none { it.top < p.bottom && it.bottom > p.bottom } })
      assertTrue(parts.last().bottom > 7460f)
    }
  }

  @Test fun aLargeDrawingInTheBodyCanStillBeFitted() {
    val source = NotePage(height = 4150f, strokes = listOf(line(480f, 100f, 3600f)))
    val fitted = printSlices(source, false, oversizedPolicy = OversizedPolicy.FIT_PAGE)
    assertTrue(fitted.single().fitToPage)
    assertTrue(printSlices(source, false).size >= 3)
  }

  @Test fun onlyAutomaticTrailingPagesDisappearAndTheManualOnesRemain() {
    val source = NotePage(height = 2 * capacity + .6f, strokes = listOf(line(500f, 100f, 1460f)))
    for (policy in OversizedPolicy.entries) {
      val auto = printSlices(source, false, oversizedPolicy = policy)
      assertEquals(1, auto.size)
      assertTrue(auto.single().bottom > 1460f)
      val manual = printSlices(source, false, manualBreaks = listOf(1527f, 2400f), oversizedPolicy = policy)
      assertEquals(listOf(1527f, 2400f, source.height), manual.map { it.bottom })
      val tail = source.copy(strokes = source.strokes + line(300f, 2 * capacity - 4f, 2 * capacity - 3f))
      val kept = printSlices(tail, false, oversizedPolicy = policy)
      assertEquals(2, kept.size)
      assertTrue(kept.last().bottom >= 2 * capacity - 3f)
    }
    assertEquals(source.height, printSlices(source, true).single().bottom, 0f)
    assertEquals(2 * capacity + .6f, source.height, 0f)
  }

  @Test fun whenACleanCutIsImpossibleTheFirstSliceIsNotTheBlankMargin() {
    val page = NotePage(height = 3200f, strokes = listOf(
      line(150f, 30f, 1300f), line(160f, 30.01f, 1200f), line(180f, 1111f, 2310f),
    ))
    val parts = printSlices(page, false)
    assertTrue(parts.all { it.bottom - it.top > 1f })
    assertTrue(parts.first().bottom > 900f)
    assertTrue(parts.last().bottom > 2310f)
  }

  @Test fun fitNeverChangesScaleInTheMiddleOfAnOverlappingLine() {
    val image = PageImage(asset = asset, left = 700f, top = 905f, width = 340f, height = 1700f)
    val page = NotePage(height = 3000f, images = listOf(image))
    val body = lines.take(80)
    val slices = printSlices(page, false, body, oversizedPolicy = OversizedPolicy.FIT_PAGE)
    assertEquals(3, slices.size)
    val fitted = slices.single { it.fitToPage }
    assertTrue(fitted.top <= 905f && fitted.bottom >= 2605f)
    assertTrue(slices.dropLast(1).all { p -> body.none { it.top < p.bottom && it.bottom > p.bottom } })
  }

  @Test fun useTheRecordedTipInsteadOfPaddingAnOtherwiseFittingStrokePastA4() {
    val stroke = line(500f, 400f, 1900f, 12f).copy(brush = Brush.FOUNTAIN)
    val page = NotePage(height = 2500f, strokes = listOf(stroke))
    assertTrue(findOversizedElements("n", page, false).isEmpty())
    val slice = printSlices(page, false).single()
    assertTrue(slice.top < 400f && slice.bottom > 1900f)
  }

  @Test fun movingAManualCutPastCapacityDoesNotCreateATinyStrip() {
    val body = lines.take(120)
    val page = NotePage(height = 4500f)
    val auto = printSlices(page, false, body).dropLast(1).map { it.bottom }
    val moved = auto.toMutableList().apply { set(0, first() + capacity / 20) }
    val slices = printSlices(page, false, body, manualBreaks = moved)
    assertTrue(slices.toString(), slices.all { it.bottom - it.top > capacity * .1f })
    assertTrue(moved.all { y -> slices.any { abs(it.bottom - y) < .001f } })
  }

  @Test fun unusedSpaceAloneDoesNotCountTowardsThePdfPageCeiling() {
    val page = NotePage(height = 530 * capacity, strokes = listOf(line(300f, 90f, 1440f)))
    assertEquals(1, printSlices(page, false).size)
    val kept = printSlices(page, false, manualBreaks = listOf(1500f, 2700f))
    assertEquals(listOf(0f, 1500f, 2700f), kept.map { it.top })
    val full = page.copy(strokes = listOf(line(40f, 40f, page.height - 4f)))
    assertThrows(IllegalArgumentException::class.java) {
      printSlices(full, false, oversizedPolicy = OversizedPolicy.FIT_PAGE)
    }
  }

  @Test fun aRotatedPhotosAntialiasedCornerStaysWithThePhotograph() {
    val photo = PageImage(asset = asset, left = 640f, top = 1404f, width = 360f, height = 260f, rotation = -12f)
    val page = NotePage(height = 2600f, images = listOf(photo))
    val cut = printSlices(page, false, listOf(PrintBand(70f, 92f))).first().bottom
    val angle = Math.toRadians(12.0)
    val top = 1534.0 - 180 * kotlin.math.sin(angle) - 130 * kotlin.math.cos(angle)
    assertTrue(cut <= kotlin.math.floor(top))
    assertTrue(cut >= top - 1.0)
  }

  @Test fun aSlightlySlopingMarginLineKeepsBothPrintPoliciesAtNormalSize() {
    for (x in listOf(40f, 1040f)) for (dx in listOf(67f, 68f, 145f)) {
      val stroke = line(40f, 60f, 7420f).copy(points = InkPoints.Builder().apply {
        add(x, 60f, 0)
        add(if (x < 500) x + dx else x - dx, 7420f, 1000)
      }.build())
      val page = NotePage(height = 7900f, strokes = listOf(stroke))
      val split = printSlices(page, false, lines)
      val fit = printSlices(page, false, lines, oversizedPolicy = OversizedPolicy.FIT_PAGE)
      assertEquals(5, fit.size)
      assertEquals(split, fit)
      assertFalse(fit.any { it.fitToPage })
    }
  }

  @Test fun keepingOrRemovingAnAutomaticCutDoesNotAccumulateRoundingErrors() {
    for (width in listOf(595f, 720f, 1000f, 1080f, 1190f)) for (count in listOf(3, 5, 100, 300, 512)) {
      val height = a4Capacity(width) * count
      val page = NotePage(width = width, height = height, strokes = listOf(line(40f, 10f, height - 3f)))
      val parts = printSlices(page, false)
      assertEquals("height=$height", count, parts.size)
      val auto = parts.dropLast(1).map { it.bottom }
      for (retained in listOf(auto, auto.drop(1))) {
        val updated = printSlices(page, false, manualBreaks = retained)
        assertEquals(count, updated.size)
        assertEquals(height, updated.last().bottom, 0f)
        assertTrue(retained.all { cut -> updated.any { it.bottom == cut } })
      }
    }
  }

  @Test fun aBalancedCutCanMovePastItsMidpointToKeepAnEntirePhoto() {
    val photo = PageImage(asset = asset, left = 80f, top = 0f, width = 800f, height = 1200f)
    val page = NotePage(height = 1600f, images = listOf(photo), strokes = listOf(line(100f, 1540f, 1580f)))
    val auto = printSlices(page, false)
    assertEquals(2, auto.size)
    assertTrue(auto.first().bottom >= 1200f)
    val manual = capacity + manualStep(capacity)
    val moved = printSlices(page.copy(height = 2500f), false, manualBreaks = listOf(manual))
    assertTrue(moved.first().bottom >= 1200f)
    assertTrue(moved.any { it.bottom == manual })
  }

  @Test fun anImportedStrokeBeyondTheMarginDoesNotKeepEmptyPages() {
    fun printed(x: Float, endX: Float) = printSlices(NotePage(height = 4800f,
      strokes = listOf(line(40f, 50f, 95f), line(50f, 90f, 4450f, 8f).copy(
        points = InkPoints.Builder().apply { add(x, 90f, 0); add(endX, 4450f, 500) }.build(),
      ))), false)
    assertEquals(1, printed(-5f, -1600f).size)
    assertEquals(1, printed(20f, -1600f).size)
    assertEquals(1, printed(1060f, 2680f).size)
    // The part crossing the sheet must remain even when both samples are outside.
    val crossing = printed(-2000f, 1500f)
    assertTrue(crossing.last().bottom > 3900f)
    assertTrue(crossing.first().top < 95f)
  }

  @Test fun anEmptyContinuousNoteStillGetsOnePageAndItsExplicitBreaks() {
    val page = NotePage(height = 4500f)
    val plain = printSlices(page, false)
    assertEquals(1, plain.size)
    assertEquals(0f, plain.first().top, 0f)
    val first = listOf(730f)
    assertEquals(listOf(0f, 730f), printSlices(page, false, manualBreaks = first).map { it.top })
    val unprinted = listOf(PrintBand(2f, 30f, BandRole.SPACE))
    assertEquals(1, printSlices(page, false, unprinted).size)
    assertEquals(page.height, printSlices(page, true).single().bottom, 0f)
    // An entirely empty writing template can be printed as stationery.
    assertEquals(3, printSlices(page.copy(paper = Paper.GRID), false).size)
  }

  @Test fun aRotatedImageCanExtendBeyondThePaperWithoutAddingBlankPages() {
    // At 45 degrees only the upper tip reaches the paper. Its lowest visible
    // coordinate is below 810, while the full rectangle extends beyond 2490.
    val photo = PageImage(asset = asset, left = -800f, top = 60f, width = 120f, height = 2800f, rotation = 45f)
    val page = NotePage(height = 2800f, images = listOf(photo))
    val heading = listOf(PrintBand(64f, 98f))
    for (policy in OversizedPolicy.entries) {
      val result = printSlices(page, false, heading, oversizedPolicy = policy)
      assertEquals(1, result.size)
      assertFalse(result.single().fitToPage)
      assertTrue(result.single().bottom > 810f)
      assertTrue(findOversizedElements("lesson", page, false, heading).isEmpty())
    }
  }

  @Test fun aTapeWithAZeroAlphaSourceStillPaintsAnOpaqueCover() {
    val cover = line(400f, 1700f, 1840f).copy(brush = Brush.TAPE, color = 0x00ffca00)
    val page = NotePage(height = 2160f, strokes = listOf(line(40f, 100f, 400f), cover))
    assertEquals(2, printSlices(page, false).size)
    assertEquals(1, printSlices(page.copy(strokes = listOf(page.strokes.first(),
      cover.copy(brush = Brush.MONOLINE))), false).size)
  }

  @Test fun aLongCurveInEitherMarginFollowsTheWritingOverAllFivePages() {
    for (right in listOf(false, true)) for (samples in listOf(3, 300)) {
      val path = InkPoints.Builder().apply {
        repeat(samples) { i ->
          val t = i.toFloat() / (samples - 1)
          val x = 30f + 70f * t + 35f * kotlin.math.sin(Math.PI * t).toFloat()
          add(if (right) 1080f - x else x, 60f + 7360f * t, i)
        }
      }.build()
      val page = NotePage(height = 7900f, strokes = listOf(line(30f, 60f, 7420f).copy(points = path)))
      val parts = printSlices(page, false, lines, oversizedPolicy = OversizedPolicy.FIT_PAGE)
      assertEquals(5, parts.size)
      assertTrue(parts.none { it.fitToPage })
    }
  }

  @Test fun shiftingTheLastBreakUpDoesNotBalanceAgainstUnprintedWritingSpace() {
    for (n in listOf(2, 5, 511, 512)) {
      val page = NotePage(height = capacity * (n + .3f),
        strokes = listOf(line(40f, 60f, capacity * (n - .15f))))
      val auto = printSlices(page, false)
      assertEquals(n, auto.size)
      val cuts = auto.dropLast(1).map { it.bottom }.toMutableList()
      cuts[cuts.lastIndex] = cuts.last() - manualStep(capacity)
      val moved = printSlices(page, false, manualBreaks = cuts)
      assertEquals(n, moved.size)
      assertEquals(cuts.last(), moved.last().top, 0f)
      assertTrue(moved.last().bottom > capacity * (n - .15f))
    }
  }

  @Test fun addingACutOnTheOnlyVisiblePageDoesNotCountDiscardedEmptyPages() {
    val end = 512 * capacity
    val page = NotePage(height = end, strokes = listOf(line(50f, end - 180f, end - 80f)))
    val only = printSlices(page, false).single()
    val cut = (only.top + only.bottom) / 2f
    val edited = printSlices(page, false, manualBreaks = listOf(cut))
    assertEquals(2, edited.size)
    assertEquals(cut, edited.last().top, 0f)
    assertTrue(edited.last().bottom >= end - 80f)
  }

  @Test fun aFractionalLowerEdgeAlreadyInsideA4NeverExpelsTheWholePhoto() {
    val photo = PageImage(asset = asset, width = 800f, height = 1200f, top = 328.125f, left = 80f)
    val page = NotePage(height = 3500f, images = listOf(photo))
    val part = printSlices(page, false, listOf(PrintBand(64f, 98f))).single()
    assertTrue(part.bottom >= photo.top + photo.height)
  }
}
