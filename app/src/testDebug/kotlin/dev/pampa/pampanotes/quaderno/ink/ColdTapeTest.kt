package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.ThumbnailSources
import dev.pampa.pampanotes.quaderno.editor.renderPageThumbnail
import dev.pampa.pampanotes.quaderno.ink.ColdTapeCases.Outline
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.PrintBudget
import dev.pampa.pampanotes.quaderno.output.PrintGraphics
import dev.pampa.pampanotes.quaderno.output.PrintSlice
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ColdTapeTest {
  @get:Rule val folder = TemporaryFolder()

  private fun exact(
    stroke: PenStroke, emitted: Int, unions: Int? = null, pixels: Boolean = true, failAt: Int = 0,
    accepted: Int = stroke.points.size - 1,
  ): Outline {
    val reference = Outline()
    val current = Outline()
    val stats = ColdDrawStats()
    val full = TapeShape(optimize = false)
    val optimized = TapeShape(failUnionAt = failAt)
    full.build(stroke, reference)
    optimized.build(stroke, current, stats = stats)
    val label = "${stroke.id} w=${stroke.width} failAt=$failAt"
    ColdTapeCases.assertSamePath(label, reference, current)
    assertEquals(label, full.segments, optimized.segments)
    assertEquals(label, accepted.toLong(), stats.inputSegments)
    assertEquals(label, emitted.toLong(), stats.emittedSegments)
    if (unions != null) assertEquals(label, unions, stats.unions)
    if (pixels) for (zoom in ColdTapeCases.zooms) {
      ColdTapeCases.compare(reference, current, zoom).assertSamePixels("$label zoom=$zoom")
    }
    return current
  }

  private fun s07(): List<PenStroke> {
    val tapes = S07.page().strokes.filter { it.brush == Brush.TAPE }
    assertEquals(57, tapes.size)
    return if (System.getenv("PAMPA_QUADERNO_STRESS") == "1") tapes else listOf(tapes.first(), tapes.last())
  }

  @Test fun s07CanonicalCommandsMatchTheFullUnion() {
    for (stroke in s07()) exact(stroke, 3, 1)
  }

  @Test fun denseHandVariantMatchesTheFullUnionAtBothEndsOfThePage() {
    val tapes = ColdTapeCases.handPage(S07.page()).strokes.filter { it.brush == Brush.TAPE }
    assertEquals(listOf(120, 240, 360, 540), tapes.take(4).map { it.points.size })
    val cases = if (System.getenv("PAMPA_QUADERNO_STRESS") == "1") tapes else listOf(tapes[3], tapes[55])
    for (stroke in cases) exact(stroke, stroke.points.size - 1)
  }

  @Test fun canonicalOrderIgnoresSeamsDuplicatesNearCollinearityAndRingOrder() {
    fun Path.box(x: Float, y: Float, size: Float) {
      moveTo(x, y)
      lineTo(x, y + size)
      lineTo(x + size, y + size)
      lineTo(x + size, y)
      close()
    }
    val expected = Path().apply {
      box(0f, 0f, 100f)
      box(20f, 20f, 10f)
      box(60f, 20f, 10f)
    }
    val unordered = Path().apply {
      box(60f, 20f, 10f)
      moveTo(40f, .0001f)
      lineTo(100f, 0f)
      lineTo(100f, 100f)
      lineTo(100f, 100f)
      lineTo(0f, 100f)
      lineTo(0f, 50f)
      lineTo(0f, 0f)
      close()
      box(20f, 20f, 10f)
    }
    val actual = TapeContours.canonical(unordered, Path())
    assertEquals(Path.FillType.EVEN_ODD, actual.fillType)
    assertArrayEquals(expected.approximate(0f), actual.approximate(0f), 0f)
  }

  private fun hand() = listOf(16f, 24f).flatMap {
    val stroke = ColdTapeCases.freehand(it)
    listOf(stroke, ColdTapeCases.reversed(stroke))
  }

  private fun fragments(): List<PenStroke> {
    val page = NotePage(id = "hand", strokes = listOf(ColdTapeCases.freehand(16f)))
    val erased = InkEdits.erase(page, listOf(SheetPoint(148.0, 0.0), SheetPoint(148.0, 80.0)), 4f,
      highlighterOnly = false, wholeStroke = false, tapeOnly = true)
    assertEquals(2, erased.strokes.size)
    return erased.strokes
  }

  @Test fun freehandAndErasedPiecesMatchEveryCommandAndPixel() {
    for (stroke in hand()) exact(stroke, 239, 31)
    for (piece in fragments()) exact(piece, piece.points.size - 1)
  }

  private fun bends(): List<PenStroke> {
    fun polyline(id: String, vararg nodes: Pair<Int, Int>) = ColdTapeCases.tape(id, 33) { i ->
      val side = minOf(i / 8, 3)
      val t = (i - side * 8) / 8f
      val (x, y) = nodes[side]
      val (u, v) = nodes[side + 1]
      x + (u - x) * t to y + (v - y) * t
    }
    return listOf(
      ColdTapeCases.elbow(),
      ColdTapeCases.square(),
      polyline("loop", 20 to 40, 100 to 40, 100 to 120, 40 to 120, 40 to 20),
      polyline("eight", 40 to 40, 160 to 160, 40 to 160, 160 to 40, 40 to 40),
      polyline("flip", 30 to 30, 150 to 30, 70 to 30, 70 to 100, 70 to 50),
    )
  }

  @Test fun elbowSquareLoopCrossingAndReversalsMatchTheFullUnion() {
    for (stroke in bends()) {
      val path = exact(stroke, 32, 3)
      exact(ColdTapeCases.reversed(stroke), 32, 3)
      if (stroke.id == "square") {
        assertEquals(Path.FillType.EVEN_ODD, path.fillType)
        val pixels = ColdTapeCases.pixels(256, 256) { it.drawPath(path, Paint()) }
        assertEquals(0, pixels[136 * 256 + 136])
        assertEquals(255, pixels[56 * 256 + 136] ushr 24)
        val shape = TapeShape()
        shape.build(stroke, Path())
        assertEquals(shape.segments * 2L, TapeCost().operations(stroke))
      }
    }
  }

  private fun straight() = listOf(
    ColdTapeCases.tape("horizontal", 12) { 20f + it * .5f to 50f },
    ColdTapeCases.tape("vertical", 12) { 50f to 20f + it * 2f },
    ColdTapeCases.tape("tiny", 12) { 20f + .005f * it to 50f },
    ColdTapeCases.almostWidth(),
  )

  @Test fun axisAlignedInBothDirectionsMatchesAtAllFourZooms() {
    for (stroke in straight()) {
      exact(stroke, 3, 1)
      exact(ColdTapeCases.reversed(stroke), 3, 1)
    }
  }

  @Test fun smallBendsAndImpreciseStepsKeepTheFullSweepAndLiveSkipsTheUnion() {
    for (stroke in listOf(
      ColdTapeCases.tape("curve", 12) { 20f + it to if (it == 4) 50.0001f else 50f },
      ColdTapeCases.tape("diagonal", 12) { 20f + it to 50f + it },
      ColdTapeCases.tape("back", 12) { 20f + (if (it == 5) 3 else it) to 50f },
      ColdTapeCases.tape("ulp", 12) { 9_000_000f + it to 50f },
    )) exact(stroke, 11, pixels = false)
    val straight = ColdTapeCases.tape("live", 12) { 20f + it to 50f }
    val shape = Path()
    val stats = ColdDrawStats()
    TapeShape().build(straight, shape, live = true, stats = stats)
    val reference = Path()
    TapeShape(optimize = false).build(straight, reference, live = true)
    assertEquals(Path.FillType.WINDING, shape.fillType)
    assertEquals(0, stats.unions)
    assertArrayEquals(reference.approximate(.01f), shape.approximate(.01f), 0f)
  }

  @Test fun discardedSamplesCannotChangeAxisMonotonicityThresholdOrSplit() {
    fun check(tape: PenStroke, emitted: Int, unions: Int) {
      val p = tape.points
      val dense = InkPoints.Builder(3 * p.size)
      repeat(p.size) { i ->
        dense.add(p.x(i), p.y(i), i)
        dense.add(p.x(i), p.y(i), i)
        dense.add(p.x(i) - .0005f, p.y(i) + .0005f, i)
      }
      val clean = exact(tape, emitted, unions, pixels = false)
      val noisy = exact(tape.copy(points = dense.buildOwned()), emitted, unions, accepted = p.size - 1)
      ColdTapeCases.assertSamePath(tape.id, clean, noisy)
    }
    val straight = ColdTapeCases.tape("straight", 33) { 20f + it to 50f }
    // Un solo campione fuori asse in coda, scartato dal filtro e invisibile alla strategia.
    val tail = straight.points.copyForTail(1).apply { add(51.9995f, 50.0005f, 33) }.buildOwned()
    val clean = exact(straight, 3, 1)
    val noisy = exact(straight.copy(points = tail), 3, 1, accepted = 32)
    ColdTapeCases.assertSamePath(straight.id, clean, noisy)
    check(straight, 3, 1)
    check(ColdTapeCases.tape("below", 32) { 20f + it to 50f + it }, 31, 1)
    check(ColdTapeCases.elbow(), 32, 3)
    check(ColdTapeCases.freehand(16f), 239, 31)
  }

  @Test fun failedStraightLeafBranchAndRootRetryTheCompleteSweep() {
    exact(ColdTapeCases.almostWidth(), 4, unions = 2, failAt = 1)
    val stroke = ColdTapeCases.freehand(16f)
    for (k in listOf(1, 7, 31)) exact(stroke, 239, unions = k + 1, pixels = false, failAt = k)
  }

  /** La maschera deriva esclusivamente dal riempimento storico su trasparenza.
   * L'area è l'integrale dell'alpha, così un pixel di antialias pesa solo per la parte coperta. */
  private fun coverage(stroke: PenStroke) {
    val legacy = Path().also { LegacyTapeShape().build(stroke, it) }
    val current = Path().also { TapeShape().build(stroke, it) }
    val wave = (stroke.width * TapeShape.ROUGHNESS).coerceIn(TapeShape.MIN_ROUGHNESS, TapeShape.MAX_ROUGHNESS)
    for (zoom in ColdTapeCases.zooms) {
      val label = "${stroke.id} w=${stroke.width} zoom=$zoom"
      val mask = ColdTapeCases.compare(legacy, current, zoom)
      val radius = (wave + stroke.width * TapeShape.CORNER) * zoom + 1f
      val limit = ceil(radius).toInt()
      val width = mask.width
      val height = mask.before.size / width
      fun border(i: Int, alpha: Int): Boolean {
        if (alpha in 1..254) return true
        val x = i % width
        val y = i / width
        for (dy in -limit..limit) {
          if (y + dy !in 0 until height) continue
          for (dx in -limit..limit) {
            if (x + dx !in 0 until width || dx * dx + dy * dy > radius * radius) continue
            if (mask.before[i + dy * width + dx] ushr 24 != alpha) return true
          }
        }
        return false
      }
      var oldArea = 0L
      var newArea = 0L
      var far = 0
      var uncovered = 0
      for (i in mask.before.indices) {
        val old = mask.before[i] ushr 24
        val new = mask.after[i] ushr 24
        oldArea += old
        newArea += new
        if (mask.before[i] != mask.after[i] && !border(i, old)) {
          far++
          if (old > 0 && new == 0) uncovered++
        }
      }
      assertTrue("$label vuoto", oldArea > 0)
      assertEquals("$label scoperti lontano dal bordo", 0, uncovered)
      assertEquals("$label diversi lontano dal bordo", 0, far)
      assertTrue("$label area $oldArea → $newArea", abs(newArea - oldArea) * 100L <= oldArea)
    }
  }

  @Test fun legacyCoverageChangesOnlyAtTheEdgeAndByAtMostOnePercent() {
    for (stroke in s07() + hand() + bends() + straight() + fragments()) coverage(stroke)
  }

  @Test fun coveredAndRevealedTapeUseTheCanonicalPathBelowAndAboveText() {
    val stroke = ColdTapeCases.freehand(16f)
    val path = Path().also { TapeShape(optimize = false).build(stroke, it) }
    val renderer = NotebookInkRenderer()
    val strokes = listOf(stroke)
    val matrix = Matrix()
    val text = Paint().apply { color = 0xff224466.toInt() }
    for (reveal in listOf(0f, .5f, 1f)) {
      val expected = ColdTapeCases.pixels(320, 80) { canvas ->
        val look = TapeLook()
        look.drawUnder(canvas, path, stroke.color, reveal)
        canvas.drawRect(140f, 15f, 150f, 65f, text)
        look.draw(canvas, stroke, path, stroke.color, reveal, unit = 1f)
      }
      val actual = ColdTapeCases.pixels(320, 80) { canvas ->
        renderer.drawSnapshot(canvas, strokes, matrix, false, deferTape = true, uncovered = { reveal })
        canvas.drawRect(140f, 15f, 150f, 65f, text)
        renderer.foreground(canvas, matrix, false, uncovered = { reveal }, unit = 1f)
      }
      assertArrayEquals("reveal=$reveal", expected, actual)
      if (reveal == 0f) assertEquals(stroke.color, actual[36 * 320 + 145])
      if (reveal == 1f) assertEquals(text.color, actual[36 * 320 + 145])
    }
    assertEquals(1, renderer.tapeBuilds)
  }

  private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

  @Test fun patternedThumbnailPrintLayerAndBudgetUseTheSameOutline() = runBlocking {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val media = NotebookMedia(app, NotebookStore(folder.newFolder()))
    val tape = ColdTapeCases.freehand(16f).copy(tape = TapeStyle(TapePattern.DOTS))
    val page = NotePage(width = 320f, height = 80f, strokes = listOf(tape))
    val shape = TapeShape(optimize = false)
    val original = Path().also { shape.build(tape, it) }
    val motifs = TapeLook().patternOperations(tape, original)
    assertTrue(motifs > 0)
    val operations = shape.segments * 3L + motifs
    assertEquals(operations, TapeCost().operations(tape))
    val budget = PrintBudget()
    val plan = budget.plan(page.copy(text = PageText("a")), listOf(PrintSlice(0f, 80f, 320, 80)))
    val foreground = requireNotNull(plan.single().foreground)
    assertEquals(TapeCost.BASE_BYTES + operations * TapeCost.OPERATION_BYTES, foreground.vectorCost)
    budget.allocate(plan)
    assertFalse(foreground.rasterInk)

    val sources = ThumbnailSources("h", media)
    try {
      val preview = renderPageThumbnail(app, page, emptySet(), sources, 160)
      try {
        val expected = ColdTapeCases.pixels(160, 40) { canvas ->
          canvas.drawColor(page.paperTint.lightArgb)
          canvas.scale(.5f, .5f)
          TapeLook().draw(canvas, tape, original, tape.color, cache = TapePatternCache())
        }
        assertArrayEquals("miniatura", expected, preview.pixels())
      } finally { preview.recycle() }
    } finally { sources.close() }

    val expected = ColdTapeCases.pixels(640, 160) { canvas ->
      canvas.scale(2f, 2f)
      TapeLook().draw(canvas, tape, original, tape.color)
    }
    val graphics = PrintGraphics(media, "h", page, PrintBudget())
    val vector = Bitmap.createBitmap(640, 160, Bitmap.Config.ARGB_8888)
    try {
      graphics.drawTape(Canvas(vector).apply { scale(2f, 2f) }, foreground)
      assertArrayEquals("ramo vettoriale PDF", expected, vector.pixels())
    } finally { vector.recycle() }
    graphics.graphic(0f, 80f, InkLayer.TAPE) { bitmap ->
      assertEquals(640, bitmap.width)
      assertEquals(160, bitmap.height)
      assertArrayEquals("stampa", expected, bitmap.pixels())
    }
  }
}
