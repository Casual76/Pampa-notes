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
import kotlin.math.sin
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

  private fun historical(stroke: PenStroke, accepted: Int = stroke.points.size - 1): Outline {
    val reference = Outline().also { LegacyTapeShape().build(stroke, it) }
    val shape = TapeShape()
    val stats = ColdDrawStats()
    val current = Outline().also { shape.build(stroke, it, stats = stats) }
    val label = "${stroke.id} w=${stroke.width} n=$accepted"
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
      hand -> tapes.take(6) + tapes[55]
      else -> listOf(tapes.first(), tapes.last())
    }
  }

  private fun rectangle(stroke: PenStroke, accepted: Int = stroke.points.size - 1): Outline {
    val stats = ColdDrawStats()
    val shape = TapeShape()
    val path = Outline().also { shape.build(stroke, it, stats = stats) }
    assertEquals(stroke.id, accepted.toLong(), stats.inputSegments)
    assertEquals(stroke.id, 1L, stats.emittedSegments)
    assertEquals(stroke.id, 0, stats.unions)
    assertEquals(stroke.id, 0L, stats.unionNs)
    assertEquals(stroke.id, 1, shape.contours)
    assertEquals(stroke.id, Path.FillType.EVEN_ODD, path.fillType)
    return path
  }

  private fun bothDirections(stroke: PenStroke) {
    val forward = rectangle(stroke)
    val p = stroke.points
    val ends = InkPoints.Builder(2).apply {
      add(p.x(0), p.y(0), 0)
      add(p.x(p.size - 1), p.y(p.size - 1), 1)
    }.buildOwned()
    // Lo stesso seme sul rettangolo a due punti di G deve dare le stesse curve.
    val single = Outline().also { LegacyTapeShape().build(stroke.copy(points = ends), it) }
    assertArrayEquals(stroke.id, single.bytes.toByteArray(), forward.bytes.toByteArray())
    val reverse = ColdTapeCases.reversed(stroke)
    val backward = rectangle(reverse)
    ColdTapeCases.assertSamePath(stroke.id, forward, backward)
    for ((sample, path) in listOf(stroke to forward, reverse to backward)) {
      val legacy = Path().also { LegacyTapeShape().build(sample, it) }
      for (zoom in ColdTapeCases.zooms) {
        ColdTapeCases.coverage(sample, legacy, path, zoom)
          .assertRectangle("${stroke.id} horizontal=${p.y(0) == p.y(1)} reverse=${sample === reverse} zoom=$zoom")
      }
    }
  }

  @Test fun s07RectanglesCoverSweepAndMatchLegacyAreaAndBorderOnBothAxesAndDirections() {
    for (stroke in s07()) {
      bothDirections(stroke)
      val p = stroke.points
      val vertical = InkPoints.Builder(p.size)
      repeat(p.size) { i -> vertical.add(p.x(0), p.y(0) + (p.x(i) - p.x(0)), p.timeMs(i)) }
      bothDirections(stroke.copy(points = vertical.buildOwned()))
    }
  }

  @Test fun almostWidthAndBottomOfPageCoverSweepAtFourZooms() {
    val short = ColdTapeCases.almostWidth()
    val dense = ColdTapeCases.almostWidth(steps = 8)
    for (stroke in listOf(short, ColdTapeCases.reversed(short), dense, ColdTapeCases.reversed(dense))) {
      val current = historical(stroke)
      val legacy = Path().also { LegacyTapeShape().build(stroke, it) }
      for (zoom in ColdTapeCases.zooms) {
        ColdTapeCases.coverage(stroke, legacy, current, zoom).assertRectangle("${stroke.id} zoom=$zoom")
      }
    }
    bothDirections(ColdTapeCases.tape("bottom", 122) { 20f + it to 38_000f })
    bothDirections(ColdTapeCases.tape("vertical", 33) { 50f to 38_000f + it * 2f })
  }

  @Test fun handPageKeepsLottoGCommandsIncluding388And485() {
    for (stroke in s07(hand = true)) historical(stroke)
  }

  @Test fun recordLegacySkiaSweepLossOnHand388And485() {
    val tapes = s07(hand = true)
    for (id in listOf("s07-388", "s07-485")) {
      val stroke = tapes.single { it.id == id }
      val legacy = LegacyTapeShape()
      val path = Path().also { legacy.build(stroke, it) }
      val union = legacy.unionResult
      for (zoom in ColdTapeCases.zooms) {
        val result = ColdTapeCases.coverage(stroke, union ?: path, path, zoom)
        assertTrue(result.sweepPixels > 0)
        // La Skia nativa di Robolectric può perdere l'interno pur restituendo successo.
        // Registriamo anche il caso in cui una versione successiva lo conserva.
        println("QUADERNO_H legacy=$id zoom=$zoom unionOk=${union != null} sweep=${result.sweepPixels} " +
          "missedUnion=${if (union == null) "n/a" else result.missedLegacy} missedFinal=${result.missedSweep}")
      }
    }
  }

  private fun fragments(): List<PenStroke> {
    val page = NotePage(id = "hand", strokes = listOf(ColdTapeCases.freehand(16f)))
    val erased = InkEdits.erase(page, listOf(SheetPoint(148.0, 0.0), SheetPoint(148.0, 80.0)), 4f,
      highlighterOnly = false, wholeStroke = false, tapeOnly = true)
    assertEquals(2, erased.strokes.size)
    return erased.strokes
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

  @Test fun freehandBendsHolesAndErasedPiecesKeepLottoGCommands() {
    val hairpin = listOf(100f to 100f, 100f to 38200f, 130f to 38200f, 130f to 100f)
    val cases = listOf(
      ColdTapeCases.freehand(16f), ColdTapeCases.freehand(24f), ColdTapeCases.elbow(),
      ColdTapeCases.square(), ColdTapeCases.loop(), ColdTapeCases.eight(),
      ColdTapeCases.sine(), ColdTapeCases.bottom(), stackedHoles(),
      ColdTapeCases.polyline("hairpin", hairpin, steps = 16),
    ) + fragments()
    for (stroke in cases) {
      historical(stroke)
      historical(ColdTapeCases.reversed(stroke))
    }
  }

  @Test fun shortThinDiagonalReversingAndNearlyAxialTapesKeepLottoGCommands() {
    val straight = ColdTapeCases.tape("straight", 33) { 20f + 2f * it to 50f }
    rectangle(straight.copy(width = TapeShape.MIN_WIDTH))
    for (stroke in listOf(
      straight.copy(width = TapeShape.MIN_WIDTH - .01f),
      ColdTapeCases.tape("dot", 1) { 20f to 50f },
      ColdTapeCases.tape("single", 2) { 20f + it to 50f },
      ColdTapeCases.tape("short", 32) { 20f + 3f * it to 50f },
      ColdTapeCases.tape("diagonal", 33) { 20f + it to 50f + it },
      ColdTapeCases.tape("back", 33) { 20f + (if (it == 5) 3 else it) to 50f },
      ColdTapeCases.tape("ulp", 33) { 20f + 2f * it to 9_000_000f },
      ColdTapeCases.tape("drift", 33) { 20f + it to if (it == 31) 50.0001f else 50f },
      ColdTapeCases.tape("a", 33) { i -> 50f + 2 * i to (50 + .001 * sin(.036 * i)).toFloat() }.copy(width = 10.01f),
      ColdTapeCases.square(40f, "a").copy(width = 2f),
      ColdTapeCases.square(40f, "a").copy(width = 4f),
      ColdTapeCases.polyline("a", listOf(50f to 50f, 50.2f to 50f, 50.2f to 50.066667f), 1).copy(width = 2f),
    )) historical(stroke)
    historical(ColdTapeCases.tape("still", 50) { 20f to 50f }, accepted = 0)
  }

  @Test fun tapesBeyondRoughenBudgetKeepLottoGCommands() {
    // Confronto dei comandi senza rasterizzare decine di migliaia di unità.
    for (stroke in listOf(
      ColdTapeCases.tape("a", 33) { 50f to 50f + 1000f * it },
      ColdTapeCases.tape("a", 33) { 50f to 50f + 2000f * it }.copy(width = 10f),
      // A 144 unità per segmento si supera il margine, pur restando sotto 4096.
      ColdTapeCases.tape("margin", 33) { 50f + 144f * it to 50f },
    )) {
      historical(stroke)
      historical(ColdTapeCases.reversed(stroke))
    }
    rectangle(ColdTapeCases.tape("inside", 33) { 50f + 142f * it to 50f })
  }

  @Test fun denseShortTapesAndCoarseEndpointsKeepLottoGCommands() {
    for (stroke in listOf(
      ColdTapeCases.tape("a", 33) { 50f to 38_000f + .01f * it },
      ColdTapeCases.tape("a", 33) { 50f + .04f * it to 50f },
      ColdTapeCases.tape("below", 33) { 50f + 1.249f * it to 50f },
      // Solo l'estremo maggiore supera la soglia ULP per w = 10.
      ColdTapeCases.tape("far", 33) { 50f to 1_048_544f + 2f * it },
    )) {
      val thin = stroke.copy(width = 10f)
      historical(thin)
      historical(ColdTapeCases.reversed(thin))
    }
  }

  @Test fun fourWidthsCoverSweepAndMatchLegacyAreaAndBorder() {
    bothDirections(ColdTapeCases.tape("a", 33) { 50f + 1.25f * it to 50f }.copy(width = 10f))
    bothDirections(ColdTapeCases.tape("a", 33) { 50f to 38_000f + 1.25f * it }.copy(width = 10f))
  }

  @Test fun discardedSamplesCannotChangeAxisDirectionThresholdOrEndpoint() {
    for (count in listOf(32, 33)) {
      val tape = ColdTapeCases.tape("straight", count) { 20f + 2f * it to 50f }
      val p = tape.points
      val dense = InkPoints.Builder(3 * p.size)
      repeat(p.size) { i ->
        dense.add(p.x(i), p.y(i), i)
        dense.add(p.x(i), p.y(i), i)
        dense.add(p.x(i) - .0005f, p.y(i) + .0005f, i)
      }
      val noisy = tape.copy(points = dense.buildOwned())
      if (count == 32) {
        ColdTapeCases.assertSamePath(tape.id, historical(tape), historical(noisy, 31))
      } else {
        ColdTapeCases.assertSamePath(tape.id, rectangle(tape), rectangle(noisy, 32))
      }
    }
  }

  @Test fun liveTapesKeepLottoGCommandsWithoutUnion() {
    val shape = TapeShape()
    shape.build(strip(), Path()) // Un rettangolo EVEN_ODD non deve contaminare il disegno live.
    for (stroke in listOf(strip(), ColdTapeCases.freehand(16f), ColdTapeCases.almostWidth(),
      ColdTapeCases.tape("single", 2) { 20f + it to 50f })) {
      val stats = ColdDrawStats()
      val path = Path().also { shape.build(stroke, it, live = true, stats = stats) }
      val reference = Path().also { LegacyTapeShape().build(stroke, it, live = true) }
      assertEquals(0, stats.unions)
      assertEquals(reference.fillType, path.fillType)
      // Il live usa Path.set, quindi Outline non intercetta i comandi copiati.
      assertFalse(reference.isEmpty)
      assertArrayEquals(stroke.id, reference.approximate(.01f), path.approximate(.01f), 0f)
    }
  }

  private fun strip() = ColdTapeCases.tape("strip", 240) { 28f + it to 36f }

  @Test fun coveredAndRevealedRectangleUsesTheSamePathBelowAndAboveText() {
    val stroke = strip()
    val path = rectangle(stroke)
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

  @Test fun patternedInteriorsMatchLottoGAtEightTimesZoom() {
    val short = ColdTapeCases.tape("a", 33) { 50f + it to 50f }
    val long = ColdTapeCases.tape("a", 33) { 50f + 3f * it to 50f }
    rectangle(long)
    rectangle(long.copy(tape = TapeStyle(TapePattern.PLAIN)))
    fun checkInterior(tape: PenStroke) {
      val reference = Path().also { LegacyTapeShape().build(tape, it) }
      val current = historical(tape)
      // Ritaglio interno al corpo, incluso il pixel (521, 388) di STRIPES.
      fun crop(path: Path, cached: Boolean) = ColdTapeCases.pixels(192, 80) { canvas ->
        canvas.translate(-432f, -360f)
        canvas.scale(8f, 8f)
        TapeLook().draw(canvas, tape, path, tape.color, cache = if (cached) TapePatternCache() else null)
      }
      for (cached in listOf(false, true)) {
        val label = "${tape.tape} cached=$cached"
        val expected = crop(reference, cached)
        assertTrue(label, expected.any { it != tape.color })
        assertArrayEquals(label, expected, crop(current, cached))
      }
    }
    checkInterior(short.copy(tape = TapeStyle(TapePattern.STRIPES)))
    for (pattern in TapePattern.entries) {
      if (pattern != TapePattern.PLAIN) checkInterior(long.copy(tape = TapeStyle(pattern)))
    }
  }

  @Test fun fullCacheDrawsTransitionLikeLottoGAndKeptPiecesStillUsePictures() {
    val tape = strip().copy(tape = TapeStyle(TapePattern.CHECKS))
    val reference = Path().also { LegacyTapeShape().build(tape, it) }
    fun expected(cache: TapePatternCache?) = ColdTapeCases.pixels(320, 80) { canvas ->
      TapeLook().draw(canvas, tape, reference, tape.color, reveal = .5f, cache = cache)
    }
    val direct = expected(null)
    val recorded = expected(TapePatternCache())
    assertFalse(direct.contentEquals(recorded))
    val point = InkPoints.Builder().apply { add(10f, 20f, 0) }.build()
    val pens = List(4096) { PenStroke("p$it", Brush.MONOLINE, color = 0, points = point) }
    fun render(full: Boolean, kept: Boolean): IntArray {
      val renderer = NotebookInkRenderer()
      val matrix = Matrix()
      val strokes = if (full) pens + tape else listOf(tape)
      return ColdTapeCases.pixels(320, 80) { canvas ->
        // Prima occupiamo la LRU con le penne trasparenti, senza anticipare il nastro nella velatura.
        renderer.drawSnapshot(canvas, strokes, matrix, false, deferTape = true)
        renderer.foreground(canvas, matrix, false, uncovered = { .5f }, pieces = { if (kept) listOf(tape) else null })
      }
    }
    assertArrayEquals("LRU piena", direct, render(full = true, kept = false))
    assertArrayEquals("LRU libera", recorded, render(full = false, kept = false))
    assertArrayEquals("pezzi della gomma", recorded, render(full = true, kept = true))
  }

  private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

  @Test fun patternedRectangleMatchesThumbnailPrintPdfAndTapeCost() = runBlocking {
    val tape = strip().copy(tape = TapeStyle(TapePattern.DOTS))
    checkOutput(tape, historical(tape))
  }

  @Test fun plainRectangleMatchesThumbnailPrintPdfAndTapeCost() = runBlocking {
    val tape = strip()
    checkOutput(tape, rectangle(tape))
  }

  private suspend fun checkOutput(tape: PenStroke, original: Outline) {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val media = NotebookMedia(app, NotebookStore(folder.newFolder()))
    val page = NotePage(width = 320f, height = 80f, strokes = listOf(tape))
    val motifs = TapeLook().patternOperations(tape, original)
    if (tape.tape == null) assertEquals(0, motifs) else assertTrue(motifs > 0)
    val operations = original.curves * (if (motifs > 0) 3L else 2L) + motifs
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
