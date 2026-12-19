package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class NotebookInkRendererTest {
  private val renderer = NotebookInkRenderer()
  private val bitmap = Bitmap.createBitmap(192, 144, Bitmap.Config.ARGB_8888)
  private val canvas = Canvas(bitmap)
  private val identity = Matrix()

  private fun stroke(
    brush: Brush = Brush.MONOLINE,
    width: Float = 8f,
    color: Int = Color.BLACK,
    samples: InkPoints.Builder.() -> Unit,
  ) = PenStroke(brush = brush, color = color, width = width, points = InkPoints.Builder().apply(samples).build())

  private fun alpha(x: Int, y: Int) = Color.alpha(bitmap.getPixel(x, y))

  @Test fun onlyVisibleTapesNeedAnUncoveringFraction() {
    val pen = stroke { add(5f, 16f, 1) }
    val marker = stroke(Brush.HIGHLIGHTER) { add(5f, 40f, 1) }
    val tape = stroke(Brush.TAPE) { add(55f, 60f, 1); add(130f, 60f, 2) }
    val hidden = stroke(Brush.TAPE) { add(325f, 110f, 1) }
    val queried = mutableListOf<String>()
    renderer.drawSnapshot(canvas, listOf(marker, tape, pen, hidden), identity, false, uncovered = { id ->
      queried.add(id)
      0f
    })
    assertTrue(queried.isNotEmpty())
    assertEquals(setOf(tape.id), queried.toSet())
    assertTrue(alpha(5, 16) > 0)
    assertTrue(alpha(5, 40) > 0)
    assertEquals(255, alpha(90, 60))
  }

  @Test fun theSheetTransformAppliesOnceAndTheCallerKeepsItsOwnClipAndOrigin() {
    val ink = stroke(width = 4f) {
      add(10f, 20f, 0)
      add(50f, 20f, 2)
    }
    val zoom = Matrix().apply {
      setScale(3f, 3f)
      postTranslate(10f, 20f)
    }
    canvas.translate(5f, 7f)
    canvas.clipRect(0, 0, 100, 120)
    val depth = canvas.saveCount
    renderer.draw(canvas, listOf(ink), zoom, false)
    renderer.drawLive(canvas, ink.copy(points = ink.points.translated(0f, -10f)), zoom, false)
    assertEquals(255, alpha(70, 87))
    assertEquals(255, alpha(70, 57))
    assertEquals(12, (70..100).count { alpha(70, it) > 127 })
    assertEquals(0, alpha(110, 87))
    assertEquals(0, alpha(50, 27))
    assertEquals(depth, canvas.saveCount)
    assertEquals(Rect(0, 0, 100, 120), canvas.clipBounds)
    canvas.drawRect(0f, 0f, 5f, 5f, Paint().apply { color = Color.RED })
    assertEquals(Color.RED, bitmap.getPixel(7, 9))
  }

  @Test fun crossingInkAndDabsWithCentersOutsideTheViewportStillReachTheClip() {
    val crossing = stroke {
      add(-1000f, 2040f, 0)
      add(1000f, 2040f, 1)
    }
    val dab = stroke(width = 16f) { add(-3f, 2090f, 0) }
    val pan = Matrix().apply { setTranslate(0f, -2000f) }
    renderer.draw(canvas, listOf(crossing, dab), pan, false)
    assertEquals(255, alpha(72, 40))
    assertEquals(255, alpha(1, 90))
  }

  @Test fun everyTipLeavesADotEvenWhenThePenDoesNotMove() {
    for (brush in Brush.entries) {
      val first = stroke(brush) { add(24f, 24f, 0) }
      val held = stroke(brush) {
        add(72f, 24f, 0, pressure = 0f)
        add(72f, 24f, 9, pressure = 1f)
      }
      bitmap.eraseColor(Color.TRANSPARENT)
      renderer.draw(canvas, listOf(first, held), identity, false)
      renderer.drawLive(canvas, first.copy(points = first.points.translated(0f, 32f)), identity, false)
      assertTrue(brush.name, alpha(24, 24) > 0)
      assertTrue(brush.name, alpha(72, 24) > 0)
      assertTrue(brush.name, alpha(24, 56) > 0)
    }
  }

  @Test fun highlighterCrossingsUseTheSavedOpacityOnceAndPenStaysOnTop() {
    val marker = stroke(Brush.HIGHLIGHTER, 12f, 0x60ffff00) {
      add(10f, 10f, 0)
      add(110f, 110f, 1)
      add(110f, 10f, 2)
      add(10f, 110f, 3)
    }
    val pen = stroke(color = Color.BLUE) {
      add(20f, 35f, 0)
      add(50f, 35f, 1)
    }
    renderer.draw(canvas, listOf(pen, marker), identity, false)
    assertEquals(Color.BLUE, bitmap.getPixel(35, 35))
    assertEquals(96, alpha(60, 60))
    assertEquals(96, alpha(90, 90))
    renderer.drawLive(canvas, marker, identity, false)
    assertTrue(alpha(60, 60) in 155..157)
    assertEquals(alpha(90, 90), alpha(60, 60))
  }

  @Test fun diagonalHighlighterSweepsAnUprightSquareWithoutRotating() {
    val diagonal = stroke(Brush.HIGHLIGHTER, 24f, 0x60ffff00) {
      add(40f, 40f, 0)
      add(120f, 120f, 10)
    }
    bitmap.eraseColor(Color.TRANSPARENT)
    renderer.draw(canvas, listOf(diagonal), identity, false)
    // Upright square half-side r = 12: corners stay at (28, 28) and (132, 132), flank at (91, 69).
    assertEquals(96, alpha(29, 29))
    assertEquals(96, alpha(131, 131))
    assertEquals(96, alpha(91, 69))
    assertEquals(96, alpha(69, 91))
    // The old rotated 45° cap tip at (40 - 15, 40) = (25, 40) must remain untouched.
    assertEquals(0, alpha(25, 40))
    assertEquals(0, alpha(120, 135))
  }

  @Test fun disjointVisibleRunsDoNotGainAConnectingLineAndRemainOnePass() {
    val ink = stroke(Brush.HIGHLIGHTER, 10f, 0x70ffda27) {
      add(20f, 20f, 0)
      add(-100f, 20f, 1)
      repeat(2000) { add(-100f, 20f + it * 0.04f, it + 2) }
      add(-100f, 250f, 2002)
      add(270f, 250f, 2003)
      repeat(2000) { add(270f, 250f - it * 0.075f, 2004 + it) }
      add(20f, 100f, 4004)
      add(20f, 20f, 4005)
    }
    renderer.draw(canvas, listOf(ink), identity, false)
    assertEquals(112, alpha(20, 20))
    assertEquals(112, alpha(80, 100))
    assertTrue((0..90).all { alpha(85, it) == 0 })
  }

  @Test fun widthRespondsToPressureAndPencilTiltWhileMonolineStaysUniform() {
    fun weight(brush: Brush, pressure: Float?, tilt: Float? = null): Int {
      val ink = stroke(brush, 16f) {
        add(10f, 50f, 0, pressure, tilt)
        add(170f, 50f, 5, pressure, tilt)
      }
      bitmap.eraseColor(Color.TRANSPARENT)
      renderer.draw(canvas, listOf(ink), identity, false)
      return (0 until bitmap.height).count { alpha(90, it) > 16 }
    }
    for (brush in listOf(Brush.FOUNTAIN, Brush.PENCIL, Brush.BRUSH)) {
      assertTrue(brush.name, weight(brush, 1f) > weight(brush, 0f))
      assertTrue(brush.name, weight(brush, null) > weight(brush, 0f))
    }
    assertTrue(weight(Brush.PENCIL, 0.5f, 1.2f) > weight(Brush.PENCIL, 0.5f, 0f))
    assertEquals(16, weight(Brush.MONOLINE, 0f, 1.4f))
    assertEquals(16, weight(Brush.MONOLINE, 1f))
  }

  @Test fun fountainNibOrientationAndPressureChangeWithinOneStroke() {
    val ink = stroke(Brush.FOUNTAIN, 24f) {
      add(10f, 70f, 0, 0f, 0f, 0f)
      add(70f, 70f, 1, 0.5f, 0f, 0f)
      add(130f, 70f, 2, 0.5f, 0f, 1.57f)
      add(180f, 70f, 3, 1f, 0.7f, 1.57f)
    }
    renderer.drawLive(canvas, ink, identity, false)
    fun widthAt(x: Int) = (0 until bitmap.height).count { alpha(x, it) > 127 }
    assertTrue(widthAt(10) < widthAt(70))
    assertTrue(widthAt(70) < widthAt(130))
    assertTrue(widthAt(130) < widthAt(180))
  }

  @Test fun themeOnlySwapsPureBlackAndWhiteAndPreservesAlpha() {
    val black = stroke(color = 0x80000000.toInt()) { add(15f, 15f, 0) }
    val white = stroke(color = Color.WHITE) { add(40f, 15f, 0) }
    val nearBlack = stroke(color = 0xff010101.toInt()) { add(65f, 15f, 0) }
    val strokes = listOf(black, white, nearBlack)
    renderer.draw(canvas, strokes, identity, true)
    assertEquals(0x80ffffff.toInt(), bitmap.getPixel(15, 15))
    assertEquals(Color.BLACK, bitmap.getPixel(40, 15))
    assertEquals(nearBlack.color, bitmap.getPixel(65, 15))
    bitmap.eraseColor(Color.TRANSPARENT)
    renderer.draw(canvas, strokes, identity, false)
    assertEquals(0x80000000.toInt(), bitmap.getPixel(15, 15))
    assertEquals(Color.WHITE, bitmap.getPixel(40, 15))
    assertEquals(nearBlack.color, bitmap.getPixel(65, 15))
  }

  @Test fun replacementReorderAndUndoInvalidateEvenWithTheSameListAndIds() {
    val first = stroke { add(30f, 30f, 0) }
    val second = stroke(color = Color.BLUE) { add(30f, 30f, 0) }
    val strokes = mutableListOf(first, second)
    fun redraw() {
      bitmap.eraseColor(Color.TRANSPARENT)
      renderer.draw(canvas, strokes, identity, false)
    }
    redraw()
    assertEquals(Color.BLUE, bitmap.getPixel(30, 30))
    strokes.reverse()
    redraw()
    assertEquals(Color.BLACK, bitmap.getPixel(30, 30))
    strokes[1] = first.copy(color = Color.RED, width = 24f, points = first.points.translated(50f, 0f))
    redraw()
    assertEquals(Color.BLUE, bitmap.getPixel(30, 30))
    assertEquals(Color.RED, bitmap.getPixel(89, 30))
    strokes[1] = first.copy(points = first.points.translated(0f, 3000f))
    redraw()
    assertEquals(0, alpha(89, 30))
    strokes[1] = first
    redraw()
    assertEquals(Color.BLACK, bitmap.getPixel(30, 30))
    renderer.clear()
    strokes.clear()
    redraw()
    assertEquals(0, alpha(30, 30))
  }

  @Test fun longStrokesReuseOnlyTheVisibleRunsAndDropThePreviousPage() {
    val index = InkIndex()
    val line = stroke { repeat(20_000) { add(20f, it.toFloat(), it) } }
    val view = Rect(0, 0, 100, 100)
    fun window(): InkWindow {
      val visible = mutableListOf<InkWindow>()
      index.visit(listOf(line), view) { _, window -> visible.add(window) }
      return visible.single()
    }
    val initial = window()
    assertTrue(initial.pointCount < 2000)
    assertSame(initial, window())
    view.offset(0, 10_000)
    val middle = window()
    assertNotSame(initial, middle)
    assertTrue(middle.pointCount < 2000)
    assertTrue(middle.runs.any { 10_050 in it })
    index.visit(emptyList(), view) { _, _ -> error("Empty page") }
    val reopened = window()
    assertNotSame(middle, reopened)
    index.clear()
    assertNotSame(reopened, window())
  }
}
