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

  @Test fun aTypedLineIsFoundUnderOrJustBelowTheStrip() {
    val typed = listOf(TextBox(40f, 100f, 520f, 140f), TextBox(40f, 140f, 300f, 180f))
    assertEquals(TapeBand(100f, 140f), TapeFitting.line(typed, 60f, 300f, 118f))
    // A strip drawn just below the text still finds it, a strip far away does not.
    assertEquals(TapeBand(140f, 180f), TapeFitting.line(typed, 60f, 200f, 186f))
    assertNull(TapeFitting.line(typed, 60f, 200f, 230f))
  }

  // D59: typed text first; where there is none, the handwriting the centreline crosses.
  @Test fun theTextUnderAStripIsTypedFirstThenTheHandwritingItCrosses() {
    val typed = listOf(TextBox(40f, 100f, 520f, 140f))
    val ink = TapeFitting.inkBoxes(letters)
    assertEquals(TapeBand(100f, 140f), TapeFitting.text(typed, ink, 60f, 300f, 120f))
    assertEquals(TapeBand(198.5f, 253.5f), TapeFitting.text(typed, ink, 90f, 300f, 226f))
    // The handwriting must be crossed: a centreline just above the letters finds nothing.
    assertNull(TapeFitting.text(emptyList(), ink, 90f, 300f, 196f))
    assertNull(TapeFitting.text(typed, ink, 400f, 600f, 226f))
  }

  // D59: fitting only reduces. As thick as the text, centred on it, never more than chosen.
  @Test fun fittingShrinksTheStripToTheTextAndNeverGrowsIt() {
    val strip = stroke(Brush.TAPE, 60f, 130f, 300f, 130f, width = 36f)
      .copy(color = 0xffcdeedd.toInt(), tape = TapeStyle(TapePattern.DOTS))
    val fitted = TapeFitting.fit(strip, TapeBand(105f, 135f), 36f)
    assertEquals(30f, fitted.width, .01f)
    assertEquals(120f, fitted.points.y(0), .01f)
    assertEquals(120f, fitted.points.y(1), .01f)
    assertEquals(60f, fitted.points.x(0), 0f)
    assertEquals(TapeStyle(TapePattern.DOTS), fitted.tape)
    assertEquals(strip.color, fitted.color)
    assertEquals(strip.id, fitted.id)
    // Text taller than the chosen thickness: the chosen thickness, centred on the text.
    val capped = TapeFitting.fit(strip.copy(width = 15f), TapeBand(100f, 140f), 15f)
    assertEquals(15f, capped.width, 0f)
    assertEquals(120f, capped.points.y(0), .01f)
    // No text under it: exactly as drawn.
    assertSame(strip, TapeFitting.fit(strip, null, 36f))
  }

  // A slanted or multi-line strip has no single line to fit: it keeps the chosen thickness.
  @Test fun anAmbiguousStripKeepsTheChosenThickness() {
    val slanted = stroke(Brush.TAPE, 60f, 100f, 300f, 160f, width = 36f)
    assertSame(slanted, TapeFitting.fit(slanted, TapeBand(105f, 135f), 36f))
    val zigzag = stroke(Brush.TAPE, 60f, 120f, 300f, 122f, 60f, 170f, 300f, 172f, width = 22.5f)
    assertSame(zigzag, TapeFitting.fit(zigzag, TapeBand(105f, 135f), 22.5f))
    // A hand-drawn level strip with a little tremor is still one line.
    val level = TapeFitting.fit(stroke(Brush.TAPE, 60f, 118f, 150f, 124f, 300f, 119f, width = 36f), TapeBand(105f, 135f), 36f)
    assertEquals(30f, level.width, .01f)
    assertEquals(120f, (level.points.y(0) + level.points.y(1) + level.points.y(2)) / 3, .01f)
  }
}
