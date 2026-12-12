package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class TapeFittingTest {
  private fun stroke(brush: Brush, vararg xy: Float, width: Float = 3f) = PenStroke(brush = brush, width = width,
    points = InkPoints.Builder().apply { for (i in xy.indices step 2) add(xy[i], xy[i + 1], i * 10) }.build())

  // Two handwritten lines, a tall drawing at the side and a highlighter across both lines.
  private val letters = listOf(
    stroke(Brush.FOUNTAIN, 100f, 205f, 110f, 238f), stroke(Brush.PENCIL, 130f, 212f, 150f, 240f),
    stroke(Brush.MONOLINE, 170f, 200f, 175f, 236f), stroke(Brush.BRUSH, 200f, 214f, 230f, 252f),
    stroke(Brush.FOUNTAIN, 100f, 305f, 120f, 340f), stroke(Brush.FOUNTAIN, 140f, 310f, 160f, 338f),
    stroke(Brush.FOUNTAIN, 260f, 100f, 262f, 600f),
    stroke(Brush.HIGHLIGHTER, 90f, 150f, 300f, 400f, width = 24f),
    stroke(Brush.TAPE, 90f, 228f, 300f, 228f, width = 140f),
  )

  @Test fun theInkLineUnderTheTapeIgnoresMarksTapesAndTallDrawings() {
    val boxes = TapeFitting.inkBoxes(letters)
    assertEquals(7, boxes.size)
    val line = requireNotNull(TapeFitting.line(boxes, 90f, 300f, 226f))
    assertEquals(198.5f, line.top, .01f)
    assertEquals(253.5f, line.bottom, .01f)
    val next = requireNotNull(TapeFitting.line(boxes, 90f, 300f, 330f))
    assertEquals(303.5f, next.top, .01f)
    assertEquals(341.5f, next.bottom, .01f)
    assertNull(TapeFitting.line(boxes, 400f, 600f, 226f))
    assertNull(TapeFitting.line(boxes, 90f, 300f, 480f))
  }

  @Test fun aTypedLineIsCoveredWholeOnTopOrInTheMiddle() {
    val typed = listOf(TextBox(40f, 100f, 520f, 140f), TextBox(40f, 140f, 300f, 180f))
    val line = requireNotNull(TapeFitting.line(typed, 60f, 300f, 118f))
    assertEquals(TapeBand(100f, 140f), line)
    val full = TapeFitting.band(line, TapeFit.FULL)
    assertTrue(full.top < 100f && full.bottom > 140f && full.height < 52f)
    val middle = TapeFitting.band(line, TapeFit.MIDDLE)
    assertEquals(120f, middle.center, .01f)
    assertTrue(middle.height in 16f..28f)
    val top = TapeFitting.band(line, TapeFit.TOP)
    assertTrue(top.top <= 100f && top.bottom in 118f..122f)
    // A strip drawn just below the text still finds it, a strip far away does not.
    assertEquals(TapeBand(140f, 180f), TapeFitting.line(typed, 60f, 200f, 186f))
    assertNull(TapeFitting.line(typed, 60f, 200f, 230f))
  }

  @Test fun fittingMovesTheStripOntoTheBandAndKeepsItsOtherAttributes() {
    val strip = stroke(Brush.TAPE, 60f, 130f, 300f, 130f, width = 12f)
      .copy(color = 0xffcdeedd.toInt(), tape = TapeStyle(TapePattern.DOTS))
    val fitted = TapeFitting.fit(strip, TapeBand(100f, 140f), TapeFit.FULL)
    assertEquals(120f, fitted.points.y(0), .01f)
    assertEquals(120f, fitted.points.y(1), .01f)
    assertEquals(60f, fitted.points.x(0), 0f)
    assertEquals(TapeFitting.band(TapeBand(100f, 140f), TapeFit.FULL).height, fitted.width, .01f)
    assertEquals(TapeStyle(TapePattern.DOTS, TapeFit.FULL), fitted.tape)
    assertEquals(strip.color, fitted.color)
    assertEquals(strip.id, fitted.id)
  }
}
