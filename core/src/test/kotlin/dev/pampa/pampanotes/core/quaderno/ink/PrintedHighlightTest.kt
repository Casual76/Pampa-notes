package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.*
import org.junit.Test

class PrintedHighlightTest {
  private val yellow = 0x80ffda27.toInt()
  private val green = 0x8058d858.toInt()
  private fun line(left: Float, right: Float, top: Float = 100f) = PrintedLine(left, top, right, top + 20f)
  private val PenStroke.reach get() = (points.x(0) - width / 2) to (points.x(points.size - 1) + width / 2)

  @Test fun eachLineIsAStrokeAsTallAndAsLongAsItsWords() {
    val voice = AudioAnchor("lezione", 5_000)
    val page = PrintedHighlight.mark(NotePage(), listOf(line(100f, 500f), line(80f, 300f, 130f)), yellow, voice)
    assertEquals(2, page.strokes.size)
    page.strokes.forEach { assertEquals(Brush.HIGHLIGHTER, it.brush); assertEquals(20f, it.width); assertEquals(yellow, it.color); assertEquals(voice, it.audio) }
    assertEquals(100f to 500f, page.strokes[0].reach)
    assertEquals(110f, page.strokes[0].points.y(0))
    assertEquals(80f to 300f, page.strokes[1].reach)
    assertTrue(PrintedHighlight.covers(page, listOf(line(100f, 500f))))
    assertTrue(PrintedHighlight.covers(page, listOf(line(200f, 300f), line(90f, 200f, 130f))))
    assertFalse("a part of it is still white", PrintedHighlight.covers(page, listOf(line(100f, 600f))))
    assertFalse(PrintedHighlight.covers(page, emptyList()))
  }

  @Test fun anotherColourTakesThePlaceOfTheFirstAndLeavesTheRest() {
    val first = PrintedHighlight.mark(NotePage(), listOf(line(100f, 500f)), yellow)
    val page = PrintedHighlight.mark(first, listOf(line(250f, 350f)), green)
    assertEquals(listOf(100f to 250f, 350f to 500f, 250f to 350f), page.strokes.map { it.reach })
    assertEquals(listOf(yellow, yellow, green), page.strokes.map { it.color })
    assertEquals("one part is still the stroke of before", first.strokes[0].id, page.strokes[0].id)
    assertEquals(3, page.strokes.map { it.id }.toSet().size)
    assertTrue(PrintedHighlight.covers(page, listOf(line(100f, 500f))))
    // The same words in the same colour: nothing gets darker.
    val twice = PrintedHighlight.mark(first, listOf(line(100f, 500f)), yellow)
    assertEquals(1, twice.strokes.size)
  }

  @Test fun itIsTakenAwayOnlyFromTheseWords() {
    val page = PrintedHighlight.mark(NotePage(), listOf(line(100f, 500f), line(100f, 500f, 124f)), yellow)
    val left = PrintedHighlight.clear(page, listOf(line(98f, 503f)))
    assertEquals(listOf(134f), left.strokes.map { it.points.y(0) })
    assertSame(left, PrintedHighlight.clear(left, listOf(line(98f, 503f))))
    assertTrue(PrintedHighlight.clear(left, listOf(line(98f, 503f, 124f))).strokes.isEmpty())
  }

  @Test fun whatWasDrawnByHandStays() {
    fun hand(vararg xy: Pair<Float, Float>) = PenStroke(brush = Brush.HIGHLIGHTER, color = yellow, width = 20f,
      points = InkPoints.Builder().apply { xy.forEachIndexed { i, (x, y) -> add(x, y, i * 8, .5f) } }.snapshot())
    val drawn = listOf(hand(100f to 110f, 300f to 111f, 500f to 110f), hand(100f to 110f, 500f to 110f),
      PenStroke(brush = Brush.MONOLINE, width = 20f, points = InkPoints.Builder().apply { add(100f, 110f, 0); add(500f, 110f, 0) }.snapshot()))
    val page = NotePage(strokes = drawn)
    assertSame(page, PrintedHighlight.clear(page, listOf(line(90f, 510f))))
    assertFalse(PrintedHighlight.covers(page, listOf(line(100f, 500f))))
    assertEquals(drawn, PrintedHighlight.mark(page, listOf(line(90f, 510f)), green).strokes.dropLast(1))
  }

  @Test fun aShortWordAndALineOutOfThePageAreStillGood() {
    val page = PrintedHighlight.mark(NotePage(), listOf(line(100f, 108f), PrintedLine(-20f, -4f, 60f, 20f), PrintedLine(10f, 5_000f, 90f, 5_020f)), yellow)
    assertEquals(2, page.strokes.size)
    assertEquals(1, page.strokes[0].points.size)
    assertEquals(104f, page.strokes[0].points.x(0))
    assertEquals(0f to 60f, page.strokes[1].reach)
    assertTrue(PrintedHighlight.covers(page, listOf(line(100f, 108f))))
    assertTrue(PrintedHighlight.clear(page, listOf(line(100f, 108f))).strokes.size == 1)
  }
}
