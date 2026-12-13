package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class LaserTrailTest {
  private val laser = LaserTrail()
  private val bitmap = Bitmap.createBitmap(480, 160, Bitmap.Config.ARGB_8888)
  private val canvas = Canvas(bitmap)
  private val identity = Matrix()
  private val tint = 0xffe52b59.toInt()

  private fun stroke(samples: InkPoints.Builder.() -> Unit) =
    PenStroke(id = "laser", width = 32f, color = Color.BLACK, points = InkPoints.Builder().apply(samples).build())

  private fun line() = stroke {
    add(20f, 80f, 0)
    add(200f, 80f, 100)
  }

  private fun pixel(x: Int, y: Int) = bitmap.getPixel(x, y)
  private fun alpha(x: Int, y: Int) = Color.alpha(pixel(x, y))

  @Test fun everyStyleShowsATapAndRepeatedSamplesAtTheExactTip() {
    val tap = stroke { add(42f, 60f, 0) }
    val held = stroke { repeat(40) { add(122f, 60f, it * 20) } }
    for (style in LaserStyle.entries) {
      bitmap.eraseColor(Color.TRANSPARENT)
      laser.draw(canvas, tap, identity, 1f, style, false, tint)
      laser.draw(canvas, held, identity, 1f, style, false, tint)
      assertEquals(style.name, tint, pixel(42, 60))
      assertEquals(style.name, tint, pixel(122, 60))
      assertTrue((25..58).all { pixel(it, 60) == pixel(it + 80, 60) })
      // Skia can round opposite antialiased edges one alpha level apart.
      val extent = 25..58
      val center = extent.sumOf { (it + .5) * alpha(it, 60) } / extent.sumOf { alpha(it, 60) }
      assertEquals(42.0, center, .05)
    }
  }

  @Test fun dotTracksOnlyTheLastSampleAndItsRainbowHasSeveralHues() {
    laser.draw(canvas, line(), identity, 2f, LaserStyle.DOT, true, tint)
    assertTrue((0..175).all { alpha(it, 80) == 0 })
    assertTrue(alpha(200, 80) > 230)
    val colors = (60..99).flatMap { y -> (180..219).map { x -> pixel(x, y) } }
    assertTrue(colors.any { Color.alpha(it) > 128 && Color.red(it) > Color.blue(it) + 60 })
    assertTrue(colors.any { Color.alpha(it) > 128 && Color.blue(it) > Color.red(it) + 60 })
  }

  @Test fun scaleAndPanMapEachPointOnceAndLeaveTheInputAndCanvasAlone() {
    val path = stroke {
      add(10f, 10f, 0)
      add(50f, 10f, 50)
      add(50f, 30f, 100)
    }
    val matrix = Matrix().apply {
      setScale(3f, 2f)
      postTranslate(12f, 11f)
    }
    val original = Matrix(matrix)
    val source = path.points.translated(0f, 0f)
    canvas.translate(5f, 7f)
    canvas.clipRect(0, 0, 165, 120)
    val saved = canvas.saveCount
    laser.draw(canvas, path, matrix, 1f, LaserStyle.SOLID, false, tint)
    assertTrue(alpha(120, 38) > 100)
    assertTrue(alpha(167, 60) > 100)
    assertEquals(tint, pixel(167, 78))
    assertEquals(0, alpha(170, 78))
    assertEquals(0, alpha(50, 30))
    assertEquals(saved, canvas.saveCount)
    assertEquals(Rect(0, 0, 165, 120), canvas.clipBounds)
    assertEquals(original, matrix)
    assertEquals(source, path.points)
    canvas.drawRect(0f, 0f, 4f, 4f, Paint().apply { color = Color.GREEN })
    assertEquals(Color.GREEN, pixel(6, 8))
  }

  @Test fun theBeamAndTipScaleWithDensityButNeverWithPageZoomOrPenWidth() {
    fun width(scale: Float, density: Float, style: LaserStyle): Int {
      val path = stroke {
        add(20f / scale, 80f / scale, 0)
        add(200f / scale, 80f / scale, 100)
      }.copy(width = 5f * scale)
      bitmap.eraseColor(Color.TRANSPARENT)
      laser.draw(canvas, path, Matrix().apply { setScale(scale, scale) }, density, style, false, tint)
      val x = if (style == LaserStyle.DOT) 200 else 150
      return (0 until bitmap.height).count { alpha(x, it) > 127 }
    }
    for (style in LaserStyle.entries) {
      val normal = width(1f, 1f, style)
      assertTrue(style.name, normal in 3..16)
      assertEquals(style.name, normal, width(8f, 1f, style))
      assertTrue(style.name, width(1f, 2f, style) in (normal * 2 - 2)..(normal * 2 + 2))
    }
  }

  @Test fun outlineLeavesThePaperIntactBetweenItsTwoEdgesOnBothBackgrounds() {
    for (paper in listOf(Color.WHITE, Color.BLACK)) {
      for (style in LaserStyle.entries) {
        bitmap.eraseColor(paper)
        laser.draw(canvas, line(), identity, 2f, style, false, tint)
        assertEquals(tint, pixel(200, 80))
        assertEquals(paper, pixel(150, 45))
        val column = (60..99).map { pixel(150, it) }
        when (style) {
          LaserStyle.SOLID -> assertTrue(Color.red(pixel(150, 80)) > Color.green(pixel(150, 80)) + 100)
          LaserStyle.OUTLINE -> {
            assertEquals(paper, pixel(150, 80))
            for (edge in column.chunked(20)) {
              assertTrue(edge.any { Color.red(it) > Color.green(it) + 90 })
            }
          }
          LaserStyle.DOT -> assertTrue(column.all { it == paper })
        }
        assertTrue(column.all { Color.alpha(it) == 255 })
      }
    }
  }

  @Test fun evenATintMatchingThePaperHasAContrastingRim() {
    for (paper in listOf(Color.BLACK, Color.WHITE)) {
      bitmap.eraseColor(paper)
      laser.draw(canvas, line(), identity, 2f, LaserStyle.SOLID, false, paper)
      for (x in listOf(160, 200)) {
        assertTrue((60..99).any { kotlin.math.abs(Color.red(pixel(x, it)) - Color.red(paper)) > 65 })
      }
    }
  }

  @Test fun rainbowFollowsDistanceAroundABendEvenWithFewUnevenSamples() {
    val path = stroke {
      add(40f, 50f, 0)
      add(120f, 50f, 30)
      add(120f, 95f, 70)
      add(40f, 95f, 90)
    }
    for (style in listOf(LaserStyle.SOLID, LaserStyle.OUTLINE)) {
      bitmap.eraseColor(Color.TRANSPARENT)
      laser.draw(canvas, path, identity, 1f, style, true, Color.BLACK)
      fun strongest(y: Int) = (y - 6..y + 6).map { pixel(95, it) }.maxBy { Color.alpha(it) }
      val early = strongest(50)
      val late = strongest(95)
      assertTrue(Color.alpha(early) > 65 && Color.alpha(late) > 140)
      assertTrue(Color.blue(early) > Color.red(early) + 70)
      assertTrue(Color.red(late) > Color.blue(late) + 70)
      assertEquals(0, alpha(95, 72))
    }
  }

  @Test fun reversingDirectionKeepsTheOutlineHollowAllTheWayThroughTheTurn() {
    val path = stroke {
      add(20f, 80f, 0)
      add(140f, 80f, 100)
      add(50f, 80f, 200)
    }
    laser.draw(canvas, path, identity, 2f, LaserStyle.OUTLINE, true, tint)
    for (x in 110..139) {
      assertEquals(0, alpha(x, 80))
      assertTrue((68..76).any { alpha(x, it) > 110 })
      assertTrue((83..91).any { alpha(x, it) > 110 })
    }
  }

  @Test fun sparseFastInputHasAFadingTailOfBoundedScreenLength() {
    val path = stroke {
      add(1f, 80f, 0)
      add(440f, 80f, 16)
    }
    laser.draw(canvas, path, identity, 1f, LaserStyle.SOLID, false, tint)
    assertEquals(0, alpha(90, 80))
    assertTrue(alpha(270, 80) in 1 until alpha(380, 80))
    assertTrue((300..430).all { alpha(it, 80) > 40 })
    assertEquals(tint, pixel(440, 80))
  }

  @Test fun aPauseDropsOldInkEvenWhenThePenBarelyMoved() {
    val path = stroke {
      add(30f, 80f, 0)
      add(65f, 80f, 20)
      add(115f, 80f, 1200)
      add(165f, 80f, 1220)
    }
    laser.draw(canvas, path, identity, 1f, LaserStyle.SOLID, false, tint)
    assertEquals(0, alpha(50, 80))
    assertEquals(0, alpha(85, 80))
    assertTrue(alpha(140, 80) > 100)
  }

  @Test fun ageLimitCutsBetweenSamplesWithoutDroppingTheWholeSegment() {
    val path = stroke {
      add(20f, 80f, 0)
      add(180f, 80f, 300)
      add(220f, 80f, 550)
    }
    laser.draw(canvas, path, identity, 1f, LaserStyle.SOLID, false, tint)
    // The last 400 ms begin halfway along the first segment.
    assertEquals(0, alpha(90, 80))
    assertTrue(alpha(140, 80) > 100)
  }

  @Test fun transparentTintAndCancelledFramesNeverCoverUnderlyingInk() {
    val path = line()
    for (style in LaserStyle.entries) {
      bitmap.eraseColor(Color.BLUE)
      laser.draw(canvas, path, identity, 1f, style, false, Color.TRANSPARENT)
      laser.draw(canvas, path, identity, 1f, style, true, tint, 0f)
      assertTrue((50..230).all { x -> (65..95).all { y -> pixel(x, y) == Color.BLUE } })
    }
    bitmap.eraseColor(Color.TRANSPARENT)
    laser.draw(canvas, path, identity, 1f, LaserStyle.DOT, false, 0x80e52b59.toInt(), .5f)
    assertEquals(64, alpha(200, 80))
  }

  @Test fun fadingToZeroAndRestartingWithTheSameIdLeavesNoOldTrail() {
    val path = line()
    var previous = 256
    for (opacity in listOf(1f, .6f, .2f, 0f)) {
      bitmap.eraseColor(Color.TRANSPARENT)
      laser.draw(canvas, path, identity, 1f, LaserStyle.SOLID, true, tint, opacity)
      assertTrue(alpha(150, 80) < previous)
      previous = alpha(150, 80)
    }
    assertEquals(0, previous)
    assertEquals(0, alpha(200, 80))
    laser.draw(canvas, stroke { add(340f, 80f, 0) }, identity, 1f, LaserStyle.SOLID, false, tint)
    assertEquals(0, alpha(150, 80))
    assertEquals(tint, pixel(340, 80))
  }

  @Test fun maximumLengthInputWithIdenticalTimesOnlyUsesRecentSamples() {
    val samples = InkPoints.Builder(InkPoints.MAX_POINTS)
    samples.add(20f, 80f, 0)
    repeat(InkPoints.MAX_POINTS - 2) { samples.add(120f, 80f, 0) }
    samples.add(180f, 80f, 0)
    val path = PenStroke(id = "long", points = samples.build())
    repeat(8) {
      bitmap.eraseColor(Color.TRANSPARENT)
      laser.draw(canvas, path, identity, 1f, LaserStyle.SOLID, false, tint)
      assertEquals(0, alpha(70, 80))
      assertTrue(alpha(150, 80) > 100)
      assertEquals(tint, pixel(180, 80))
    }
  }

  // Android 8 and 9 read as many colours as vertex coordinates in drawVertices, and abort the
  // process when the array is shorter (found on the API 26 emulator).
  @Test fun aKeptBeamHasAColourForEveryVertexCoordinate() {
    val beam = LaserTrail.Beam()
    laser.draw(canvas, line(), identity, 1f, LaserStyle.SOLID, false, tint, whole = true, beam = beam)
    assertTrue(beam.steps > 0)
    assertTrue(beam.colors(1f).size >= beam.vertices.size)
    assertTrue(beam.colors(.5f).size >= beam.vertices.size)
    // The longest trace the renderer accepts, without a beam, must not abort either.
    val long = stroke { repeat(LaserTrail.MAX_TRACE_SAMPLES) { add(10f + it * 4f, 40f + (it % 2) * 30f, it) } }
    laser.draw(canvas, long, identity, 1f, LaserStyle.SOLID, false, tint, whole = true)
  }
}
