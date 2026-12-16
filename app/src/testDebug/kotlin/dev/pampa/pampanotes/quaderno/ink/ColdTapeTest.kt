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
import java.util.Random
import kotlin.math.abs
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

  private fun rectangle(
    stroke: PenStroke, accepted: Int = stroke.points.size - 1, shape: TapeShape = TapeShape(),
  ): Outline {
    val stats = ColdDrawStats()
    val path = Outline().also { shape.build(stroke, it, stats = stats) }
    assertEquals(stroke.id, accepted.toLong(), stats.inputSegments)
    assertEquals(stroke.id, 1L, stats.emittedSegments)
    assertEquals(stroke.id, 0, stats.unions)
    assertEquals(stroke.id, 0L, stats.unionNs)
    assertEquals(stroke.id, 1, shape.contours)
    assertEquals(stroke.id, Path.FillType.EVEN_ODD, path.fillType)
    return path
  }

  private fun assertLegacyCoverage(stroke: PenStroke, current: Outline, label: String) {
    val legacy = Outline().also { LegacyTapeShape().build(stroke, it) }
    ColdTapeCases.assertSamePath(label, legacy, current)
    for (zoom in ColdTapeCases.zooms) {
      ColdTapeCases.coverage(stroke, legacy, current, zoom)
        .assertRectangle("$label zoom=$zoom", identicalToLegacy = true)
    }
  }

  private fun bothDirections(stroke: PenStroke) {
    val forward = rectangle(stroke)
    val p = stroke.points
    val reverse = ColdTapeCases.reversed(stroke)
    val backward = rectangle(reverse)
    ColdTapeCases.assertSamePath(stroke.id, forward, backward)
    for ((sample, path) in listOf(stroke to forward, reverse to backward)) {
      assertLegacyCoverage(sample, path, "${stroke.id} horizontal=${p.y(0) == p.y(1)} reverse=${sample === reverse}")
    }
  }

  @Test fun coverageDetectsPartialOpacityLossAndLimitsExtraMarginToCorners() {
    val stroke = ColdTapeCases.tape("edge", 33) { 24.5f + 100f * it / 32 to 54.5f }.copy(width = 25f)
    // Raggio espanso 14,5. Il bordo superiore è a y=40 e lo sweep comincia a y=42.
    val before = Path().apply { addRect(10f, 40f, 139f, 69f, Path.Direction.CW) }
    fun notch(x: Float): ColdTapeCases.Coverage {
      val after = Path(before).apply {
        fillType = Path.FillType.EVEN_ODD
        addRect(x, 40f, x + 3f, 42.5f, Path.Direction.CW)
      }
      return ColdTapeCases.coverage(stroke, before, after, 1f)
    }
    val side = notch(60f)
    assertEquals(0, side.missedSweep)
    assertTrue(side.lostOpaque > 0)
    assertTrue(side.far > 0)
    assertEquals(0, notch(10f).far)
  }

  private fun test13() = ColdTapeCases.tape("test-13", 33) { i -> 50.5f + 46f * i / 32 to 50.375f }.copy(width = 11f)

  @Test fun test13MatchesLottoGCommandsAndCoverageAtFourZooms() = bothDirections(test13())

  @Test fun unevenStepsKeepLottoGStartOnBothAxesAndDirections() {
    for (width in listOf(10f, 16f, 128f, 1024f)) for (vertical in listOf(false, true)) {
      val stroke = ColdTapeCases.tape("uneven", 33) { i ->
        val position = -3f * width + (i * i + i) * width / 256f
        if (vertical) -50.5f to position else position to -50.5f
      }.copy(width = width)
      for (sample in listOf(stroke, ColdTapeCases.reversed(stroke))) {
        val legacy = Outline().also { LegacyTapeShape().build(sample, it) }
        ColdTapeCases.assertSamePath("w=$width vertical=$vertical", legacy, rectangle(sample))
      }
    }
  }

  @Test fun tinyEndStepsAtFourWidthsCoverSweepAndMatchLegacyAreaAndBorder() {
    for (width in listOf(10f, 11f, 16f, 32f, 64f)) {
      val span = 4f * width
      val stroke = ColdTapeCases.tape("tiny-$width", 33) { i ->
        val offset = when (i) {
          0 -> 0f
          32 -> span
          else -> .002f + (span - .004f) * (i - 1) / 30
        }
        50f + offset to 50f
      }.copy(width = width)
      bothDirections(stroke)
    }
  }

  @Test fun everyAcceptedStepNeedsGlobalAndLocalUlpMarginsOnBothAxes() {
    for ((start, fixed) in listOf(0f to 38_000f, 38_000f to 50.75f, 1_500f to 5f)) {
      val threshold = if (start == 0f) 18 else 64
      for (vertical in listOf(false, true)) for (step in listOf(1, 16)) for (ulps in threshold - 1..threshold) {
        val label = "start=$start vertical=$vertical step=$step ulps=$ulps"
        val stroke = ColdTapeCases.tape(label, 35) { i ->
          // Un duplicato per estremo. Invertendo il tratto il primo passo diventa l'ultimo.
          val j = (i - 1).coerceIn(0, 32)
          val position = if (j == step) {
            start + 2f * (j - 1) + ulps * Math.ulp(maxOf(start, fixed))
          } else start + 2f * j
          if (vertical) fixed to position else position to fixed
        }
        for (sample in listOf(stroke, ColdTapeCases.reversed(stroke))) {
          if (ulps < threshold) historical(sample, accepted = 32) else {
            val legacy = Outline().also { LegacyTapeShape().build(sample, it) }
            ColdTapeCases.assertSamePath(label, legacy, rectangle(sample, accepted = 32))
          }
        }
      }
    }
  }

  @Test fun s60TinyInteriorStepsKeepLottoGCommandsAndCoverageInBothDirections() {
    val stroke = ColdTapeCases.tape("s-60", 33) { i ->
      val offset = when {
        i < 2 -> 2.5f * i
        i <= 18 -> 5f + (i - 2) / 32f
        else -> (i - 16) * 2.5f
      }
      50.75f to 38_000f + offset
    }.copy(width = 10f)
    for (sample in listOf(stroke, ColdTapeCases.reversed(stroke))) {
      assertLegacyCoverage(sample, historical(sample), "s-60 reverse=${sample !== stroke}")
    }
  }

  @Test fun seededAxialFuzzMatchesLottoGCommandsForRectanglesAndFallbacks() {
    val random = Random(0x507_0060L)
    val cases = if (stress) 4096 else 200
    val widths = floatArrayOf(10f, 11f, 16f, 32f, 64f, 128f)
    val origins = floatArrayOf(-38_000f, -1_500f, 50f, 1_500f, 38_000f)
    val legacy = LegacyTapeShape()
    val shape = TapeShape()
    var rectangles = 0
    repeat(cases) { case ->
      val width = widths[random.nextInt(widths.size)]
      val start = origins[random.nextInt(origins.size)] + random.nextFloat()
      val fixed = if (random.nextBoolean()) 50.75f else 38_000f
      val vertical = random.nextBoolean()
      val segments = 32 + random.nextInt(16)
      // Un passo corto a un estremo o una serie di passi corti fra giunzioni interne.
      val count = 1 + random.nextInt(16)
      val short = when (case % 4) {
        0 -> 1..1
        1 -> segments..segments
        else -> (2 + random.nextInt(segments - count - 1)).let { it until it + count }
      }
      // Varia i passi intorno a entrambe le soglie. Il Float può arrotondarli
      // ancora quando cambia l'esponente lungo il tratto.
      val ulps = (if (case % 3 == 2) 56 else 8) + random.nextInt(18)
      val tiny = maxOf(.0011f, ulps * Math.ulp(maxOf(abs(start), fixed)))
      var position = start
      val tape = ColdTapeCases.tape("fuzz-$case", segments + 1) { i ->
        if (i > 0) position += if (i in short) tiny else width * (.25f + random.nextFloat() / 8)
        if (vertical) fixed to position else position to fixed
      }.copy(width = width)
      val stroke = if (random.nextBoolean()) tape else ColdTapeCases.reversed(tape)
      val stats = ColdDrawStats()
      val reference = Outline().also { legacy.build(stroke, it) }
      val current = Outline().also { shape.build(stroke, it, stats = stats) }
      val rectangle = stats.unions == 0
      if (rectangle) rectangles++
      val label = "${stroke.id} w=$width start=$start fixed=$fixed vertical=$vertical short=$short tiny=$tiny rect=$rectangle"
      assertEquals(label, segments.toLong(), stats.inputSegments)
      assertEquals(label, if (rectangle) 1L else stats.inputSegments, stats.emittedSegments)
      ColdTapeCases.assertSamePath(label, reference, current)
    }
    assertTrue(rectangles in 1 until cases)
    println("QUADERNO_H fuzz=$cases rectangles=$rectangles fallback=${cases - rectangles}")
  }

  @Test fun s07RectanglesCoverSweepAndMatchLegacyAreaAndBorderOnBothAxesAndDirections() {
    for (stroke in s07()) {
      bothDirections(stroke)
      bothDirections(ColdTapeCases.vertical(stroke))
    }
  }

  private enum class RectangleStart(val corner: Int, val step: Int) {
    TL_CW(0, 1), TR_CW(1, 1), BR_CW(2, 1), BL_CW(3, 1),
    TL_CCW(0, -1), TR_CCW(1, -1), BR_CCW(2, -1), BL_CCW(3, -1),
    ADD_RECT(0, 0);

    fun draw(path: Path, left: Float, top: Float, right: Float, bottom: Float) {
      if (this == ADD_RECT) return path.addRect(left, top, right, bottom, Path.Direction.CW)
      val x = floatArrayOf(left, right, right, left)
      val y = floatArrayOf(top, top, bottom, bottom)
      path.moveTo(x[corner], y[corner])
      for (i in 1..4) {
        val vertex = (corner + i * step + 4) % 4
        path.lineTo(x[vertex], y[vertex])
      }
      path.close()
    }
  }

  @Test fun alternativeRectangleStartsCoverS07AndReportAreaAndBorderAtFourZooms() {
    val tapes = s07()
    val samples = listOf(tapes.first(), tapes.last()).flatMap { listOf(it, ColdTapeCases.vertical(it)) }
    val wide = ColdTapeCases.tape("wide", 33) { 50.5f + 16f * it to 100.375f }.copy(width = 128f)
    for (stroke in samples + listOf(test13(), wide)) {
      val legacy = Outline().also { LegacyTapeShape().build(stroke, it) }
      val vertical = stroke.points.x(0) == stroke.points.x(1)
      for (start in RectangleStart.entries) {
        val shape = TapeShape().apply { rectangleForTest = start::draw }
        val current = rectangle(stroke, shape = shape)
        for (zoom in ColdTapeCases.zooms) {
          val label = "start=$start id=${stroke.id} vertical=$vertical zoom=$zoom"
          with(ColdTapeCases.coverage(stroke, legacy, current, zoom)) {
            println("QUADERNO_H $label legacyAlpha=$oldArea currentAlpha=$newArea " +
              "far=$far lostOpaque=$lostOpaque missedSweep=$missedSweep")
            if (stroke in samples) assertRectangle(label, identicalToLegacy = false)
          }
        }
      }
    }
  }

  @Test fun almostWidthAndBottomOfPageCoverSweepAtFourZooms() {
    val short = ColdTapeCases.almostWidth()
    val dense = ColdTapeCases.almostWidth(steps = 8)
    for (stroke in listOf(short, ColdTapeCases.reversed(short), dense, ColdTapeCases.reversed(dense))) {
      assertLegacyCoverage(stroke, historical(stroke), stroke.id)
    }
    bothDirections(ColdTapeCases.tape("bottom", 122) { 20f + it to 38_000f })
    bothDirections(ColdTapeCases.tape("vertical", 33) { 50f to 38_000f + it * 2f })
  }

  @Test fun handPageKeepsLottoGCommandsIncluding388And485() {
    for (stroke in s07(hand = true)) historical(stroke)
  }

  @Test fun unbalancedStepsCoverSweepAndRecordLegacySkiaLoss() {
    // Con questo seme Skia su SDK 34 dichiara successo ma perde il tratto lungo.
    val stroke = ColdTapeCases.tape("skew-775702", 33) { i ->
      (if (i < 32) .0011f * i else .0011f * 31 + 512f) to 0f
    }.copy(width = 128f)
    val legacy = LegacyTapeShape()
    val before = Path().also { legacy.build(stroke, it) }
    val current = rectangle(stroke)
    val result = ColdTapeCases.coverage(stroke, before, current, .75f)
    assertTrue(result.sweepPixels > 0)
    assertEquals(0, result.missedSweep)
    // La perdita di G è diagnostica. Un'altra Skia può conservare lo sweep.
    println("QUADERNO_H legacy=${stroke.id} zoom=0.75 unionOk=${legacy.unionResult != null} " +
      "missedLegacy=${result.missedLegacy} missedSweep=${result.missedSweep} lostOpaque=${result.lostOpaque} " +
      "legacyAlpha=${result.oldArea} currentAlpha=${result.newArea}")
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
    val inside = ColdTapeCases.tape("inside", 33) { 50f + 142f * it to 50f }
    val legacy = Outline().also { LegacyTapeShape().build(inside, it) }
    ColdTapeCases.assertSamePath(inside.id, legacy, rectangle(inside))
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

  @Test fun rendererMatchesLottoGPatternedInteriorsAtEightTimesZoom() {
    val short = ColdTapeCases.tape("a", 33) { 50f + it to 50f }
    val long = ColdTapeCases.tape("a", 33) { 50f + 3f * it to 50f }
    rectangle(long)
    rectangle(long.copy(tape = TapeStyle(TapePattern.PLAIN)))
    fun checkInterior(tape: PenStroke) {
      val reference = Path().also { LegacyTapeShape().build(tape, it) }
      historical(tape)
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
    val tapes = List(3) { i -> ColdTapeCases.tape("t$i", 33) { 20f + 2f * it to 16f + 32f * i } }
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
        val reference = Path().also { LegacyTapeShape().build(tape, it) }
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
