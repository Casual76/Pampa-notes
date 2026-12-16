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

  private val stress = System.getenv("PAMPA_QUADERNO_STRESS") == "1"

  private fun strategies(
    stroke: PenStroke, emitted: Int = stroke.points.size - 1, unions: Int? = null,
    commands: Boolean = false, failAt: Int = 0, accepted: Int = stroke.points.size - 1,
  ): Outline {
    val reference = Outline()
    val current = Outline()
    val stats = ColdDrawStats()
    val full = TapeShape(optimize = false)
    val optimized = TapeShape(failUnionAt = failAt)
    full.build(stroke, reference)
    optimized.build(stroke, current, stats = stats)
    val label = "${stroke.id} w=${stroke.width} failAt=$failAt"
    assertTrue("$label percorso completo", full.normalized)
    assertTrue("$label percorso ottimizzato", optimized.normalized)
    assertEquals(label, full.contours, optimized.contours)
    assertEquals(label, accepted.toLong(), stats.inputSegments)
    assertEquals(label, emitted.toLong(), stats.emittedSegments)
    if (unions != null) assertEquals(label, unions, stats.unions)
    if (commands) ColdTapeCases.assertSamePath(label, reference, current)
    for (zoom in ColdTapeCases.zooms) {
      ColdTapeCases.compare(reference, current, zoom).assertSamePixels("$label zoom=$zoom")
    }
    return current
  }

  private fun historical(stroke: PenStroke, accepted: Int = stroke.points.size - 1): Outline {
    val reference = Outline().also { LegacyTapeShape().build(stroke, it) }
    val shape = TapeShape()
    val stats = ColdDrawStats()
    val current = Outline().also { shape.build(stroke, it, stats = stats) }
    val label = "${stroke.id} w=${stroke.width} n=$accepted"
    assertFalse(label, shape.normalized)
    assertEquals(label, accepted.toLong(), stats.inputSegments)
    assertEquals(label, accepted.toLong(), stats.emittedSegments)
    assertEquals(label, if (accepted > 1) 1 else 0, stats.unions)
    ColdTapeCases.assertSamePath(label, reference, current)
    return current
  }

  private fun s07(hand: Boolean = false): List<PenStroke> {
    val page = S07.page()
    val tapes = (if (hand) ColdTapeCases.handPage(page) else page).strokes.filter { it.brush == Brush.TAPE }
    assertEquals(57, tapes.size)
    if (hand) assertEquals(listOf(120, 240, 360, 540), tapes.take(4).map { it.points.size })
    return when {
      stress -> tapes
      hand -> tapes.take(4) + tapes[55]
      else -> listOf(tapes.first(), tapes.last())
    }
  }

  @Test fun s07UsesOneRectangleAndMatchesFullUnionCommands() {
    for (stroke in s07()) strategies(stroke, 1, 0, commands = true)
  }

  @Test fun handPageUsesBalancedUnionAtEveryDensityAndAtTheBottom() {
    for (stroke in s07(hand = true)) {
      val unions = when (stroke.points.size) {
        120 -> 15
        240 -> 31
        360 -> 63
        540 -> 127
        else -> error("densità inattesa")
      }
      strategies(stroke, unions = unions)
    }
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

  @Test fun nearVerticesAcrossAFormerGridBoundaryMergeByDistance() {
    val left = 20.00006f
    val right = 20.00007f
    fun box(duplicate: Boolean) = Path().apply {
      moveTo(left, 0f)
      if (duplicate) lineTo(right, .00001f)
      lineTo(40f, 0f)
      lineTo(40f, 20f)
      lineTo(left, 20f)
      close()
    }
    val expected = TapeContours.canonical(box(false), Path())
    val actual = TapeContours.canonical(box(true), Path())
    assertArrayEquals(expected.approximate(0f), actual.approximate(0f), 0f)
  }

  @Test fun shallowArcCannotDriftBeyondTheChordTolerance() {
    val curve = Path().apply {
      moveTo(0f, 0f)
      for (i in 1..100) lineTo(i.toFloat(), i * (100 - i) * .000001f)
      lineTo(100f, 20f)
      lineTo(0f, 20f)
      close()
    }
    val polygon = TapeContours.canonical(curve, Path()).approximate(0f)
    assertTrue((polygon.indices step 3).any { polygon[it + 2] in .00225f..0.00251f })
  }

  @Test fun freehandAndErasedPiecesMatchFullUnionPixels() {
    for (stroke in hand()) strategies(stroke, unions = 31)
    for (piece in fragments()) strategies(piece)
  }

  private fun bends() = listOf(
    ColdTapeCases.elbow(), ColdTapeCases.square(), ColdTapeCases.loop(), ColdTapeCases.eight(),
    ColdTapeCases.polyline("flip", listOf(30f to 30f, 150f to 30f, 70f to 30f, 70f to 100f, 70f to 50f)),
    ColdTapeCases.sine(), ColdTapeCases.bottom(),
  )

  @Test fun bendsCrossingsSineAndBottomOfPageMatchPixelsAndContoursInBothDirections() {
    for (stroke in bends()) {
      val path = strategies(stroke, unions = 3)
      strategies(ColdTapeCases.reversed(stroke), unions = 3)
      if (stroke.id == "square") {
        assertEquals(Path.FillType.EVEN_ODD, path.fillType)
        val pixels = ColdTapeCases.pixels(256, 256) { it.drawPath(path, Paint()) }
        assertEquals(0, pixels[136 * 256 + 136])
        assertEquals(255, pixels[56 * 256 + 136] ushr 24)
        val shape = TapeShape()
        shape.build(stroke, Path())
        assertEquals(2, shape.contours)
        assertEquals(shape.segments * 2L, TapeCost().operations(stroke))
      }
    }
  }

  private fun straight() = listOf(
    ColdTapeCases.tape("horizontal", 33) { 20f + it * .5f to 50f },
    ColdTapeCases.tape("vertical", 33) { 50f to 20f + it * 2f },
    ColdTapeCases.almostWidth(steps = 8),
  )

  @Test fun almostWidthKeepsTheWholeVerticalStripInBothDirections() {
    val short = ColdTapeCases.almostWidth()
    for (stroke in listOf(short, ColdTapeCases.reversed(short))) {
      val current = historical(stroke)
      val legacy = Path().also { LegacyTapeShape().build(stroke, it) }
      for (zoom in ColdTapeCases.zooms) ColdTapeCases.assertCoverage(stroke, legacy, current, zoom)
    }
    for (stroke in straight()) {
      strategies(stroke, 1, 0, commands = true)
      strategies(ColdTapeCases.reversed(stroke), 1, 0, commands = true)
    }
  }

  @Test fun shortThinAndStationaryTapesKeepLottoGCommandsAndLiveSkipsUnion() {
    for (stroke in listOf(
      ColdTapeCases.tape("dot", 1) { 20f to 50f },
      ColdTapeCases.tape("single", 2) { 20f + it to 50f },
      ColdTapeCases.tape("curve", 12) { 20f + it to if (it == 4) 50.0001f else 50f },
      ColdTapeCases.tape("diagonal", 12) { 20f + it to 50f + it },
      ColdTapeCases.tape("back", 12) { 20f + (if (it == 5) 3 else it) to 50f },
      ColdTapeCases.tape("ulp", 12) { 9_000_000f + it to 50f },
      ColdTapeCases.square(40f, "a").copy(width = 2f),
      ColdTapeCases.square(40f, "a").copy(width = 4f),
      ColdTapeCases.polyline("a", listOf(50f to 50f, 50.2f to 50f, 50.2f to 50.066667f), 1).copy(width = 2f),
      ColdTapeCases.freehand(TapeShape.MIN_WIDTH - .01f),
    )) historical(stroke)
    historical(ColdTapeCases.tape("still", 50) { 20f to 50f }, accepted = 0)
    strategies(ColdTapeCases.freehand(TapeShape.MIN_WIDTH), unions = 31)
    val live = ColdTapeCases.freehand(16f)
    val stats = ColdDrawStats()
    val path = Path()
    TapeShape().build(live, path, live = true, stats = stats)
    val reference = Path()
    TapeShape(optimize = false).build(live, reference, live = true)
    assertEquals(Path.FillType.WINDING, path.fillType)
    assertEquals(0, stats.unions)
    assertArrayEquals(reference.approximate(.01f), path.approximate(.01f), 0f)
  }

  @Test fun perimeterGateReservesOneEighthBeforeResampling() {
    // w=16, r=9,28 e passo 2,56. Il limite cade a (3584 × 2,56 − 8r) / 2 = 4550,4.
    fun line(length: Float) = ColdTapeCases.tape("limit", 33) { 20f to 50f + it * length / 32f }
    val shape = TapeShape()
    shape.build(line(4550f), Path())
    assertTrue(shape.normalized)
    historical(line(4551f))
  }

  private fun stackedHoles(): PenStroke {
    var y = 100f
    val nodes = mutableListOf(100f to y)
    for (height in listOf(5400f, 5700f, 5800f, 5900f)) {
      nodes.addAll(listOf(400f to y, 400f to y + height, 100f to y + height, 100f to y, 100f to y + height))
      y += height
    }
    return ColdTapeCases.polyline("holes", nodes, steps = 2)
  }

  @Test fun roughenBudgetsPreserveFourthHoleAndLongHairpinCommands() {
    val nodes = listOf(100f to 100f, 100f to 38200f, 130f to 38200f, 130f to 100f)
    val holes = stackedHoles()
    val hairpin = ColdTapeCases.polyline("a", nodes, steps = 1)
    val dense = ColdTapeCases.polyline("a", nodes, steps = 16)
    for (stroke in listOf(holes, hairpin, dense)) {
      val path = historical(stroke)
      val legacy = Outline().also { LegacyTapeShape().build(stroke, it) }
      val x = if (stroke === holes) 250f else 97.8125f
      val y = if (stroke === holes) 19950f else 38198.3125f
      fun patch(shape: Path) = ColdTapeCases.pixels(64, 64) { canvas ->
        canvas.translate(32f - kotlin.math.floor(x * 8), 32f - kotlin.math.floor(y * 8))
        canvas.scale(8f, 8f)
        canvas.drawPath(shape, Paint(Paint.ANTI_ALIAS_FLAG))
      }
      val reference = patch(legacy)
      assertArrayEquals(reference, patch(path))
      if (stroke !== dense) assertTrue(stroke.id, reference[32 * 64 + 32] ushr 24 != 0)
      if (stress) for (zoom in ColdTapeCases.zooms) {
        ColdTapeCases.assertCoverage(stroke, legacy, path, zoom, checkSweep = false)
      }
    }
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
      val noisy = tape.copy(points = dense.buildOwned())
      if (p.size == 32) {
        ColdTapeCases.assertSamePath(tape.id, historical(tape), historical(noisy, 31))
      } else {
        ColdTapeCases.assertSamePath(tape.id, strategies(tape, emitted, unions),
          strategies(noisy, emitted, unions, accepted = p.size - 1))
      }
    }
    val straight = ColdTapeCases.tape("straight", 33) { 20f + it to 50f }
    val tail = straight.points.copyForTail(1).apply { add(51.9995f, 50.0005f, 33) }.buildOwned()
    ColdTapeCases.assertSamePath(straight.id, strategies(straight, 1, 0),
      strategies(straight.copy(points = tail), 1, 0, accepted = 32))
    check(straight, 1, 0)
    check(ColdTapeCases.tape("below", 32) { 20f + it to 50f + it }, 31, 1)
    check(ColdTapeCases.elbow(), 32, 3)
    check(ColdTapeCases.freehand(16f), 239, 31)
  }

  @Test fun failedLeafBranchAndRootRetryFullUnionAndDoubleFailureKeepsWinding() {
    val stroke = ColdTapeCases.freehand(16f)
    for (k in listOf(1, 7, 31)) strategies(stroke, unions = k + 1, commands = true, failAt = k)
    val elbow = ColdTapeCases.elbow()
    val path = Path()
    val stats = ColdDrawStats()
    val shape = TapeShape(failUnionAt = -1)
    shape.build(elbow, path, stats = stats)
    assertEquals(2, stats.unions)
    assertFalse(shape.normalized)
    assertEquals(Path.FillType.WINDING, path.fillType)
    assertEquals(32, shape.contours)
    val pixels = ColdTapeCases.pixels(128, 128) { it.drawPath(path, Paint()) }
    for (i in 0 until elbow.points.size) {
      assertEquals(255, pixels[elbow.points.y(i).toInt() * 128 + elbow.points.x(i).toInt()] ushr 24)
    }
  }

  @Test fun legacyAreaAndInteriorArePreservedAtFourZooms() {
    val cases = s07() + s07(hand = true) + hand() + bends() + straight() + fragments() +
      listOf(ColdTapeCases.freehand(TapeShape.MIN_WIDTH), ColdTapeCases.square(40f, "a"))
    for (stroke in cases) {
      val legacy = Path().also { LegacyTapeShape().build(stroke, it) }
      val shape = TapeShape()
      val current = Path().also { shape.build(stroke, it) }
      assertTrue(stroke.id, shape.normalized)
      for (zoom in ColdTapeCases.zooms) ColdTapeCases.assertCoverage(stroke, legacy, current, zoom)
    }
  }

  @Test fun squareLoopAndEightCoverTheHitAndEraserSweepAlsoAtWidthFour() {
    for (stroke in listOf(ColdTapeCases.square(), ColdTapeCases.loop(), ColdTapeCases.eight())) {
      val path = Path().also { TapeShape().build(stroke, it) }
      val sweep = Path()
      addSquareSweep(stroke.points, listOf(0 until stroke.points.size), stroke.width / 2f, sweep)
      val difference = Path()
      assertTrue(stroke.id, difference.op(sweep, path, Path.Op.DIFFERENCE))
      assertTrue(stroke.id, difference.isEmpty)
      val thin = stroke.copy(width = 4f)
      val legacy = Path().also { LegacyTapeShape().build(thin, it) }
      val current = historical(thin)
      for (zoom in ColdTapeCases.zooms) ColdTapeCases.assertCoverage(thin, legacy, current, zoom)
    }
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
