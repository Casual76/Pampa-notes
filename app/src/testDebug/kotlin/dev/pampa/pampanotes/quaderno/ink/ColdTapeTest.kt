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

  private fun compare(
    stroke: PenStroke, reference: Outline, production: Outline, label: String, legacy: Boolean,
    areaLimit: Boolean = true,
  ): Double {
    val identical = reference.identicalTo(production)
    var maxDelta = 0.0
    for (zoom in ColdTapeCases.zooms) {
      val name = "$label zoom=$zoom"
      val result = ColdTapeCases.coverage(stroke, reference, production, zoom)
      if (legacy && result.missedLegacy > 0) {
        // La UNION storica può perdere lo sweep. In quel caso prevale la copertura
        // e area e fascia, misurate contro un riferimento già rotto, si registrano soltanto.
        assertEquals(name, 0, result.missedSweep)
        println("QUADERNO_H $name missedLegacy=${result.missedLegacy} missedSweep=${result.missedSweep} " +
          "legacyAlpha=${result.oldArea} currentAlpha=${result.newArea} far=${result.far}")
      } else {
        // Su questo banco lo sweep è coperto per intero anche a parità di comandi.
        assertEquals(name, 0, result.missedSweep)
        result.assertRectangle(name, identicalToLegacy = identical, areaLimit = areaLimit)
        maxDelta = maxOf(maxDelta, 100.0 * abs(result.newArea - result.oldArea) / result.oldArea)
      }
    }
    return maxDelta
  }

  private fun assertLegacyCoverage(stroke: PenStroke, current: Outline, label: String) {
    val legacy = Outline().also { LegacyTapeShape().build(stroke, it) }
    compare(stroke, legacy, current, label, legacy = true)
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

  @Test fun coverageCountsEachPixelOnceAcrossTileBoundaries() {
    val stroke = ColdTapeCases.tape("tiles", 33) { 24.5f + 3971f * it / 32 to 54.5f }.copy(width = 25f)
    val path = Path().apply { addRect(10f, 40f, 4010f, 69f, Path.Direction.CW) }
    val result = ColdTapeCases.coverage(stroke, path, path, 1f)
    assertEquals(4000L * 29 * 255, result.oldArea)
    assertEquals(result.oldArea, result.newArea)
    assertEquals(0, result.missedSweep)
    result.assertRectangle(stroke.id, identicalToLegacy = true)
    val vertical = ColdTapeCases.tape("tiles-vertical", 33) { 54.5f to 24.5f + 3971f * it / 32 }.copy(width = 25f)
    val tall = Path().apply { addRect(40f, 10f, 69f, 4010f, Path.Direction.CW) }
    val down = ColdTapeCases.coverage(vertical, tall, tall, 1f)
    assertEquals(result, down)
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
    assertEquals(listOf(0, 16, 16), listOf(cross.missedLegacy, cross.missedSweep, cross.uncovered))
  }

  @Test fun rectangleMayOnlyMissWhatLottoGAlreadyMissesWithTheSameCommands() {
    val stroke = ColdTapeCases.tape("corner", 33) { 24.5f + 100f * it / 32 to 54.5f }.copy(width = 25f)
    // Lo sweep comincia a (12, 42). Al riferimento manca già il pixel d'angolo.
    fun path(width: Float, left: Float = 12f) = Path().apply {
      fillType = Path.FillType.EVEN_ODD
      addRect(10f, 40f, 139f, 69f, Path.Direction.CW)
      addRect(left, 42f, left + width, 43f, Path.Direction.CW)
    }
    val same = ColdTapeCases.coverage(stroke, path(1f), path(1f), 1f)
    assertEquals(listOf(1, 1, 0, 255), listOf(same.missedLegacy, same.missedSweep, same.uncovered, same.missedAlpha))
    same.assertRectangle("same", identicalToLegacy = true)
    assertThrows(AssertionError::class.java) { same.assertRectangle("same", identicalToLegacy = false) }
    // Il pixel perso è semitrasparente in G: lo ferma solo `uncovered`, non `lostOpaque` né la fascia.
    val worse = ColdTapeCases.coverage(stroke, path(1.5f), path(2f), 1f)
    assertEquals(listOf(1, 2, 1, 0, 0),
      listOf(worse.missedLegacy, worse.missedSweep, worse.uncovered, worse.lostOpaque, worse.far))
    assertThrows(AssertionError::class.java) { worse.assertRectangle("worse", identicalToLegacy = true) }
    // Stesso numero di pixel scoperti, ma in un altro punto.
    val moved = ColdTapeCases.coverage(stroke, path(1.5f), path(1f, left = 13f), 1f)
    assertEquals(listOf(1, 1, 1, 0, 0),
      listOf(moved.missedLegacy, moved.missedSweep, moved.uncovered, moved.lostOpaque, moved.far))
    assertThrows(AssertionError::class.java) { moved.assertRectangle("moved", identicalToLegacy = true) }
  }

  private fun test13() = ColdTapeCases.tape("test-13", 33) { i -> 50.5f + 46f * i / 32 to 50.375f }.copy(width = 11f)

  @Test fun test13BelowMinimumSpanKeepsLottoGCommandsInBothDirections() {
    historical(test13())
    historical(ColdTapeCases.reversed(test13()))
  }

  @Test fun unevenStepsCoverSweepOnBothAxesAndDirections() {
    for (width in listOf(10f, 16f, 32f)) {
      val stroke = ColdTapeCases.tape("uneven", 33) { i ->
        -3f * width + (i * i + i) * width / 128f to -50.5f
      }.copy(width = width)
      bothDirections(stroke)
      bothDirections(ColdTapeCases.vertical(stroke))
    }
  }

  @Test fun tinyEndStepsAboveMinMoveCoverSweepAtMinimumSpan() {
    for (width in listOf(10f, 11f, 16f, 32f)) {
      val span = maxOf(75f, 4f * width)
      val stroke = ColdTapeCases.tape("tiny-$width", 33) { i ->
        val offset = when (i) {
          0 -> 0f
          32 -> span
          else -> .00101f + (span - .00202f) * (i - 1) / 30
        }
        offset to 38_000f
      }.copy(width = width)
      bothDirections(stroke)
    }
  }

  @Test fun onlyInteriorStepsNeedLocalUlpMarginAfterDiscardingDuplicates() {
    for (vertical in listOf(false, true)) for (step in listOf(1, 16)) for (ulps in listOf(1, 17, 18)) {
      val label = "vertical=$vertical step=$step ulps=$ulps"
      val stroke = ColdTapeCases.tape(label, 35) { i ->
        // I duplicati non trasformano un estremo in un passo interno.
        val j = (i - 1).coerceIn(0, 32)
        val position = 38_000f + if (j == step) 3f * (j - 1) + ulps * Math.ulp(38_000f) else 3f * j
        if (vertical) 50f to position else position to 50f
      }
      for (sample in listOf(stroke, ColdTapeCases.reversed(stroke))) {
        if (step == 16 && ulps < 18) historical(sample, accepted = 32)
        else assertLegacyCoverage(sample, rectangle(sample, accepted = 32), label)
      }
    }
  }

  @Test fun interiorStepsTooFineForTheFixedAxisKeepLottoGCommands() {
    // In fondo a una nota lunga la UNION di G fallisce sui passi fitti rispetto alla ulp dell'asse fisso.
    fun tape(fixed: Float, step: Float, vertical: Boolean): PenStroke {
      var position = 50f
      return ColdTapeCases.tape("fixed-$fixed-$step-$vertical", 71) { i ->
        if (i > 0) position += if (i in 26..55) step else 3f
        if (vertical) fixed to position else position to fixed
      }.copy(width = 16f)
    }
    for (vertical in listOf(false, true)) {
      for (step in listOf(.0011f, .0155f)) {
        val fine = tape(37_500f, step, vertical)
        historical(fine)
        historical(ColdTapeCases.reversed(fine))
      }
      // Vicino all'origine gli stessi passi non danno problemi, e a 37.500 restano i passi Samsung da 1/32.
      bothDirections(tape(50f, .0011f, vertical))
      bothDirections(tape(37_500f, 1f / 32, vertical))
    }
  }

  @Test fun s60TinyInteriorStepsFallBackToLottoGInBothDirections() {
    for (stride in listOf(2.5f, 5f)) {
      val stroke = ColdTapeCases.tape("s-60", 33) { i ->
        val offset = when {
          i < 2 -> stride * i
          i <= 18 -> 2 * stride + (i - 2) / 32f
          else -> (i - 16) * stride
        }
        50.75f to 38_000f + offset
      }.copy(width = 10f)
      // L'originale misura 40. A 80 la sola guardia rimasta è sui passi interni.
      historical(stroke)
      historical(ColdTapeCases.reversed(stroke))
    }
  }

  @Test fun fuzz1206And3067AtWidth128CoverSweepDespiteExtraLegacyVertices() {
    // Coordinate Float del vecchio fuzz 0x507_0060, nel verso in cui chiamava G.
    val x = floatArrayOf(
      741.5656f, 698.9359f, 657.4145f, 618.7023f, 618.7012f, 618.7001f, 618.699f, 618.6979f,
      618.6968f, 618.6957f, 618.6946f, 618.6935f, 618.6924f, 618.6913f, 618.6902f, 618.6891f,
      618.688f, 618.6869f, 618.6858f, 618.6847f, 583.78534f, 538.6194f, 490.62122f, 446.56995f,
      404.55316f, 358.72705f, 317.8448f, 280.27148f, 244.61078f, 207.30411f, 163.35101f,
      125.6037f, 90.96187f, 50.168488f,
    )
    val y = floatArrayOf(
      50.77862f, 85.03905f, 132.29578f, 164.73747f, 203.61742f, 236.73589f, 276.27167f, 276.27277f,
      276.27386f, 276.27496f, 276.27606f, 276.27716f, 276.27826f, 276.27936f, 276.28046f,
      276.28156f, 276.28265f, 276.28375f, 314.0091f, 356.6616f, 397.47348f, 432.71198f,
      479.9951f, 516.00806f, 555.87067f, 592.204f, 633.1112f, 680.5562f, 728.2652f, 769.9957f,
      814.45435f, 860.12823f, 893.27045f,
    )
    for (stroke in listOf(
      ColdTapeCases.tape("fuzz-1206", x.size) { x[it] to 50.75f },
      ColdTapeCases.tape("fuzz-3067", y.size) { 50.75f to y[it] },
    )) {
      val wide = stroke.copy(width = 128f)
      assertLegacyCoverage(wide, rectangle(wide), wide.id)
    }
  }

  private fun fuzzTape(random: Random, case: Int, tapes: List<PenStroke>): PenStroke {
    val vertical = random.nextBoolean()
    if (case % 100 == 0) {
      // Un taglio su ciascun lato della soglia. Le code quasi intere sono
      // già coperte dai due casi fissi e costano secondi per la sola UNION di G.
      val tape = tapes[random.nextInt(tapes.size)]
      val cut = if (case % 200 == 0) 35.0 else 72.0
      return ColdTapeCases.erasedTail(tape, vertical, cut + random.nextDouble() * 10)
    }
    val skew = case % 100 == 1
    val wide = case % 100 == 2
    val width = when {
      wide -> if (case % 200 == 2) 128f else 64f
      skew -> if (case % 200 == 1) 16f else 32f
      else -> 10f + random.nextInt(9)
    }
    val start = when {
      skew -> if (random.nextBoolean()) 1_500f else 38_000f
      else -> listOf(-38_000f, 50f, 1_500f, 38_000f)[random.nextInt(4)]
    } + random.nextFloat()
    val fixed = if (random.nextBoolean()) 50.75f else 38_000f
    val length = maxOf(75f, 4f * width) + random.nextFloat() * width
    val ulp = Math.ulp(maxOf(abs(start), abs(start + length), fixed) + .58f * width)
    val short = when {
      skew -> 1..31
      case % 4 == 0 -> 1..1
      case % 4 == 1 -> 32..32
      else -> {
        val count = if (case % 16 == 3) 2 + random.nextInt(15) else 1 + random.nextInt(3)
        val first = 2 + random.nextInt(31 - count)
        first until first + count
      }
    }
    // In stress il passo coprimo 7 visita tutti i 23 valori da 18 a 40 ulp.
    val ulps = if (skew) 18 + (case / 100 * 7) % 23 else 1 + random.nextInt(40)
    val tiny = maxOf(.0011f, ulps * ulp)
    val normal = (length - short.count() * tiny) / (32 - short.count())
    var position = start
    return ColdTapeCases.tape("fuzz-$case", 33) { i ->
      if (i > 0) position += if (i in short) tiny else normal
      if (vertical) fixed to position else position to fixed
    }.copy(width = width)
  }

  @Test fun seededAxialFuzzChecksCoverageAndExactFallbacks() {
    val random = Random(0x507_0060L)
    val tapes = S07.page().strokes.filter { it.brush == Brush.TAPE }
    val cases = if (stress) 2_400 else 200
    val shape = TapeShape()
    val legacy = LegacyTapeShape()
    var rectangles = 0
    var identical = 0
    var maxDelta = 0.0
    repeat(cases) { case ->
      val tape = fuzzTape(random, case, tapes)
      val stroke = if (random.nextBoolean()) tape else ColdTapeCases.reversed(tape)
      val stats = ColdDrawStats()
      val reference = Outline().also { legacy.build(stroke, it) }
      val production = Outline().also { shape.build(stroke, it, stats = stats) }
      val label = "case=$case id=${stroke.id} w=${stroke.width} reverse=${stroke !== tape}"
      assertEquals(label, stroke.points.size - 1L, stats.inputSegments)
      if (stats.unions == 0) {
        assertEquals(label, 1L, stats.emittedSegments)
        if (reference.identicalTo(production)) identical++
        val start = RectangleStart.entries[rectangles++ % RectangleStart.entries.size]
        val canonical = compare(stroke, reference, production, label, legacy = true)
        val alternate = compareAlternative(stroke, production, start, label)
        maxDelta = maxOf(maxDelta, canonical, alternate)
      } else {
        assertEquals(label, 1, stats.unions)
        assertEquals(label, stats.inputSegments, stats.emittedSegments)
        ColdTapeCases.assertSamePath(label, reference, production)
      }
    }
    assertTrue(rectangles in 1 until cases)
    println("QUADERNO_H fuzz=$cases rectangles=$rectangles identical=$identical " +
      "fallback=${cases - rectangles} maxDeltaPercent=$maxDelta")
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

  private fun compareAlternative(
    stroke: PenStroke, production: Outline, start: RectangleStart, label: String, areaLimit: Boolean = true,
  ): Double {
    val shape = TapeShape().apply { rectangleForTest = start::draw }
    val alternative = rectangle(stroke, shape = shape)
    return compare(stroke, alternative, production, "$label start=$start", legacy = false,
      areaLimit = areaLimit)
  }

  private fun allStarts(stroke: PenStroke, production: Outline, areaLimit: Boolean = true) {
    val vertical = stroke.points.x(0) == stroke.points.x(1)
    val label = "id=${stroke.id} w=${stroke.width} vertical=$vertical"
    val maxDelta = RectangleStart.entries.maxOf { compareAlternative(stroke, production, it, label, areaLimit) }
    println("QUADERNO_H $label areaLimit=$areaLimit maxDeltaPercent=$maxDelta")
  }

  @Test fun alternativeRectangleStartsMeetAllCriteriaAtFourZooms() {
    val tapes = s07()
    val samples = listOf(tapes.first(), tapes.last()).flatMap { listOf(it, ColdTapeCases.vertical(it)) }
    for (stroke in samples) allStarts(stroke, rectangle(stroke))
    if (stress) {
      val wide = ColdTapeCases.tape("wide", 33) { 50.5f + 16f * it to 100.375f }.copy(width = 128f)
      allStarts(wide, rectangle(wide))
    }
  }

  @Test fun allNineStartsMeetAreaSweepAndBorderJustAboveMinimumSpan() {
    val widths = listOf(10f, 11f, 12f, 16f, 18.75f, 19f, 24f, 32f, 64f) +
      if (stress) listOf(128f, 256f, 512f, 1024f) else emptyList()
    for (stroke in widths.map(ColdTapeCases::nearMinimum)) allStarts(stroke, rectangle(stroke))
  }

  /** Vicino al minimo, su larghezze frazionarie, una partenza diversa sposta G da solo di oltre l'1% al 75%.
   * Dove H coincide con G non vi aggiunge niente e lo scarto si registra. Altrimenti resta il limite dell'1%. */
  @Test fun narrowTapesWhereLottoGItselfDependsOnTheStartAddNothingToLottoG() {
    for (stroke in ColdTapeCases.startSensitive()) {
      bothDirections(stroke)
      val production = rectangle(stroke)
      val identical = Outline().also { LegacyTapeShape().build(stroke, it) }.identicalTo(production)
      allStarts(stroke, production, areaLimit = !identical)
    }
  }

  @Test fun erasedS07EndsUseRectangleAndMeetAllCriteriaForEveryStart() {
    val bottom = S07.page().strokes.single { it.id == "s07-5432" }
    for (vertical in listOf(false, true)) {
      val stroke = ColdTapeCases.erasedTail(bottom, vertical, if (vertical) .875 else .9375)
      val p = stroke.points
      assertEquals(121, p.size)
      val firstStep = if (vertical) p.y(1) - p.y(0) else p.x(1) - p.x(0)
      assertEquals(if (vertical) .125f else .0625f, firstStep, 0f)
      val current = rectangle(stroke)
      assertLegacyCoverage(stroke, current, "erased vertical=$vertical")
      allStarts(stroke, current)
    }
  }

  @Test fun almostWidthAndBottomOfPageCoverSweepAtFourZooms() {
    val short = ColdTapeCases.almostWidth()
    val dense = ColdTapeCases.almostWidth(steps = 8)
    for (stroke in listOf(short, ColdTapeCases.reversed(short), dense, ColdTapeCases.reversed(dense))) {
      assertLegacyCoverage(stroke, historical(stroke), stroke.id)
    }
    bothDirections(ColdTapeCases.tape("bottom", 122) { 20f + it to 38_000f })
    bothDirections(ColdTapeCases.tape("vertical", 33) { 50f to 38_000f + it * 3f })
  }

  @Test fun handPageKeepsLottoGCommandsIncluding388And485() {
    for (stroke in s07(hand = true)) historical(stroke)
  }

  @Test fun unbalancedStepsCoverSweepAtOriginAndAfterTranslation() {
    val stroke = ColdTapeCases.tape("skew-775702", 33) { i ->
      (if (i < 32) .0011f * i else .0011f * 31 + 512f) to 0f
    }.copy(width = 128f)
    // A x=1500 gli stessi passi arrotondati valgono solo 9 ulp locali.
    historical(stroke.copy(points = stroke.points.translated(1_500f, 50f)))
    for ((x, y) in listOf(0f to 0f, 192f to 500f)) {
      val sample = stroke.copy(points = stroke.points.translated(x, y))
      val legacy = LegacyTapeShape()
      val before = Outline().also { legacy.build(sample, it) }
      val current = rectangle(sample)
      val label = "${sample.id} x=$x y=$y"
      // Non imporre a un'altra Skia la perdita osservata su SDK 34.
      val result = ColdTapeCases.coverage(sample, before, current, .75f)
      assertTrue(result.sweepPixels > 0)
      assertEquals(label, 0, result.missedSweep)
      if (result.missedLegacy == 0) result.assertRectangle(label, identicalToLegacy = false)
      println("QUADERNO_H $label zoom=0.75 unionOk=${legacy.unionResult != null} " +
        "missedLegacy=${result.missedLegacy} missedSweep=${result.missedSweep} " +
        "legacyAlpha=${result.oldArea} currentAlpha=${result.newArea} far=${result.far}")
    }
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
    val straight = ColdTapeCases.tape("straight", 33) { 20f + 3f * it to 50f }
    rectangle(straight.copy(width = TapeShape.MIN_WIDTH))
    for (stroke in listOf(
      straight.copy(width = TapeShape.MIN_WIDTH - .01f),
      ColdTapeCases.tape("dot", 1) { 20f to 50f },
      ColdTapeCases.tape("single", 2) { 20f + it to 50f },
      ColdTapeCases.tape("short", 32) { 20f + 3f * it to 50f },
      ColdTapeCases.tape("diagonal", 33) { 20f + it to 50f + it },
      ColdTapeCases.tape("back", 33) { 20f + (if (it == 5) 3 else it) to 50f },
      ColdTapeCases.tape("ulp", 33) { 20f + 3f * it to 9_000_000f },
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
    assertLegacyCoverage(inside, rectangle(inside), inside.id)
  }

  @Test fun denseShortTapesAndCoarseEndpointsKeepLottoGCommands() {
    for (stroke in listOf(
      ColdTapeCases.tape("a", 33) { 50f to 38_000f + .01f * it },
      ColdTapeCases.tape("a", 33) { 50f + .04f * it to 50f },
      ColdTapeCases.tape("below", 33) { 50f + 1.249f * it to 50f },
      // Solo l'estremo maggiore supera la soglia ULP per w = 10.
      ColdTapeCases.tape("far", 33) { 50f to 1_048_544f + 3f * it },
    )) {
      val thin = stroke.copy(width = 10f)
      historical(thin)
      historical(ColdTapeCases.reversed(thin))
    }
  }

  @Test fun minimumSpanDependsOnWidthAndAbsoluteLength() {
    for (width in listOf(10f, 16f, 24f)) {
      val minimum = maxOf(75f, 4f * width)
      fun tape(span: Float) = ColdTapeCases.tape("boundary-$width", 33) { 50f + span * it / 32 to 50f }
        .copy(width = width)
      historical(tape(minimum - .0625f))
      bothDirections(tape(minimum))
    }
  }

  @Test fun discardedSamplesCannotChangeAxisDirectionThresholdOrEndpoint() {
    for (count in listOf(32, 33)) {
      val tape = ColdTapeCases.tape("straight", count) { 20f + 3f * it to 50f }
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
