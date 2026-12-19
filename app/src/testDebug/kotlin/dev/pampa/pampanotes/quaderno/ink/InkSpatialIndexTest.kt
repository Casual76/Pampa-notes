package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, manifest = Config.NONE)
class InkSpatialIndexTest {
  private fun stroke(
    id: Int,
    brush: Brush = Brush.MONOLINE,
    width: Float = 2f,
    count: Int = 1,
    sample: InkPoints.Builder.(Int) -> Unit,
  ) = PenStroke(id = "s$id", brush = brush, width = width,
    points = InkPoints.Builder(count).apply { repeat(count) { sample(it) } }.build())

  // Independent linear oracle. Each pair of consecutive blocks shares one endpoint.
  private fun reference(strokes: List<PenStroke>, clip: Rect) = strokes.mapNotNull { stroke ->
    val points = stroke.points
    val margin = stroke.width * 2f
    val runs = mutableListOf<IntRange>()
    var start = 0
    do {
      val end = minOf(start + 512, points.size - 1)
      var left = Float.POSITIVE_INFINITY
      var right = Float.NEGATIVE_INFINITY
      var top = Float.POSITIVE_INFINITY
      var bottom = Float.NEGATIVE_INFINITY
      for (i in start..end) {
        left = minOf(left, points.x(i))
        right = maxOf(right, points.x(i))
        top = minOf(top, points.y(i))
        bottom = maxOf(bottom, points.y(i))
      }
      if (left - margin <= clip.right && top - margin <= clip.bottom &&
        right + margin >= clip.left && bottom + margin >= clip.top) {
        val first = if (runs.lastOrNull()?.last == start) runs.removeAt(runs.lastIndex).first else start
        runs.add(first..end)
      }
      start = end
    } while (start < points.size - 1)
    if (runs.isEmpty()) null else stroke to runs
  }.sortedBy { (stroke, _) ->
    when (stroke.brush) {
      Brush.HIGHLIGHTER -> 0
      Brush.TAPE -> 2
      else -> 1
    }
  }

  private fun compare(index: InkIndex, strokes: List<PenStroke>, clip: Rect) {
    val expected = reference(strokes, clip)
    var drawn = 0
    index.visitSnapshot(strokes, clip) { stroke, window ->
      val (original, runs) = expected[drawn++]
      assertSame(original, stroke)
      assertEquals(runs, window.runs)
      assertEquals(runs.sumOf { it.count() }, window.pointCount)
    }
    assertEquals(expected.size, drawn)
  }

  @Test fun shuffledStrokesMatchLinearWindowsIncludingDuplicatesMarginsAndDistantOutliers() {
    val random = Random(741)
    val strokes = List(480) { id ->
      val x = random.nextInt(-500, 1400).toFloat()
      val y = random.nextInt(-5000, 60_000).toFloat()
      val size = listOf(1, 2, 512, 513, 514, 1025, 2049)[id % 7]
      stroke(id, Brush.entries.random(random), random.nextInt(1, 64).toFloat(), size) {
        add(x + it / 8f, y + (it / 512 % 2) * 4000 + random.nextFloat(), it)
      }
    }
    val crossing = stroke(500, Brush.TAPE, count = 2) { add(100f, if (it == 0) -8000f else 80_000f, it) }
    val edge = stroke(501, Brush.PENCIL, 32f) { add(-64f, -64f, 0, 1f, 1.57f, 1.57f) }
    val page = (strokes + listOf(edge, crossing, crossing.copy(), crossing)).shuffled(random)
    val index = InkIndex()
    repeat(100) {
      val x = random.nextInt(-500, 1200)
      val y = random.nextInt(-9000, 80_000)
      compare(index, page, Rect(x, y, x + random.nextInt(2000), y + random.nextInt(4000)))
    }
    compare(index, page, Rect(0, 0, 100, 100))
    compare(index, page, Rect(100, 100, 100, 100))
    compare(index, page, Rect(100, 100, 0, 0))
    val outliers = page + listOf(
      stroke(502, width = 1024f) { add(0f, -10_000_000f, 0) },
      stroke(503, width = 1024f) { add(0f, 10_000_000f, 0) },
    )
    compare(index, outliers, Rect(-1, -10_002_049, 1, -10_002_048))
    compare(index, outliers, Rect(-1, 10_002_048, 1, 10_002_049))
    compare(index, outliers, Rect(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
    compare(index, outliers.reversed(), Rect(-1000, -9000, 2000, 90_000))
    compare(index, List(512) { edge }, Rect(0, 0, 10, 10))
  }

  @Test fun windowsSurviveSmallPansAndUnrelatedEditsButNotReplacementRemovalOrClear() {
    val line = stroke(0, count = 20_000) { add(10f, it.toFloat(), it) }
    val others = List(512) { id -> stroke(id + 1) { add(90f, id * 40f, 0) } }
    val page = others + line
    val index = InkIndex()
    val view = Rect(0, 0, 40, 100)
    fun visible(strokes: List<PenStroke>): InkWindow {
      val result = mutableListOf<InkWindow>()
      index.visitSnapshot(strokes, view) { _, window -> result.add(window) }
      return result.single()
    }
    val initial = visible(page)
    view.offset(0, 10)
    assertSame(initial, visible(page))
    assertSame(initial, visible(page.reversed()))
    view.offset(0, 10_000)
    val middle = visible(page)
    assertNotSame(initial, middle)
    assertEquals(listOf(9728..10240), middle.runs)
    assertNotSame(middle, visible(others + line.copy()))
    val reopened = visible(page)
    assertNotSame(middle, reopened)
    compare(index, emptyList(), view)
    val restored = visible(page)
    assertNotSame(reopened, restored)
    index.clear()
    assertNotSame(restored, visible(page))
  }

  @Test fun returningToDisjointRunsReusesTheirWindowEvenWhenTheTreeSkipsTheStroke() {
    val line = stroke(0, Brush.HIGHLIGHTER, count = 3073) {
      add(if (it == 0 || it == 3072) 10f else 500f, 100f, it)
    }
    val strokes = List(256) { id -> stroke(id + 1) { add(500f, id * 20f, 0) } } + line
    val index = InkIndex()
    val view = Rect(0, 90, 40, 110)
    val windows = mutableListOf<InkWindow>()
    repeat(2) {
      index.visitSnapshot(strokes, view) { _, window -> windows.add(window) }
      index.visitSnapshot(strokes, Rect(0, 8000, 40, 8100)) { _, _ -> error("Outside page") }
    }
    assertEquals(2, windows.size)
    assertSame(windows.first(), windows.last())
    windows.forEach { assertEquals(listOf(0..512, 2560..3072), it.runs) }
  }

  @Test fun ordinaryVisitsStillObserveInPlaceReplacementReorderingAndUndo() {
    val strokes = MutableList(300) { id -> stroke(id) { add(10f, id * 10f, 0) } }
    val view = Rect(0, 50, 20, 200)
    var indexed = 0
    val index = InkIndex { indexed++ }
    compare(index, strokes, view)
    fun verify() {
      val actual = mutableListOf<PenStroke>()
      index.visit(strokes, view) { stroke, _ -> actual.add(stroke) }
      val expected = reference(strokes, view)
      assertEquals(expected.size, actual.size)
      expected.forEachIndexed { i, (stroke, _) -> assertSame(stroke, actual[i]) }
    }
    verify()
    strokes.reverse()
    verify()
    val old = strokes[290]
    strokes[290] = old.copy(points = old.points.translated(0f, 1000f))
    verify()
    strokes[290] = old
    verify()
    assertEquals(strokes.size + 2, indexed)
    compare(index, strokes, view)
  }

  @GraphicsMode(GraphicsMode.Mode.NATIVE)
  @Test fun snapshotRenderingMatchesTheDefaultAtDifferentZoomAndClipEdges() {
    val strokes = List(600) { i ->
      stroke(i, Brush.entries[i % Brush.entries.size], 14f, 2) {
        add(if (it == 0) -3f else 140f, i * 18f + it * 5, it, 1f, 1.57f, 1.2f)
      }
    }
    val linear = NotebookInkRenderer()
    val indexed = NotebookInkRenderer()
    val a = Bitmap.createBitmap(192, 144, Bitmap.Config.ARGB_8888)
    val b = Bitmap.createBitmap(192, 144, Bitmap.Config.ARGB_8888)
    for (zoom in listOf(1f, 3f, 0.5f, 2f)) {
      a.eraseColor(0)
      b.eraseColor(0)
      val matrix = Matrix().apply {
        setScale(zoom, zoom)
        postTranslate(0f, -1800f * zoom)
      }
      val dark = zoom < 1f
      linear.draw(Canvas(a), strokes, matrix, dark)
      indexed.drawSnapshot(Canvas(b), strokes, matrix, dark)
      assertTrue(a.getPixel(10, 2) != 0)
      assertTrue(a.sameAs(b))
    }
  }

  @Test fun oneHundredPenLiftsDoNotRebuildTheWholeTree() {
    val initial = CountedList(List(12_000) { i -> stroke(i) { add(120f, i * 8f, 0) } })
    val clip = Rect(0, 94_000, 500, 94_800)
    var indexed = 0
    val index = InkIndex { indexed++ }
    index.visitSnapshot(initial, clip) { _, _ -> }
    assertEquals(1, index.rebuilds)
    var current: List<PenStroke> = initial
    repeat(100) { i ->
      val mark = stroke(i + 12_000, brush = Brush.entries[i % Brush.entries.size]) {
        add(130f, when (i % 3) { 0 -> 94_400f; 1 -> -100f; else -> 102_000f }, 0)
      }
      current = StrokeAppend(current, mark)
      val drawn = mutableListOf<PenStroke>()
      val checks = index.visitSnapshot(current, clip) { item, _ -> drawn.add(item) }
      assertTrue(checks < 500)
      assertEquals(i % 3 == 0, drawn.any { it === mark })
      assertEquals(1, index.rebuilds)
    }
    assertEquals(12_100, indexed)
    // At most the initial scan and one conversion to chunks.
    assertTrue(initial.reads <= 24_000)
    for (view in listOf(clip, Rect(0, -180, 500, -40), Rect(0, 101_950, 500, 102_100))) {
      compare(index, current, view)
    }
    compare(index, current.dropLast(5), clip)
    assertEquals(2, index.rebuilds)
    compare(index, current, clip)
    assertEquals(3, index.rebuilds)
  }

  private class CountedList(private val source: List<PenStroke>) : AbstractList<PenStroke>() {
    var reads = 0
    override val size get() = source.size
    override fun get(index: Int): PenStroke {
      reads++
      return source[index]
    }
  }

  @Test fun successiveWindowsOnAMillionSamplesOnlyCheckLocalInkEvenAfterMovingAndErasing() {
    val strokes = List(12_000) { id ->
      stroke(id, Brush.entries[id % Brush.entries.size], count = 100) { add(40f + it, id * 8f, it) }
    }.shuffled(Random(104))
    val page = NotePage(id = "page", height = 96_000f, strokes = strokes)
    val linear = InkIndex()
    var indexed = 0
    val index = InkIndex { indexed++ }
    fun scroll(page: NotePage, start: Int, frames: Int) {
      val snapshot = CountedList(page.strokes)
      var checks = 0
      var visits = 0
      repeat(frames) { i ->
        val top = start + i * 240
        val clip = Rect(0, top, 1080, top + 768)
        val expected = mutableListOf<PenStroke>()
        linear.visit(page.strokes, clip) { stroke, _ -> expected.add(stroke) }
        var drawn = 0
        checks += index.visitSnapshot(snapshot, clip) { stroke, window ->
          assertSame(expected[drawn++], stroke)
          assertEquals(stroke.points.size, window.pointCount)
        }
        assertEquals(expected.size, drawn)
        visits += drawn
      }
      val baseline = page.strokes.size * frames
      println("frames=$frames reads=${snapshot.reads} indexed=$indexed linear=$baseline checks=$checks visits=$visits")
      assertEquals(page.strokes.size, snapshot.reads)
      assertTrue(checks in visits..(baseline / 20))
    }
    scroll(page, 0, 64)
    assertEquals(12_000, indexed)
    val moved = InkEdits.move(page, setOf("s10"), 0f, 48_004f)
    scroll(moved, 48_000, 8)
    assertEquals(12_001, indexed)
    val erased = InkEdits.erase(moved, listOf(SheetPoint(90.0, 48_084.0)), 1f,
      highlighterOnly = false, wholeStroke = false)
    assertEquals(12_001, erased.strokes.size)
    scroll(erased, 48_000, 8)
    assertEquals(12_003, indexed)
  }

  @Test fun tapeHitsOnlyUseTheVisibleBlocksAndRespectTheOriginalSquareEnds() {
    val index = InkIndex()
    val cover = stroke(41, Brush.TAPE, width = 8f, count = 193_000) {
      add(96f, it.toFloat(), it)
    }
    val blank = List(9) { cover.copy(id = "s$it", points = cover.points.translated(0f, (it + 1) * 200_000f)) }
    val page = blank + cover
    val clip = Rect(0, 100000, 320, 100600)
    index.visitSnapshot(page, clip) { _, _ -> }
    var visited = 0
    var segments = 0
    index.visitTapes { _, window ->
      visited++
      segments += window.pointCount
    }
    assertEquals(1, visited)
    assertTrue(segments in 600..1537)
    assertEquals("s41", index.tapeAt(SheetPoint(96.0, 100243.0),
      0.0, emptySet()))
    assertNull(index.tapeAt(SheetPoint(116.0, 100463.0), 2.0, emptySet()))
    val p = SheetPoint(100.0, 192_002.0)
    index.visitSnapshot(page, Rect(0, 192000, 320, 192200)) { _, _ -> }
    assertEquals("s41", index.tapeAt(p, 0.0, emptySet()))
    assertNull(index.tapeAt(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(96.0, 100243.0), 0.0, emptySet()))
  }
  @Test fun d41_theLiveEraserAsksTheTreeOfTheLastFrameWithoutRebuildingIt() {
    val strokes = List(5_000) { i -> stroke(i, width = 3f, count = 40) { add(10f + it * 20f, i * 12f, it) } }
    var indexed = 0
    val index = InkIndex { indexed++ }
    index.visitSnapshot(strokes, Rect(0, 30_000, 900, 30_800)) { _, _ -> }
    assertEquals(1, index.rebuilds)
    val created = indexed
    var asked = 0
    val found = mutableListOf<PenStroke>()
    repeat(200) { step ->
      found.clear()
      val y = 30_000f + step * 2f
      index.near(strokes, 300f, y - 20f, 330f, y + 20f) { found += it }
      asked += found.size
      // Tutti e soli i tratti delle righe toccate dal rettangolo (con il margine della punta).
      assertEquals(strokes.filter { it.points.y(0) in (y - 26f)..(y + 26f) }.map { it.id }.toSet(),
        found.map { it.id }.toSet())
    }
    assertEquals(1, index.rebuilds)
    assertEquals(created, indexed)
    assertTrue(asked < 200 * 8)
    // Senza un fotogramma dell'elenco esatto si guardano i blocchi, ricordati per la volta dopo.
    val other = strokes.take(100)
    index.near(other, 300f, 0f, 330f, 30f) { found += it }
    val again = indexed
    index.near(other, 300f, 0f, 330f, 30f) { }
    assertEquals(again, indexed)
  }
}
