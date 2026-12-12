package dev.pampa.pampanotes.quaderno.migration

import androidx.compose.ui.graphics.Color
import dev.antigravity.fluidengine.ink.FluidInkPoints
import dev.antigravity.fluidengine.ink.FluidInkPointsBuilder
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.antigravity.fluidengine.ink.FluidInkTool
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyInkPagesTest {
  private val a4 = NotePage(width = 595f, height = 842f)
  private val pdf = Asset("a".repeat(64), 100, "application/pdf")
  private val photo = PageImage(asset = Asset("b".repeat(64), 200, "image/png"),
    left = 0f, top = 0f, width = 2048f, height = 1024f, locked = true)

  private fun page(index: Int, width: Float, height: Float) =
    NotePage(width = width, height = height, pdf = PdfBackground(pdf, index))

  private fun stroke(vararg xy: Float) =
    FluidInkStroke(73L, FluidInkTool.Pen, Color(0x9356ab12), 2f, FluidInkPoints.of(*xy))

  @Test fun sketchUsesSheetUnitsAndRetainsSamplesIncludingZeroAndRoundedTimes() {
    val points = FluidInkPointsBuilder().apply {
      add(14.25f, 20f, 3.49f, 0f, 0f, 0f)
      add(180f, 240f, 3.5f, 0.75f, 0.91f, 5.1f)
      add(590f, 837f, 4.1f, 1f, (Math.PI / 2).toFloat(), (Math.PI * 2).toFloat())
    }.build()
    val source = stroke().copy(points = points, size = 3.25f)
    val result = checkNotNull(legacyInkPages(listOf(a4), listOf(source))).single()
    val ink = result.strokes.single()
    assertEquals(a4, result.copy(strokes = emptyList()))
    assertTrue(a4.strokes.isEmpty())
    assertEquals(3.25f, ink.width)
    assertEquals(0x9356ab12.toInt(), ink.color)
    assertEquals(3, ink.points.size)
    assertEquals(listOf(3, 4, 4), List(3) { ink.points.timeMs(it) })
    repeat(points.size) { i ->
      assertEquals(points.x(i), ink.points.x(i))
      assertEquals(points.y(i), ink.points.y(i))
      assertEquals(points.pressure(i), ink.points.pressure(i))
      assertEquals(points.tilt(i), ink.points.tilt(i))
      assertEquals(points.orientation(i), ink.points.orientation(i))
    }
    assertNull(ink.audio)
  }

  @Test fun photoKeepsOriginalPixelsOrderArgbAndIndependentPnIds() {
    val base = NotePage(width = photo.width, height = photo.height, images = listOf(photo))
    val tools = listOf(FluidInkTool.Pen, FluidInkTool.Highlighter, FluidInkTool.Pencil, FluidInkTool.Monoline)
    val colors = listOf(0xff000001.toInt(), 0x54f1a510, 0xc07d1234.toInt(), 0x00112233)
    val strokes = tools.mapIndexed { i, tool -> stroke(1800f, 990f).copy(tool = tool, color = Color(colors[i])) }
    val result = checkNotNull(legacyInkPages(listOf(base), strokes))
    NotebookDocument(pages = result).validate()
    assertEquals(base, result.single().copy(strokes = emptyList()))
    val ink = result.single().strokes
    assertEquals(listOf(Brush.FOUNTAIN, Brush.HIGHLIGHTER, Brush.PENCIL, Brush.MONOLINE), ink.map { it.brush })
    assertEquals(colors, ink.map { it.color })
    assertEquals(4, ink.map { it.id }.toSet().size)
    for (s in ink) {
      assertTrue(s.id != "73" && NotebookDocument.validId(s.id))
      assertEquals(1800f, s.points.x(0))
      assertEquals(990f, s.points.y(0))
      assertNull(s.points.pressure(0))
      assertNull(s.points.tilt(0))
      assertNull(s.points.orientation(0))
      assertNull(s.audio)
    }
  }

  @Test fun mixedPdfCentersOnWidestPageAndResolvesOutOfOrderStrokesAcrossGaps() {
    val pages = listOf(page(0, 201f, 100f), page(1, 400f, 120f), page(2, 280f, 80f), page(3, 100f, 40f))
    // R36 origins are (99.5, 0), (0, 112), (60, 244), (150, 336).
    val strokes = listOf(stroke(84f, 266f, 101f, 291f), stroke(120f, 70f),
      stroke(87f, 285f), stroke(15f, 162f))
    val result = checkNotNull(legacyInkPages(pages, strokes))
    NotebookDocument(pages = result, paginated = true).validate()
    assertEquals(pages, result.map { it.copy(strokes = emptyList()) })
    assertEquals(listOf(1, 1, 2, 0), result.map { it.strokes.size })
    assertEquals(listOf(20.5f, 15f, 24f, 27f), result.flatMap { it.strokes }.map { it.points.x(0) })
    assertEquals(listOf(70f, 50f, 22f, 41f), result.flatMap { it.strokes }.map { it.points.y(0) })
    assertEquals(41f, result[2].strokes.first().points.x(1))
    assertEquals(47f, result[2].strokes.first().points.y(1))
    assertEquals(291f, strokes.first().points.y(1))
  }

  @Test fun oneCrossingGapMarginOrClippedFootprintRejectsTheWholeDrawing() {
    val pages = listOf(page(0, 200f, 100f), page(1, 100f, 100f))
    val valid = stroke(30f, 30f)
    for (bad in listOf(
      stroke(70f, 55f, 80f, 150f), stroke(70f, 106f), stroke(30f, 140f),
      stroke(70f, 60f, 70f, 99.5f), stroke(70f, 113f), stroke(149f, 130f), stroke(90f, 214f),
    )) {
      assertNull(legacyInkPages(pages, listOf(valid, bad)))
      assertTrue(pages.all { it.strokes.isEmpty() })
    }
    assertNull(legacyInkPages(listOf(a4), listOf(stroke(700f, 900f))))
  }

  @Test fun aLargeVerticalOffsetMustNotRoundAnOverhangingPencilBackInside() {
    val pages = listOf(page(0, 100f, 10_000_000f), page(1, 100f, 100f))
    val points = FluidInkPointsBuilder().apply {
      add(50f, 10_000_014f, 0f, pressure = 1f, tilt = (Math.PI / 2).toFloat())
    }.build()
    // At this magnitude the Float bounds round 10_000_011.5 up to the second page's top.
    val pencil = stroke().copy(tool = FluidInkTool.Pencil, points = points)
    assertEquals(10_000_012f, pencil.bounds.top)
    assertNull(legacyInkPages(pages, listOf(pencil)))
    val inside = pencil.copy(points = points.translated(0f, 2f))
    val result = checkNotNull(legacyInkPages(pages, listOf(inside)))
    assertEquals(4f, result.last().strokes.single().points.y(0))
  }

  @Test fun invalidOrAmbiguousSheetsCannotReplaceTheFlatVersion() {
    val ink = listOf(stroke(50f, 50f))
    val first = page(0, 200f, 200f)
    val image = NotePage(width = photo.width, height = photo.height, images = listOf(photo.copy(left = 1f)))
    for (pages in listOf(emptyList(), listOf(a4.copy(width = Float.NaN)), listOf(a4.copy(height = 0f)),
      listOf(first, a4), listOf(first, page(2, 200f, 200f)), listOf(image),
      listOf(page(0, 200f, 10_000_000f), page(1, 200f, 10_000_000f), page(2, 200f, 101f)),
      List(NotebookDocument.MAX_PAGES + 1) { first })) {
      assertNull(legacyInkPages(pages, ink))
    }
    assertNull(legacyInkPages(listOf(a4), emptyList()))
    val written = checkNotNull(legacyInkPages(listOf(a4), ink))
    assertNull(legacyInkPages(written, ink))
  }

  @Test fun invalidStylesOrSamplesNeverGetClampedDroppedOrRebased() {
    val valid = stroke(20f, 30f)
    fun sample(time: Float, pressure: Float = 0.2f) = valid.copy(points = FluidInkPointsBuilder().apply {
      add(20f, 30f, 0f, 0f)
      add(40f, 50f, time, pressure)
    }.build())
    for (bad in listOf(valid.copy(size = 0.009f), valid.copy(size = 1025f), valid.copy(color = Color.Unspecified),
      stroke(), stroke(Float.POSITIVE_INFINITY, 20f), sample(0f, Float.NaN), sample(Float.NaN),
      sample(Float.POSITIVE_INFINITY), sample(16_777_216f))) {
      assertNull(legacyInkPages(listOf(a4), listOf(valid, bad)))
    }
    val limit = checkNotNull(legacyInkPages(listOf(a4), listOf(sample(16_777_215f))))
    assertEquals(16_777_215, limit.single().strokes.single().points.timeMs(1))
  }

  @Test fun widthLimitsAreIndependentOfPageEdgesAndSensorsCanBeAbsentIndividually() {
    val pages = listOf(page(0, 4000f, 4000f))
    val tiltOnly = FluidInkPointsBuilder().apply { add(2000f, 2000f, 0f, tilt = 0.4f) }.build()
    val thin = stroke().copy(points = tiltOnly, size = 0.01f)
    val wide = thin.copy(size = 1024f)
    val result = checkNotNull(legacyInkPages(pages, listOf(thin, wide))).single().strokes
    assertEquals(listOf(0.01f, 1024f), result.map { it.width })
    val points = result.first().points
    assertNull(points.pressure(0))
    assertEquals(0.4f, points.tilt(0))
    assertNull(points.orientation(0))
    assertNull(legacyInkPages(pages, listOf(thin, wide.copy(size = 1025f))))
  }

  private fun longStroke(count: Int) = stroke().copy(points = FluidInkPointsBuilder(count).apply {
    repeat(count) { add(100f, 50f, it.toFloat()) }
  }.build())

  @Test fun enforcesPnPerStrokeAndFluidDrawingLimitsBeforeCopying() {
    assertNull(legacyInkPages(listOf(a4), listOf(longStroke(InkPoints.MAX_POINTS + 1))))
    val large = longStroke(170_000)
    assertNull(legacyInkPages(listOf(a4), List(6) { large }))
    val dot = stroke(20f, 40f)
    assertNull(legacyInkPages(listOf(a4), List(100_001) { dot }))
  }

  @Test fun cancellationInsideALongStrokePropagatesEvenForAnArgumentException() {
    val stop = IllegalArgumentException("cancelled")
    var checks = 0
    val thrown = assertThrows(IllegalArgumentException::class.java) {
      legacyInkPages(listOf(a4), listOf(longStroke(32_000))) { if (++checks == 10) throw stop }
    }
    assertSame(stop, thrown)
    assertTrue(a4.strokes.isEmpty())
  }
}
