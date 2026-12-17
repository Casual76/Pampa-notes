package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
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
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class ColdTapeTest {
  @get:Rule val folder = TemporaryFolder()
  @get:Rule val name = TestName()

  private val stress = System.getenv("PAMPA_QUADERNO_STRESS") == "1"

  private fun build(stroke: PenStroke, stats: ColdDrawStats? = null): Outline =
    Outline().also { TapeShape().build(stroke, it, stats = stats) }

  /** Un tratto diritto diventa un passo solo, senza unione, e un rettangolo. */
  private fun rectangle(stroke: PenStroke): Outline {
    val stats = ColdDrawStats()
    val shape = TapeShape()
    val path = Outline().also { shape.build(stroke, it, stats = stats) }
    assertEquals(stroke.id, stroke.points.size - 1L, stats.inputSegments)
    assertEquals(stroke.id, 1L, stats.emittedSegments)
    assertEquals(stroke.id, 0, stats.unions)
    assertEquals(stroke.id, 1, shape.contours)
    assertEquals(stroke.id, Path.FillType.WINDING, path.fillType)
    return path
  }

  private var worstArea = 0.0
  private var worstShortfall = 0
  private var legacyShortfall = 0
  private var legacyLosses = 0

  /** Ai quattro zoom il percorso è coperto del tutto, e dove il Lotto G lo copriva area e interno sono i suoi. */
  private fun covers(stroke: PenStroke, path: Outline = build(stroke), maxAreaDelta: Double = 1.0) {
    val legacy = Path().also { LegacyTapeShape().build(stroke, it) }
    for (zoom in ColdTapeCases.zooms) {
      val result = ColdTapeCases.coverage(stroke, legacy, path, zoom)
      val label = "${stroke.id} w=${stroke.width} zoom=$zoom"
      result.assertCovers(label, ColdTapeCases.areaLimit(zoom, maxAreaDelta))
      assertEquals("$label velato", 0, result.shortfall)
      worstShortfall = maxOf(worstShortfall, result.shortfall)
      if (result.missedLegacy > 0) legacyLosses++ else {
        worstArea = maxOf(worstArea, abs(result.areaDelta))
        legacyShortfall = maxOf(legacyShortfall, result.legacyShortfall)
      }
    }
  }

  private fun bothDirections(stroke: PenStroke, maxAreaDelta: Double = 1.0) {
    covers(stroke, maxAreaDelta = maxAreaDelta)
    covers(ColdTapeCases.reversed(stroke), maxAreaDelta = maxAreaDelta)
  }

  @After fun report() {
    if (worstArea > 0) println("QUADERNO_I ${name.methodName} area=%.2f%% scoperto=$worstShortfall/255 (G $legacyShortfall) perditeDiG=$legacyLosses"
      .format(worstArea))
  }

  @Test fun coverageCountsLossesAndWhatLiesFarFromTheBorder() {
    val stroke = ColdTapeCases.tape("edge", 33) { 24.5f + 100f * it / 32 to 54.5f }.copy(width = 25f)
    // Raggio espanso 14,5. Il bordo superiore è a y=40 e lo sweep comincia a y=42.
    val before = Path().apply { addRect(10f, 40f, 139f, 69f, Path.Direction.CW) }
    fun notch(depth: Float) = ColdTapeCases.coverage(stroke, before, Path(before).apply {
      fillType = Path.FillType.EVEN_ODD
      addRect(60f, 40f, 63f, 40f + depth, Path.Direction.CW)
    }, 1f)
    with(notch(2f)) { assertEquals(listOf(0, 0, 0), listOf(missedSweep, shortfall, far)) }
    with(notch(2.5f)) { assertEquals(listOf(0, 127, 0), listOf(missedSweep, shortfall, far)) }
    val deep = notch(6f)
    assertEquals(12, deep.missedSweep)
    assertTrue(deep.far > 0)
    assertThrows(AssertionError::class.java) { deep.assertCovers("deep") }
  }

  @Test fun coverageCountsEachPixelOnceAcrossTileBoundaries() {
    val stroke = ColdTapeCases.tape("tiles", 33) { 24.5f + 3971f * it / 32 to 54.5f }.copy(width = 25f)
    val path = Path().apply { addRect(10f, 40f, 4010f, 69f, Path.Direction.CW) }
    val result = ColdTapeCases.coverage(stroke, path, path, 1f)
    assertEquals(4000L * 29 * 255, result.oldArea)
    assertEquals(result.oldArea, result.newArea)
    result.assertCovers(stroke.id)
    val vertical = ColdTapeCases.tape("tiles-vertical", 33) { 54.5f to 24.5f + 3971f * it / 32 }.copy(width = 25f)
    val tall = Path().apply { addRect(40f, 10f, 69f, 4010f, Path.Direction.CW) }
    assertEquals(result, ColdTapeCases.coverage(vertical, tall, tall, 1f))
    // Un foro 4 × 4 all'incrocio dei quattro tasselli da 3072 px, che partono da (8, 8).
    val corner = 3080f
    val square = ColdTapeCases.tape("tiles-cross", 33) { 24.5f + 3971f * it / 32 to 24.5f + 3971f * it / 32 }
      .copy(width = 25f)
    fun block(hole: Boolean) = Path().apply {
      fillType = Path.FillType.EVEN_ODD
      addRect(10f, 10f, 4010f, 4010f, Path.Direction.CW)
      if (hole) addRect(corner - 2f, corner - 2f, corner + 2f, corner + 2f, Path.Direction.CW)
    }
    val cross = ColdTapeCases.coverage(square, block(hole = false), block(hole = true), 1f)
    assertEquals(4000L * 4000 * 255, cross.oldArea)
    assertEquals(cross.oldArea - 16 * 255, cross.newArea)
    assertEquals(listOf(0, 16), listOf(cross.missedLegacy, cross.missedSweep))
  }

  private fun s07(hand: Boolean = false): List<PenStroke> {
    val page = S07.page()
    val tapes = (if (hand) ColdTapeCases.handPage(page) else page).strokes.filter { it.brush == Brush.TAPE }
    assertEquals(57, tapes.size)
    if (hand) assertEquals(listOf(120, 240, 360, 540), tapes.take(4).map { it.points.size })
    return tapes
  }

  @Test fun straightTapesAreOneRectangleOnBothAxesAndDirections() {
    val tapes = s07().let { if (stress) it else listOf(it.first(), it.last()) }
    val bottom = tapes.last()
    val samples = tapes + tapes.map(ColdTapeCases::vertical) +
      ColdTapeCases.erasedTail(bottom, vertical = false, cut = .9375) +
      ColdTapeCases.erasedTail(bottom, vertical = true, cut = .875) +
      listOf(10f, 16f, 32f).map { width ->
        ColdTapeCases.tape("uneven", 33) { i -> -3f * width + (i * i + i) * width / 128f to -50.5f }.copy(width = width)
      } +
      ColdTapeCases.tape("bottom", 122) { 20f + it to 38_000f } +
      ColdTapeCases.tape("vertical", 33) { 50f to 38_000f + it * 3f }
    for (stroke in samples) {
      val path = rectangle(stroke)
      val reverse = ColdTapeCases.reversed(stroke)
      ColdTapeCases.assertSamePath(stroke.id, path, rectangle(reverse))
      covers(stroke, path)
      covers(reverse, path)
    }
  }

  @Test fun shortAndNarrowTapesDependOnWhereTheWavesStartButStayCovered() {
    // Qui G stesso, al 75%, cambia area di oltre l'1% a seconda della sola partenza delle onde.
    val samples = ColdTapeCases.startSensitive() + listOf(10f, 11f, 16f, 18.75f, 24f, 64f).map(ColdTapeCases::nearMinimum) +
      ColdTapeCases.tape("test-13", 33) { i -> 50.5f + 46f * i / 32 to 50.375f }.copy(width = 11f)
    for (stroke in samples) {
      covers(stroke, rectangle(stroke), maxAreaDelta = 2.5)
      covers(ColdTapeCases.vertical(stroke), maxAreaDelta = 2.5)
    }
  }

  @Test fun duplicateAndTremblingSamplesDoNotChangeAStraightTape() {
    val tape = ColdTapeCases.tape("straight", 33) { 20f + 3f * it to 50f }
    val p = tape.points
    val dense = InkPoints.Builder(3 * p.size)
    repeat(p.size) { i ->
      dense.add(p.x(i), p.y(i), i)
      dense.add(p.x(i), p.y(i), i)
      if (i < p.size - 1) dense.add(p.x(i) - .0005f, p.y(i) + .0005f, i)
    }
    ColdTapeCases.assertSamePath(tape.id, rectangle(tape), rectangle(tape.copy(points = dense.buildOwned())))
  }

  @Test fun freehandBendsHolesAndErasedPiecesStayCovered() {
    val page = NotePage(id = "hand", strokes = listOf(ColdTapeCases.freehand(16f)))
    val erased = InkEdits.erase(page, listOf(SheetPoint(148.0, 0.0), SheetPoint(148.0, 80.0)), 4f,
      highlighterOnly = false, wholeStroke = false, tapeOnly = true)
    assertEquals(2, erased.strokes.size)
    for (stroke in listOf(
      ColdTapeCases.freehand(16f), ColdTapeCases.freehand(24f), ColdTapeCases.elbow(),
      ColdTapeCases.loop(), ColdTapeCases.eight(), ColdTapeCases.sine(), ColdTapeCases.bottom(),
      ColdTapeCases.almostWidth(), ColdTapeCases.almostWidth(steps = 8),
    ) + erased.strokes) bothDirections(stroke)
    bothDirections(ColdTapeCases.square(), maxAreaDelta = ColdTapeCases.RING_AREA)
    for (width in listOf(2f, 4f)) bothDirections(ColdTapeCases.square(40f, "a").copy(width = width), maxAreaDelta = 14.0)
  }

  @Test fun shortThinAndNearlyStraightTapesStayCovered() {
    for (stroke in listOf(
      ColdTapeCases.tape("dot", 1) { 20f to 50f },
      ColdTapeCases.tape("still", 50) { 20f to 50f },
      ColdTapeCases.tape("single", 2) { 20f + it to 50f },
      ColdTapeCases.tape("diagonal", 33) { 20f + it to 50f + it },
      ColdTapeCases.tape("back", 33) { 20f + (if (it == 5) 3 else it) to 50f },
      ColdTapeCases.tape("drift", 33) { 20f + it to if (it == 31) 50.0001f else 50f },
      ColdTapeCases.tape("a", 33) { i -> 50f + 2 * i to (50 + .001 * sin(.036 * i)).toFloat() }.copy(width = 10.01f),
      ColdTapeCases.tape("dense", 33) { 50f to 38_000f + .01f * it }.copy(width = 10f),
      ColdTapeCases.tape("skew", 33) { i -> (if (i < 32) .0011f * i else .0011f * 31 + 512f) to 0f }.copy(width = 128f),
    )) bothDirections(stroke, maxAreaDelta = 3.0)
    // Un punto di due unità: sono due o tre pixel, e le onde del bordo ne spostano un decimo.
    bothDirections(ColdTapeCases.polyline("a", listOf(50f to 50f, 50.2f to 50f, 50.2f to 50.066667f), 1).copy(width = 2f),
      maxAreaDelta = 15.0)
  }

  @Test fun handPageIsCoveredWhereLottoGLostHalfOfIt() {
    val tapes = s07(hand = true)
    val lost = tapes.filter { it.id in listOf("s07-388", "s07-485") }
    assertEquals(2, lost.size)
    for (stroke in if (stress) tapes else tapes.take(6) + tapes[55] + lost) {
      covers(stroke, maxAreaDelta = ColdTapeCases.HAND_AREA)
      val squares = Path().also {
        addSquareSweep(stroke.points, listOf(0 until stroke.points.size), stroke.width * (1 + 2 * TapeShape.EXPAND) / 2, it)
      }
      val edge = ColdTapeCases.coverage(stroke, squares, build(stroke), 3f).areaDelta
      assertTrue("${stroke.id} bordo $edge%", edge in 1.4..1.9)
    }
  }

  @Test fun closedRingsDownTheLongestNoteKeepTheirHoles() {
    val shape = TapeShape()
    shape.build(ColdTapeCases.stackedHoles(), Path())
    // G copriva il quarto buco: col tetto dei campioni esaurito lo lasciava fuori dal disegno.
    assertEquals(5, shape.contours)
    for ((stroke, contours) in listOf(ColdTapeCases.square() to 2, ColdTapeCases.loop() to 2, ColdTapeCases.eight() to 3)) {
      shape.build(stroke, Path())
      assertEquals(stroke.id, contours, shape.contours)
    }
  }

  /** Pagine intere coperte senza alzare la penna: coi campioni contati il bordo tagliava gli angoli di ogni ritorno. */
  @Test fun veryLongTapesKeepTheirCorners() {
    for ((rows, waves) in listOf(30 to true, 80 to false)) for (width in listOf(15f, 36f)) {
      val nodes = (0 until rows).flatMap { row ->
        val y = 30f + row * width * 1.5f
        if (row % 2 == 0) listOf(50f to y, 750f to y) else listOf(750f to y, 50f to y)
      }
      val stroke = ColdTapeCases.polyline("righe-$rows", nodes, steps = 3).copy(width = width)
      val shape = TapeShape()
      val path = Path().also { shape.build(stroke, it) }
      val squares = Path().also {
        addSquareSweep(stroke.points, listOf(0 until stroke.points.size), width * (1 + 2 * TapeShape.EXPAND) / 2, it)
      }
      val result = ColdTapeCases.coverage(stroke, squares, path, 1f)
      result.assertCovers("righe=$rows w=$width", 2.5)
      assertTrue("righe=$rows w=$width ${result.shortfall}", result.shortfall <= 24)
      // Oltre il tetto il bordo resta liscio, ma è quello giusto.
      if (width == 15f) assertEquals(waves, result.areaDelta > 0)
      assertTrue(shape.segments > 0)
    }
  }

  @Test fun liveTapesKeepLottoGCommandsWithoutUnion() {
    val shape = TapeShape()
    shape.build(strip(), Path()) // Un nastro posato non deve contaminare il disegno live.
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

  @Test fun rendererDrawsPatternsOnTheSameOutlineAtEightTimesZoom() {
    val short = ColdTapeCases.tape("a", 33) { 50f + it to 50f }
    val long = ColdTapeCases.tape("a", 33) { 50f + 3f * it to 50f }
    fun checkInterior(tape: PenStroke) {
      val reference = build(tape)
      // Ritaglio interno al corpo, incluso il pixel (521, 388) di STRIPES.
      val matrix = Matrix().apply {
        setScale(8f, 8f)
        postTranslate(-432f, -360f)
      }
      for (cached in listOf(false, true)) {
        val label = "${tape.tape} cached=$cached"
        val expected = ColdTapeCases.pixels(192, 80) { canvas ->
          canvas.concat(matrix)
          TapeLook().draw(canvas, tape, reference, tape.color, cache = if (cached) TapePatternCache() else null)
        }
        assertTrue(label, expected.any { it != tape.color })
        val renderer = NotebookInkRenderer(InkIndex(), cachePaths = cached)
        val strokes = listOf(tape)
        repeat(2) { frame ->
          val actual = ColdTapeCases.pixels(192, 80) { canvas ->
            renderer.drawSnapshot(canvas, strokes, matrix, false, deferTape = true)
            renderer.foreground(canvas, matrix, false)
          }
          assertArrayEquals("$label frame=$frame", expected, actual)
        }
        assertEquals(label, if (cached) 1 else 2, renderer.tapeBuilds)
      }
    }
    checkInterior(short.copy(tape = TapeStyle(TapePattern.STRIPES)))
    for (pattern in TapePattern.entries) {
      if (pattern != TapePattern.PLAIN) checkInterior(long.copy(tape = TapeStyle(pattern)))
    }
  }

  @Test fun fullCacheReusesRejectedTapePathWithoutChangingAdmittedTape() {
    val point = InkPoints.Builder().apply { add(10f, 20f, 0) }.build()
    val pens = List(4095) { PenStroke("p$it", Brush.MONOLINE, color = 0, points = point) }
    val tapes = List(3) { i -> ColdTapeCases.tape("t$i", 33) { 20f + 3f * it to 16f + 32f * i } }
    val strokes = pens + tapes
    val renderer = NotebookInkRenderer()
    val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
    try {
      val fills = mutableListOf<Path>()
      val canvas = object : Canvas(bitmap) {
        override fun drawPath(path: Path, paint: Paint) {
          if (paint.style == Paint.Style.FILL) fills.add(path)
          super.drawPath(path, paint)
        }
      }
      repeat(2) {
        bitmap.eraseColor(0)
        renderer.drawSnapshot(canvas, strokes, Matrix(), false)
        for (i in tapes.indices) assertEquals(tapes[i].color, bitmap.getPixel(50, 16 + 32 * i))
      }
      assertEquals(5, renderer.tapeBuilds)
      assertEquals(6, fills.size)
      assertNotSame(fills[0], fills[1])
      assertSame(fills[0], fills[3])
      for (i in listOf(2, 4, 5)) assertSame(fills[1], fills[i])
    } finally { bitmap.recycle() }
  }

  @Test fun fullCacheAndKeptPiecesMatchFreeCacheDuringFlowersAndChecksTransition() {
    val strip = ColdTapeCases.tape("strip", 33) { 28f + 7.5f * it to 36f }
    val tapes = listOf(TapePattern.FLOWERS, TapePattern.CHECKS).mapIndexed { i, pattern ->
      strip.copy(id = pattern.name, tape = TapeStyle(pattern), points = strip.points.translated(0f, 64f * i))
    }
    fun expected(record: Boolean) = ColdTapeCases.pixels(320, 128) { canvas ->
      for (tape in tapes) {
        val reference = build(tape)
        TapeLook().draw(canvas, tape, reference, tape.color, reveal = .5f,
          cache = if (record) TapePatternCache() else null)
      }
    }
    val direct = expected(record = false)
    val recorded = expected(record = true)
    for (i in tapes.indices) {
      val row = 320 * 64 * i
      assertTrue(tapes[i].id, (row until row + 320 * 64).any { direct[it] != recorded[it] })
    }
    val point = InkPoints.Builder().apply { add(10f, 20f, 0) }.build()
    val pens = List(4096) { PenStroke("p$it", Brush.MONOLINE, color = 0, points = point) }
    fun render(full: Boolean, kept: Boolean = false, cache: Boolean = true): IntArray {
      val renderer = NotebookInkRenderer(InkIndex(), cachePaths = cache)
      val matrix = Matrix()
      val strokes = if (full) pens + tapes else tapes
      fun draw(canvas: Canvas) {
        // Prima occupiamo la LRU con le penne trasparenti, senza anticipare il nastro nella velatura.
        renderer.drawSnapshot(canvas, strokes, matrix, false, deferTape = true)
        renderer.foreground(canvas, matrix, false, uncovered = { .5f }, pieces = { if (kept) listOf(it) else null })
      }
      val pixels = ColdTapeCases.pixels(320, 128, ::draw)
      // Riproduzione differita: al secondo rifiuto pendingTape è già stato riscritto per CHECKS.
      val frame = Picture()
      draw(frame.beginRecording(320, 128))
      frame.endRecording()
      assertArrayEquals("riproduzione full=$full kept=$kept cache=$cache", pixels,
        ColdTapeCases.pixels(320, 128) { it.drawPicture(frame) })
      assertEquals(if (!cache || full && !kept) 4 else 2, renderer.tapeBuilds)
      return pixels
    }
    val free = render(full = false)
    assertArrayEquals("LRU libera", recorded, free)
    assertArrayEquals("LRU piena", free, render(full = true))
    assertArrayEquals("pezzi della gomma", recorded, render(full = true, kept = true))
    assertArrayEquals("senza cache", direct, render(full = false, cache = false))
  }

  private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

  @Test fun patternedRectangleMatchesThumbnailPrintPdfAndTapeCost() = runBlocking {
    val tape = strip().copy(tape = TapeStyle(TapePattern.DOTS))
    checkOutput(tape, build(tape))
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
