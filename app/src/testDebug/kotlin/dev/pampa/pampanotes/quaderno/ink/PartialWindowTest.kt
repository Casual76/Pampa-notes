package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Matrix
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = android.app.Application::class)
class PartialWindowTest {
  private val index = InkIndex()
  private val renderer = NotebookInkRenderer(index, cachePaths = true)
  private fun line() = PenStroke(id = "line", brush = Brush.FOUNTAIN, width = 4f,
    points = InkPoints.Builder(5121).apply {
      for (i in 0..5120) add(16f, i * 3f, i, .5f)
    }.buildOwned())

  @Test fun revisitingEightBandsReusesResidentPathsAndRedrawingCreatesNoWindows() {
    val strokes = listOf(line())
    val returns = ColdDrawStats()
    val still = ColdDrawStats()
    ColdTapeCases.pixels(96, 96) { canvas ->
      for (i in 0 until 32) {
        val matrix = Matrix().apply { setTranslate(0f, -700f - (i % 8) * 1536f) }
        index.stats = if (i < 8) null else returns
        renderer.drawSnapshot(canvas, strokes, matrix, false)
        index.stats = still
        renderer.drawSnapshot(canvas, strokes, matrix, false)
      }
    }
    assertEquals(0, still.newWindows)
    assertEquals(32, still.hits)
    assertEquals(0, returns.indexed)
    assertEquals(0, returns.evictions)
    assertEquals(24, returns.hits)
    assertEquals(0, returns.longBuilds)
    assertEquals(8, renderer.geometryBuilds)
  }

  @Test fun revisitingABandRefreshesItsPlaceInThePointBudget() {
    val pen = line().copy(brush = Brush.MONOLINE)
    val strokes = List(64) { pen.copy(id = "s$it") }
    val stats = ColdDrawStats()
    index.stats = stats
    ColdTapeCases.pixels(96, 96) { canvas ->
      for (band in listOf(0, 1, 2, 3, 4, 5, 6, 0, 7, 0)) {
        renderer.drawSnapshot(canvas, strokes, Matrix().apply { setTranslate(0f, -700f - band * 1536f) }, false)
      }
    }
    // 511 windows of 513 points fit. Band 7 evicts the oldest path in band 1, leaving band 0 warm.
    assertEquals(1, stats.evictions)
    assertEquals(2 * 64, stats.hits)
    assertEquals(8 * 64, stats.longBuilds)
  }

  @Test fun sameIdAndRangesStaySeparateThroughReplacementUndoAndClear() {
    val a = line()
    val b = a.copy(points = a.points.translated(32f, 0f))
    val strokes = mutableListOf(a, b)
    fun check(first: Int) {
      val pixels = ColdTapeCases.pixels(96, 96) { renderer.draw(it, strokes, Matrix(), false) }
      for (x in listOf(16, 48, 80)) assertEquals(x == first || x == 48, pixels[40 * 96 + x] != 0)
    }
    check(16)
    strokes[0] = a.copy(points = a.points.translated(64f, 0f))
    check(80)
    strokes[0] = a
    check(16)
    assertEquals(4, renderer.geometryBuilds)
    renderer.clear()
    check(16)
    assertEquals(6, renderer.geometryBuilds)
  }

  @Test fun disjointRunsWithIdenticalOuterBoundsMatchUncachedPixelsAfterZoom() {
    // At each clip the first and last blocks span the viewport. Only one middle block joins them.
    val points = InkPoints.Builder(4609)
    for (i in 0..4608) {
      val block = i / 512
      when {
        i % 512 != 256 -> points.add(1200f, 1200f, i)
        block == 0 || block == 8 -> points.add(10f, 10f, i)
        block in 2..5 -> points.add(20f + (block - 2) * 200f, 30f + (5 - block) * 200f, i)
        else -> points.add(1200f, 1200f, i)
      }
    }
    val strokes = listOf(PenStroke(id = "loop", brush = Brush.HIGHLIGHTER, points = points.buildOwned()))
    val uncached = NotebookInkRenderer(InkIndex(), cachePaths = false)
    for (zoom in listOf(1f, 1.5f)) for (i in 0..3) {
      val matrix = Matrix().apply {
        setScale(zoom, zoom)
        postTranslate(-200f * i * zoom, -200f * (3 - i) * zoom)
      }
      fun pixels(r: NotebookInkRenderer) = ColdTapeCases.pixels(96, 96) {
        r.drawSnapshot(it, strokes, matrix, false)
      }
      val actual = pixels(renderer)
      assertTrue(actual.any { it != 0 })
      assertArrayEquals(pixels(uncached), actual)
      index.visitMarkers { _, window ->
        assertEquals(listOf(0..512, (i + 2) * 512..(i + 3) * 512, 4096..4608), window.runs)
      }
    }
    assertEquals(4, renderer.geometryBuilds)
  }
}
