package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.PaperRenderer
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ColdDrawStatsTest {
  private fun crossing() = PenStroke(id = "long", brush = Brush.MONOLINE, points = InkPoints.Builder(1025).apply {
    repeat(1025) { add(10f, it.toFloat(), it) }
  }.buildOwned())

  @Test fun s07CountsSharedEndpointsOncePerBlockAndDoesNotReindexOnRedraw() {
    val strokes = S07.page().strokes
    val clip = Rect(0, 0, 1600, 2400)
    val stats = ColdDrawStats()
    val index = InkIndex().also { it.stats = stats }
    val checked = index.prepareSnapshot(strokes, clip)
    assertTrue(checked in 1 until S07.STROKES)
    assertEquals(4, index.visibleTapes().size)
    val visible = stats.visible
    val points = stats.points
    assertEquals(checked, index.prepareSnapshot(strokes, clip))
    assertEquals(1, index.rebuilds)
    assertEquals(S07.STROKES, stats.indexed)
    assertEquals(S07.STROKES + 8, stats.blocks)
    assertEquals(S07.SAMPLES + 8L, stats.samples)
    assertEquals(2 * checked, stats.candidates)
    assertEquals(2 * visible, stats.visible)
    assertEquals(2 * points, stats.points)
  }

  @Test fun recentWindowsAndFullAreStableAndScopedToEachStroke() {
    val stats = ColdDrawStats()
    val index = InkIndex().also { it.stats = stats }
    val a = crossing()
    val b = a.copy(id = "other", points = a.points.translated(5f, 0f))
    val strokes = listOf(a, b)
    fun visit(top: Int, bottom: Int): List<InkWindow> {
      val seen = mutableListOf<InkWindow>()
      index.visitSnapshot(strokes, Rect(0, top, 100, bottom)) { _, window -> seen.add(window) }
      return seen
    }
    val first = visit(0, 100)
    assertEquals(first[0].runs, first[1].runs)
    assertNotSame(first[0], first[1])
    val last = visit(800, 900)
    val full = visit(0, 1024)
    assertSame(index.fullWindow(a), full[0])
    assertSame(index.fullWindow(b), full[1])
    assertTrue(visit(2000, 2100).isEmpty())
    assertSame(first[0], visit(0, 100)[0])
    assertSame(last[1], visit(800, 900)[1])
    assertEquals(4, stats.newWindows)
    assertEquals(2, stats.indexed)
    assertEquals(4, stats.blocks)
    assertEquals(2052L, stats.samples)
    assertEquals(12, stats.candidates)
    assertEquals(10, stats.visible)
  }

  @Test fun returningToAPartialWindowHitsTheGeometryCache() {
    val stats = ColdDrawStats()
    val index = InkIndex().also { it.stats = stats }
    val renderer = NotebookInkRenderer(index, cachePaths = true)
    val strokes = listOf(crossing())
    ColdTapeCases.pixels(80, 80) { canvas ->
      for (y in listOf(0f, 800f, 2000f, 0f)) {
        renderer.drawSnapshot(canvas, strokes, Matrix().apply { setTranslate(0f, -y) }, false)
      }
    }
    assertEquals(2, renderer.geometryBuilds)
    assertEquals(2, stats.longBuilds)
    assertEquals(0, stats.ordinaryBuilds)
    assertEquals(2, stats.newWindows)
    assertEquals(2, stats.misses)
    assertEquals(1, stats.hits)
    assertEquals(3L * 513, stats.points)
  }

  @Test fun coldAndWarmDrawsCountGeometryTapeAndPaperOnlyWhenObserved() {
    val p = InkPoints.Builder(9).apply { repeat(9) { add(15f + it, 40f, it * 4) } }.buildOwned()
    val strokes = Brush.entries.map { PenStroke(id = it.name, brush = it, width = 8f, points = p) }
    val stats = ColdDrawStats()
    val index = InkIndex()
    assertNull(index.stats)
    val renderer = NotebookInkRenderer(index, cachePaths = true)
    val paper = PaperRenderer()
    val image = PageImage(id = "photo", asset = Asset("a".repeat(64), 100L, "image/png"),
      left = 5f, top = 5f, width = 20f, height = 30f)
    val page = NotePage(images = listOf(image, image.copy(id = "far", top = 500f)))
    ColdTapeCases.pixels(80, 80) { canvas ->
      index.stats = stats
      paper.stats = stats
      repeat(2) {
        paper.draw(canvas, page, Matrix(), false) { _, _ -> null }
        renderer.drawSnapshot(canvas, strokes, Matrix(), false, deferTape = true)
        renderer.foreground(canvas, Matrix(), false)
      }
      index.stats = null
      paper.stats = null
      paper.draw(canvas, page, Matrix(), false) { _, _ -> null }
      renderer.drawSnapshot(canvas, strokes, Matrix(), false)
    }
    val count = strokes.size
    assertEquals(count, stats.indexed)
    assertEquals(count, stats.blocks)
    assertEquals(count * 9L, stats.samples)
    assertEquals(count * 2, stats.candidates)
    assertEquals(count * 2, stats.visible)
    assertEquals(count * 18L, stats.points)
    // Al primo passaggio il rinvio cerca senza inserire, il primo piano ammette il nastro.
    assertEquals(count + 1, stats.hits)
    assertEquals(count + 1, stats.misses)
    assertEquals(0, stats.evictions)
    assertEquals(count - 1, stats.ordinaryBuilds)
    assertEquals(0, stats.longBuilds)
    assertArrayEquals(IntArray(count) { 1 }, stats.builds)
    assertEquals(8L, stats.inputSegments)
    // Nove punti in fila sono un pezzo solo: niente unione.
    assertEquals(1L, stats.emittedSegments)
    assertEquals(0, stats.unions)
    assertEquals(4, stats.photosExamined)
    assertEquals(2, stats.photosVisible)
    assertTrue(stats.geometryNs[Brush.TAPE.ordinal] >= stats.unionNs + stats.roughenNs)
    assertTrue(listOf(stats.indexNs, stats.queryNs, stats.cacheNs, stats.tapeRasterNs, stats.paperNs, stats.photoNs)
      .all { it >= 0L })
  }

  @Test fun deferredWashAndSelectedPhotosChargeTheCapturedObserver() {
    val stats = ColdDrawStats()
    val next = ColdDrawStats()
    val index = InkIndex().also { it.stats = stats }
    val renderer = NotebookInkRenderer(index, cachePaths = true)
    val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
    try {
      val canvas = object : Canvas(bitmap) {
        override fun drawPath(path: Path, paint: Paint) {
          index.stats = next
          ShadowSystemClock.advanceBy(Duration.ofMillis(1))
          super.drawPath(path, paint)
        }
      }
      // Nessun primo piano, qui il solo disegno del nastro è la velatura.
      renderer.drawSnapshot(canvas, listOf(ColdTapeCases.elbow()), Matrix(), false,
        deferTape = true, uncovered = { .5f })
      assertTrue(stats.tapeRasterNs > 0L)
      assertEquals(0L, next.tapeRasterNs)

      val paper = PaperRenderer().also { it.stats = stats }
      val image = PageImage(id = "photo", asset = Asset("a".repeat(64), 100L, "image/png"),
        left = 5f, top = 5f, width = 20f, height = 30f)
      val page = NotePage(images = listOf(image))
      paper.drawImages(canvas, page, page.images, Matrix(), null, false, { _, _ ->
        paper.stats = next
        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        null
      }, emptySet())
      assertEquals(1, stats.photosVisible)
      assertTrue(stats.photoNs > 0L)
      assertEquals(0L, next.photoNs)
    } finally { bitmap.recycle() }
  }

  @Test fun longTapesShareOneFullShapeAcrossClipsWashAndDeferredForeground() {
    val stats = ColdDrawStats()
    val index = InkIndex().also { it.stats = stats }
    val renderer = NotebookInkRenderer(index, cachePaths = true)
    val tape = crossing().copy(brush = Brush.TAPE, width = 16f)
    val strokes = listOf(tape)
    ColdTapeCases.pixels(80, 80) { canvas ->
      for (y in listOf(0f, 800f, 480f, 0f)) {
        val matrix = Matrix().apply { setTranslate(0f, -y) }
        renderer.drawSnapshot(canvas, strokes, matrix, false, deferTape = true, uncovered = { .5f })
        renderer.foreground(canvas, matrix, false, uncovered = { .5f })
        index.visitTapeShapes { _, key -> assertSame(index.fullWindow(tape), key) }
        assertEquals(tape.id, index.tapeAt(SheetPoint(10.0, y + 20.0), 0.0, emptySet()))
        if (y == 0f) assertNull(index.tapeAt(SheetPoint(10.0, 900.0), 0.0, emptySet()))
      }
    }
    assertEquals(1, renderer.tapeBuilds)
    assertEquals(1, stats.builds[Brush.TAPE.ordinal])
    assertEquals(1, stats.misses)
    assertEquals(11, stats.hits)
    assertEquals(3L * 513 + 1025, stats.points)
    assertEquals(1024L, stats.inputSegments)
  }

  @Test fun twoVisibleTapesOf140000PointsAreAdmittedByOutlineSize() {
    val stats = ColdDrawStats()
    val renderer = NotebookInkRenderer(InkIndex().also { it.stats = stats }, cachePaths = true)
    val strokes = listOf(20f, 60f).map { x ->
      val points = InkPoints.Builder(140_000)
      repeat(140_000) { points.add(x, it * .01f, it) }
      PenStroke(id = "long-$x", brush = Brush.TAPE, width = 16f, points = points.buildOwned())
    }
    ColdTapeCases.pixels(80, 80) { canvas ->
      for (y in listOf(0f, 0f, 1200f, 0f)) {
        renderer.drawSnapshot(canvas, strokes, Matrix().apply { setTranslate(0f, -y) }, false)
        assertEquals(2, renderer.tapeBuilds)
      }
    }
    assertEquals(2, stats.misses)
    assertEquals(6, stats.hits)
    assertEquals(0, stats.evictions)
    assertEquals(279_998L, stats.inputSegments)
    assertEquals(2L, stats.emittedSegments)
    assertEquals(0, stats.unions)
  }

  @Test fun observerIsCapturedBeforeVisitingStrokesAndPhotos() {
    val first = ColdDrawStats()
    val next = ColdDrawStats()
    val index = InkIndex().apply { stats = first }
    val renderer = NotebookInkRenderer(index, cachePaths = true)
    val strokes = listOf(crossing(), ColdTapeCases.elbow())
    val paper = PaperRenderer().apply { stats = first }
    val image = PageImage(id = "photo", asset = Asset("a".repeat(64), 100L, "image/png"),
      left = 5f, top = 5f, width = 20f, height = 30f)
    ColdTapeCases.pixels(120, 120) { canvas ->
      renderer.drawSnapshot(canvas, strokes, Matrix(), false, uncovered = { index.stats = next; 0f })
      paper.draw(canvas, NotePage(images = listOf(image, image.copy(id = "second"))), Matrix(), false) { _, _ ->
        paper.stats = next
        null
      }
    }
    assertEquals(2, first.misses)
    assertEquals(2, first.builds.sum())
    assertEquals(2, first.photosExamined)
    assertEquals(2, first.photosVisible)
    assertEquals(0, next.misses + next.hits + next.builds.sum() + next.photosExamined + next.photosVisible)
  }

  @Test fun movingPastTheShapeBudgetCountsAnEviction() {
    val stats = ColdDrawStats()
    val renderer = NotebookInkRenderer(InkIndex().also { it.stats = stats }, cachePaths = true)
    val point = InkPoints.Builder().apply { add(10f, 20f, 0) }.build()
    val strokes = List(4097) { i ->
      PenStroke(id = "p$i", brush = Brush.MONOLINE, points = if (i < 4096) point else point.translated(0f, 500f))
    }
    ColdTapeCases.pixels(80, 80) { canvas ->
      renderer.drawSnapshot(canvas, strokes, Matrix(), false)
      renderer.drawSnapshot(canvas, strokes, Matrix().apply { setTranslate(0f, -500f) }, false)
    }
    assertEquals(4097, stats.indexed)
    assertEquals(4097, stats.misses)
    assertEquals(1, stats.evictions)
  }
}
