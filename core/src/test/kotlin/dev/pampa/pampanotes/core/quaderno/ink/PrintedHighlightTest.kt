package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.*
import org.junit.Test

class PrintedHighlightTest {
  private val yellow = 0x80ffda27.toInt()
  private val green = 0x8058d858.toInt()
  private fun line(left: Float, right: Float, top: Float = 100f) = PrintedLine(left, top, right, top + 20f)
  /** What the square tip covers: half its side beyond every point. */
  private val PenStroke.area: List<Float> get() {
    val xs = List(points.size) { points.x(it) }
    val ys = List(points.size) { points.y(it) }
    return listOf(xs.min() - width / 2, ys.min() - width / 2, xs.max() + width / 2, ys.max() + width / 2)
  }
  private val PenStroke.reach get() = area[0] to area[2]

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
    assertTrue("also a letter thinner than a line of ink", PrintedHighlight.mark(NotePage(), listOf(line(10f, 10.8f)), yellow).let {
      it.strokes.size == 1 && PrintedHighlight.covers(it, listOf(line(10f, 10.8f)))
    })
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

  /** Lotto CE · Recoloured in the evening, a line is still the one which was highlighted while the teacher spoke of it. */
  @Test fun aLineKeepsTheMinuteInWhichItWasHighlighted() {
    val then = AudioAnchor("lezione", 5_000)
    val now = AudioAnchor("lezione", 90_000)
    val page = PrintedHighlight.mark(NotePage(), listOf(line(100f, 500f)), yellow, then)
    for (later in listOf(null, now)) {
      val again = PrintedHighlight.mark(page, listOf(line(100f, 500f), line(100f, 400f, 130f)), green, later)
      assertEquals(listOf(then, later), again.strokes.map { it.audio })
      assertEquals(listOf(green, green), again.strokes.map { it.color })
    }
    // Of a line which was white for the most part, the minute is the one of now. What is left of the old one keeps its own.
    val longer = PrintedHighlight.mark(PrintedHighlight.mark(NotePage(), listOf(line(100f, 200f)), yellow, then), listOf(line(150f, 500f)), green, now)
    assertEquals(listOf(100f to 150f to then, 150f to 500f to now), longer.strokes.map { it.reach to it.audio })
    // In three pieces, and none of them is half of it.
    val pieces = PrintedHighlight.mark(page, listOf(line(240f, 360f)), green, null)
    assertEquals(3, pieces.strokes.size)
    assertEquals(listOf(then), PrintedHighlight.mark(pieces, listOf(line(100f, 500f)), yellow, now).strokes.map { it.audio })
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
    // A finger has no pressure, and a dot of it has only one point.
    val dot = PenStroke(brush = Brush.HIGHLIGHTER, color = yellow, width = 20f, points = InkPoints.Builder().apply { add(300f, 110f, 0) }.snapshot())
    val finger = dot.copy(id = "finger", points = InkPoints.Builder().apply { add(100f, 110f, 0); add(500f, 110f, 90) }.snapshot())
    // From an app of before, upright and with no time.
    val old = dot.copy(id = "old", points = InkPoints.Builder().apply { add(300f, 20f, 0); add(300f, 400f, 0) }.snapshot())
    val upright = dot.copy(id = "upright", points = InkPoints.Builder().apply { add(110f, 110f, 0, null, 0f, 0f); add(490f, 110f, 0, null, 0f, 0f) }.snapshot())
    val page = NotePage(strokes = drawn + dot + finger + old + upright)
    assertSame(page, PrintedHighlight.clear(page, listOf(line(90f, 510f))))
    assertFalse(PrintedHighlight.covers(page, listOf(line(100f, 500f))))
    assertEquals(page.strokes, PrintedHighlight.mark(page, listOf(line(90f, 510f)), green).strokes.dropLast(1))
  }

  @Test fun aPieceThinnerThanTheLineCoversOnlyItself() {
    val page = PrintedHighlight.mark(NotePage(), listOf(line(100f, 200f)), yellow)
    val left = PrintedHighlight.clear(page, listOf(line(108f, 200f)))
    assertEquals(listOf(100f, 100f, 108f, 120f), left.strokes.single().area)
    assertTrue(PrintedHighlight.covers(left, listOf(line(100f, 108f))))
    assertTrue("and it can still go away", PrintedHighlight.clear(left, listOf(line(100f, 108f))).strokes.isEmpty())
    // A narrow letter is not already green because another word is.
    assertFalse(PrintedHighlight.covers(page, listOf(line(300f, 305f))))
    assertFalse(PrintedHighlight.covers(page, listOf(line(198f, 203f))))
    // As it comes back from the disk.
    val note = NotebookDocument(pages = listOf(PrintedHighlight.mark(left, listOf(line(300f, 305f)), green)))
    val folder = java.nio.file.Files.createTempDirectory("ca").toFile()
    try {
      val store = dev.pampa.pampanotes.core.quaderno.storage.NotebookStore(folder)
      val read = store.load(store.save(note).info.id).pages.single()
      assertTrue(PrintedHighlight.covers(read, listOf(line(300f, 305f))))
      assertTrue(PrintedHighlight.clear(read, listOf(line(90f, 310f))).strokes.isEmpty())
    } finally { folder.deleteRecursively() }
  }

  @Test fun theLimitsOfTheNoteAreKnownBeforeWriting() {
    val dot = InkPoints.Builder().apply { add(1f, 1f, 0) }.snapshot()
    val full = NotePage(id = "p", strokes = List(NotebookDocument.editableStrokes - 1) { PenStroke(id = "s$it", points = dot) })
    val note = NotebookDocument(pages = listOf(full))
    fun with(more: Int) = full.copy(strokes = full.strokes + List(more) { PenStroke(id = "n$it", points = dot) })
    assertTrue("the page takes the place of its own", PrintedHighlight.fits(note, with(1)))
    assertFalse(PrintedHighlight.fits(note, with(2)))
  }

  @Test fun whatTheLassoHasMadeAsTallAsManyLinesIsNoLongerOfOneLine() {
    val narrow = PrintedHighlight.mark(NotePage(), listOf(line(100f, 105f)), yellow).strokes.single()
    // Twice as large, over two lines: taking it away from the first must not take it away from the second.
    fun sized(by: Float) = narrow.copy(width = narrow.width * by, points = InkPoints.Builder().apply {
      for (i in 0..1) add(narrow.points.x(i), 100f + (narrow.points.y(i) - 100f) * by, 0, null, narrow.points.tilt(i), narrow.points.orientation(i))
    }.snapshot())
    assertTrue("as it was", PrintedHighlight.clear(NotePage(strokes = listOf(sized(1f))), listOf(line(95f, 110f))).strokes.isEmpty())
    for (by in listOf(2f, 5f)) {
      val page = NotePage(strokes = listOf(sized(by)))
      assertSame(page, PrintedHighlight.clear(page, listOf(line(90f, 115f))))
    }
  }

  @Test fun aLineTallerThanTheWidestTipIsStillAValidStroke() {
    val page = PrintedHighlight.mark(NotePage(width = 4_000f, height = 4_000f), listOf(PrintedLine(0f, 0f, 3_000f, 2_000f)), yellow)
    NotebookDocument(pages = listOf(page)).validate()
  }

  @Test fun aShortWordAndALineOutOfThePageAreStillGood() {
    val page = PrintedHighlight.mark(NotePage(), listOf(line(100f, 108f), PrintedLine(-20f, -4f, 60f, 20f), PrintedLine(10f, 5_000f, 90f, 5_020f)), yellow)
    assertEquals(2, page.strokes.size)
    assertEquals(listOf(100f, 100f, 108f, 120f), page.strokes[0].area)
    assertEquals(0f to 60f, page.strokes[1].reach)
    assertTrue(PrintedHighlight.covers(page, listOf(line(100f, 108f))))
    assertTrue(PrintedHighlight.clear(page, listOf(line(100f, 108f))).strokes.size == 1)
  }
}
