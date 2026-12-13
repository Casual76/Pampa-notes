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
    // Four strokes: the single highest top and lowest bottom are left out (one hook, one tail).
    val line = requireNotNull(TapeFitting.line(boxes, 90f, 300f, 226f))
    assertEquals(203.5f, line.top, .01f)
    assertEquals(241.5f, line.bottom, .01f)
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
    assertEquals(TapeBand(203.5f, 241.5f), TapeFitting.text(typed, ink, 90f, 300f, 226f))
    // The handwriting must be crossed: a centreline just above the letters finds nothing.
    assertNull(TapeFitting.text(emptyList(), ink, 90f, 300f, 196f))
    assertNull(TapeFitting.text(typed, ink, 400f, 600f, 226f))
    // What the centreline crosses wins: handwriting just under a typed line is not the typed line.
    val under = List(4) { i -> TextBox(60f + i * 30f, 142f, 80f + i * 30f, 162f) }
    assertEquals(TapeBand(142f, 162f), TapeFitting.text(typed, under, 60f, 180f, 150f))
    // With nothing crossed, a typed line just above or below the strip still counts.
    assertEquals(TapeBand(100f, 140f), TapeFitting.text(typed, emptyList(), 60f, 180f, 146f))
  }

  // Review M2: an accent, an i-dot or a full stop is not the text.
  @Test fun aTinyMarkIsNotTheText() {
    val word = List(4) { i -> TextBox(300f + i * 25f, 400f, 318f + i * 25f, 420f) }
    val accent = TextBox(330f, 392f, 336f, 398f)
    val band = TapeFitting.text(emptyList(), word + accent, 290f, 400f, 395f)
    assertTrue("$band", band == null || band.top <= 400f && band.bottom >= 420f)
  }

  // Review M3: one ascender or a circle around the word does not set the band of a short word.
  @Test fun aSingleTallStrokeDoesNotLiftTheBandOfAShortWord() {
    val uno = List(4) { i -> TextBox(300f + i * 25f, 100f, 318f + i * 25f, 120f) }
    val l = TextBox(285f, 80f, 290f, 120f)
    val medium = stroke(Brush.TAPE, 280f, 110f, 420f, 110f, width = 22.5f)
    val band = requireNotNull(TapeFitting.text(emptyList(), uno + l, 280f, 420f, 110f))
    covers(TapeFitting.fit(medium, band, 22.5f), TapeBand(100f, 120f))
    val circle = TextBox(290f, 85f, 400f, 135f)
    val circled = requireNotNull(TapeFitting.text(emptyList(), uno + circle, 280f, 420f, 110f))
    assertEquals(TapeBand(100f, 120f), circled)
  }

  /** Every vertex of [strip] has the whole [band] inside its nominal width (the drawn strip is wider still). */
  private fun covers(strip: PenStroke, band: TapeBand) {
    for (i in 0 until strip.points.size) {
      val y = strip.points.y(i)
      assertTrue("Vertex $i at $y, width ${strip.width}, band $band",
        y - strip.width / 2 <= band.top + 1e-3f && y + strip.width / 2 >= band.bottom - 1e-3f)
    }
  }

  // Review H1: a fitted strip covers its text at every vertex, or it stays exactly as drawn.
  @Test fun aFittedStripCoversItsTextAtEveryVertexOrStaysAsDrawn() {
    val band = TapeBand(108f, 128f)
    val slanted = stroke(Brush.TAPE, 60f, 110f, 140f, 123f, width = 36f)
    covers(TapeFitting.fit(slanted, band, 36f), band)
    val steeper = stroke(Brush.TAPE, 60f, 100f, 140f, 118f, width = 36f)
    val fitted = TapeFitting.fit(steeper, band, 36f)
    assertTrue(fitted === steeper || fitted.width <= 36f)
    if (fitted !== steeper) covers(fitted, band)
    val tremor = stroke(Brush.TAPE, 60f, 118f, 150f, 124f, 300f, 119f, width = 36f)
    covers(TapeFitting.fit(tremor, TapeBand(105f, 135f), 36f), TapeBand(105f, 135f))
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
    // Text taller than the chosen thickness: the chosen thickness where it was drawn, kept inside the text.
    val capped = TapeFitting.fit(strip.copy(width = 15f), TapeBand(100f, 140f), 15f)
    assertEquals(15f, capped.width, 0f)
    assertEquals(130f, capped.points.y(0), .01f)
    val low = TapeFitting.fit(strip.copy(width = 15f, points = strip.points.translated(0f, 20f)), TapeBand(100f, 140f), 15f)
    assertEquals(132.5f, low.points.y(0), .01f)
    // No text under it: exactly as drawn.
    assertSame(strip, TapeFitting.fit(strip, null, 36f))
  }

  // A slanted or multi-line strip has no single line to fit: it keeps the chosen thickness.
  @Test fun anAmbiguousStripKeepsTheChosenThickness() {
    val slanted = stroke(Brush.TAPE, 60f, 100f, 300f, 160f, width = 36f)
    assertSame(slanted, TapeFitting.fit(slanted, TapeBand(105f, 135f), 36f))
    val zigzag = stroke(Brush.TAPE, 60f, 120f, 300f, 122f, 60f, 170f, 300f, 172f, width = 22.5f)
    assertSame(zigzag, TapeFitting.fit(zigzag, TapeBand(105f, 135f), 22.5f))
    // A hand-drawn level strip with a little tremor is still one line, as thick as text plus tremor.
    val level = TapeFitting.fit(stroke(Brush.TAPE, 60f, 118f, 150f, 124f, 300f, 119f, width = 36f), TapeBand(105f, 135f), 36f)
    assertEquals(36f, level.width, .01f)
    assertEquals(117f, level.points.y(0), .01f)
    assertEquals(123f, level.points.y(1), .01f)
  }

  // Review (cost per sample): the boxes near a height are found without scanning the page.
  @Test fun theBoxesNearAHeightAreAWindowOfThePage() {
    val boxes = List(400) { i -> TextBox(100f, i * 40f, 140f, i * 40f + 20f) }.shuffled(java.util.Random(7))
    val index = TapeBoxes(boxes)
    val near = index.near(4010f, 60f)
    assertEquals(boxes.filter { kotlin.math.abs(it.center - 4010f) <= 60f }.toSet(), near.toSet())
    assertTrue(near.size <= 4)
    assertEquals(TapeFitting.line(boxes, 90f, 150f, 4010f, 0f), TapeFitting.line(near, 90f, 150f, 4010f, 0f))
  }
}
