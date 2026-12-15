package dev.pampa.pampanotes.quaderno.ink

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Path
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.ThumbnailSources
import dev.pampa.pampanotes.quaderno.editor.renderPageThumbnail
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.PrintBudget
import dev.pampa.pampanotes.quaderno.output.PrintGraphics
import dev.pampa.pampanotes.quaderno.output.PrintSlice
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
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

  /** I comandi emessi da roughen con tutti i bit dei punti di controllo, senza appiattire le curve. */
  private class Outline : Path() {
    val bytes = ByteArrayOutputStream()
    private val data = DataOutputStream(bytes)

    override fun moveTo(x: Float, y: Float) {
      data.writeByte(0)
      data.writeFloat(x)
      data.writeFloat(y)
      super.moveTo(x, y)
    }

    override fun quadTo(x1: Float, y1: Float, x2: Float, y2: Float) {
      data.writeByte(1)
      data.writeFloat(x1)
      data.writeFloat(y1)
      data.writeFloat(x2)
      data.writeFloat(y2)
      super.quadTo(x1, y1, x2, y2)
    }

    override fun close() {
      data.writeByte(2)
      super.close()
    }
  }

  private fun exact(stroke: PenStroke, emitted: Int, pixels: Boolean = false) {
    val reference = Outline()
    val current = Outline()
    val stats = ColdDrawStats()
    TapeShape(optimize = false).build(stroke, reference)
    TapeShape().build(stroke, current, stats = stats)
    assertTrue(stroke.id, reference.bytes.size() > 0)
    assertEquals(stroke.id, reference.fillType, current.fillType)
    assertArrayEquals(stroke.id, reference.bytes.toByteArray(), current.bytes.toByteArray())
    assertEquals(stroke.id, emitted.toLong(), stats.emittedSegments)
    if (pixels) for (zoom in ColdTapeCases.zooms) {
      ColdTapeCases.compare(reference, current, zoom).check("${stroke.id} zoom=$zoom", exact = true)
    }
  }

  @Test fun all57S07OutlinesMatchEveryOriginalCommand() {
    val tapes = S07.page().strokes.filter { it.brush == Brush.TAPE }
    assertEquals(57, tapes.size)
    for (stroke in tapes) exact(stroke, 3, pixels = stroke === tapes.first())
  }

  private fun tape(id: String, xy: (Int) -> Pair<Float, Float>): PenStroke {
    val p = InkPoints.Builder(12)
    repeat(12) { i ->
      val (x, y) = xy(i)
      p.add(x, y, i)
    }
    return PenStroke(id = id, brush = Brush.TAPE, width = 16f, points = p.buildOwned())
  }

  @Test fun axisAlignedInBothDirectionsMatchesAtAllFourZooms() {
    for (stroke in listOf(
      tape("horizontal") { 20f + it * .5f to 50f },
      tape("vertical") { 50f to 20f + it * 2f },
    )) {
      exact(stroke, 3, pixels = true)
      exact(ColdTapeCases.reversed(stroke), 3, pixels = true)
    }
  }

  @Test fun curvedDiagonalBacktrackingTinyAndImpreciseStepsKeepTheOriginalSweep() {
    for (stroke in listOf(
      tape("curve") { 20f + it to if (it == 4) 50.0001f else 50f },
      tape("diagonal") { 20f + it to 50f + it },
      tape("back") { 20f + (if (it == 5) 3 else it) to 50f },
      tape("tiny") { 20f + .005f * it to 50f },
      tape("ulp") { 9_000_000f + it to 50f },
    )) exact(stroke, 11)
    val straight = tape("live") { 20f + it to 50f }
    val shape = Path()
    val stats = ColdDrawStats()
    TapeShape().build(straight, shape, live = true, stats = stats)
    val reference = Path()
    TapeShape(optimize = false).build(straight, reference, live = true)
    assertEquals(Path.FillType.WINDING, shape.fillType)
    assertEquals(0, stats.unions)
    assertArrayEquals(reference.approximate(.01f), shape.approximate(.01f), 0f)
  }

  @Test fun freehandKeepsCoverageAtAllFourZoomsInBothDirections() {
    for (width in listOf(16f, 24f)) {
      val stroke = ColdTapeCases.freehand(width)
      for (tape in listOf(stroke, ColdTapeCases.reversed(stroke))) {
        val old = Path()
        val path = Path()
        val stats = ColdDrawStats()
        TapeShape(optimize = false).build(tape, old)
        TapeShape().build(tape, path, stats = stats)
        assertEquals(239L, stats.inputSegments)
        assertEquals(239L, stats.emittedSegments)
        assertEquals(31, stats.unions)
        for (zoom in ColdTapeCases.zooms) {
          ColdTapeCases.compare(old, path, zoom).check("w=$width zoom=$zoom", exact = false)
        }
      }
    }
  }

  @Test fun splitsKeepTheLastAcceptedSampleAcrossRepeatedAndSubThresholdPoints() {
    val tape = ColdTapeCases.freehand(16f)
    val p = tape.points
    val dense = InkPoints.Builder(3 * p.size)
    repeat(p.size) { i ->
      dense.add(p.x(i), p.y(i), i)
      dense.add(p.x(i), p.y(i), i)
      dense.add(p.x(i) + .0005f, p.y(i), i)
    }
    val stats = ColdDrawStats()
    val a = Outline()
    val b = Outline()
    val shape = TapeShape()
    shape.build(tape, a)
    shape.build(tape.copy(points = dense.buildOwned()), b, stats = stats)
    assertEquals(239L, stats.inputSegments)
    assertEquals(31, stats.unions)
    assertArrayEquals(a.bytes.toByteArray(), b.bytes.toByteArray())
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
        ColdTapeCases.difference(expected, preview.pixels(), 160).check("miniatura", exact = false)
      } finally { preview.recycle() }
    } finally { sources.close() }

    val expected = ColdTapeCases.pixels(640, 160) { canvas ->
      canvas.scale(2f, 2f)
      TapeLook().draw(canvas, tape, original, tape.color)
    }
    PrintGraphics(media, "h", page, PrintBudget()).graphic(0f, 80f, InkLayer.TAPE) { bitmap ->
      assertEquals(640, bitmap.width)
      assertEquals(160, bitmap.height)
      ColdTapeCases.difference(expected, bitmap.pixels(), 640).check("stampa", exact = false)
    }
  }
}
