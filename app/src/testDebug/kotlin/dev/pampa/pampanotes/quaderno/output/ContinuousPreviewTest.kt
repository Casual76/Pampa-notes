package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.NotebookFormat
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.text.layoutFigures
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
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContinuousPreviewTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Context>()
  private val media by lazy { NotebookMedia(app, NotebookStore(folder.newFolder())) }

  private suspend fun preview(page: NotePage, policy: OversizedPolicy, manual: List<Float>? = null): ContinuousSheetInfo {
    val note = NotebookDocument(info = NoteInfo(id = "a4"), pages = listOf(page), paginated = false)
    val cuts = if (manual == null) emptyMap() else mapOf(breakKey("a4", page.id) to manual)
    val estimate = ExportPreflightAnalyzer.analyzeDocuments(app, media, listOf(note), NotebookFormat.PDF, cuts, policy)
    val sheet = estimate.continuousSheets.single()
    val text = PrintText(app, page)
    val actual = text.forPrint(page, false)
    assertEquals(actual.height, sheet.pageHeight, 0f)
    assertEquals(printSlices(actual, false, text.lines, manual.orEmpty(), policy), sheet.slices)
    assertEquals(manual, sheet.requested)
    assertEquals(sheet.slices.size, estimate.estimatedOutputPages)
    return sheet
  }

  @Test fun thePreviewUsesTheFullPrintedHeightAndRealBreaksAfterEachEdit() = runBlocking {
    val page = NotePage(text = PageText((1..120).joinToString("\n") { "Riga numero $it" }))
    val start = preview(page, OversizedPolicy.SPLIT)
    assertTrue(start.slices.size >= 3)
    assertTrue(start.pageHeight > page.height)
    for (policy in OversizedPolicy.entries) {
      val auto = start.autoBreaks
      val step = manualStep(start.a4Capacity)
      for (cuts in listOf(auto.drop(1), listOf(auto.first() / 2) + auto,
        listOf(auto.first() + step) + auto.drop(1), listOf(auto.first() - step) + auto.drop(1))) {
        val updated = preview(page, policy, cuts)
        assertTrue(cuts.all { forced -> updated.slices.any { it.bottom == forced } })
      }
    }
    assertEquals(1528f, page.height, 0f)
  }

  @Test fun aTallTableSplitsAtAnActualRowBoundaryOrFitsInOnePiece() = runBlocking {
    val title = (1..6).joinToString("\n") { "Titolo $it" }
    val grid = TextTable(offset = title.length, rows = List(45) { i -> listOf("Riga $i", "Colonna") })
    val page = NotePage(text = PageText(title + "\n\nDopo la tabella", tables = listOf(grid)))
    val text = PrintText(app, page)
    val table = text.lines.single { it.role == BandRole.TABLE }
    assertEquals(44, table.rows.size)
    val split = preview(page, OversizedPolicy.SPLIT)
    val inside = split.autoBreaks.filter { it > table.blockTop && it < table.bottom }
    assertTrue(inside.isNotEmpty())
    val layout = text.staticLayout
    val width = layout.width
    val body = app.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_regular)
    val bold = app.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_bold)
    val measured = TextTableRenderer.measure(grid, width, body, bold)
    val cells = grid.rows.indices.map { checkNotNull(TextTableRenderer.cellOf(layout, grid, measured, it, 0)) }
    val margin = (page.width - width) / 2f
    for (y in inside) assertTrue(cells.zipWithNext().any { (a, b) ->
      y >= a.clip.bottom + margin && y <= b.clip.top + margin
    })
    val fit = preview(page, OversizedPolicy.FIT_PAGE)
    val scaled = fit.slices.single { it.fitToPage }
    assertTrue(scaled.top <= table.blockTop && scaled.bottom >= table.bottom)
    val moved = fit.autoBreaks.toMutableList().apply { set(0, first() - manualStep(fit.a4Capacity)) }
    val shifted = preview(page, OversizedPolicy.FIT_PAGE, moved)
    assertTrue(shifted.slices.none { it.bottom - it.top < fit.a4Capacity * .1f && it.bottom < table.bottom })
  }

  @Test fun aTallInlinePhotographHasJustOneWarning() {
    val image = PageImage(asset = Asset("a".repeat(64), 100, "image/png"), left = 0f, top = 0f, width = 560f, height = 1680f)
    val page = NotePage(text = PageText("Titolo\n\nDopo", figures = listOf(TextFigure(7, 1704, image.id))),
      images = listOf(image)).layoutFigures(app, false)
    val text = PrintText(app, page)
    val elements = findOversizedElements("n", text.forPrint(page, false), false, text.lines)
    assertEquals(listOf(OversizedKind.IMAGE), elements.map { it.kind })
  }

  @Test fun markedSpacesAreVisibleContentAtEitherEndOfALesson() {
    val space = " ".repeat(24)
    val gap = "\n".repeat(49)
    for (value in listOf(space + gap + "Prima", "Prima" + gap + space)) {
      val start = value.indexOf(space)
      for (style in listOf(TextStyle(highlight = Color.RED), TextStyle(underline = true, color = Color.RED),
        TextStyle(strike = true, color = Color.RED))) {
        val page = NotePage(height = 2400f, text = PageText(value, spans = listOf(TextSpan(start, start + space.length, style))))
        val text = PrintText(app, page)
        val slices = printSlices(page, false, text.lines)
        assertEquals(2, slices.size)
        val part = if (start == 0) slices.first() else slices.last()
        val bitmap = Bitmap.createBitmap(1080, 1529, Bitmap.Config.ARGB_8888)
        try {
          bitmap.eraseColor(Color.WHITE)
          val canvas = Canvas(bitmap)
          canvas.translate(0f, -part.top)
          canvas.clipRect(0f, part.top, page.width, part.bottom)
          text.draw(canvas)
          val data = IntArray(bitmap.width * bitmap.height)
          bitmap.getPixels(data, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
          assertTrue("No coloured spaces for $style", data.any { Color.red(it) > 160 && Color.green(it) < 225 })
        } finally { bitmap.recycle() }
      }
    }
  }

  @Test fun balancingBeforeAManualBreakCannotCutAnOtherwiseFittingTable() = runBlocking {
    val table = TextTable(offset = 0, rows = List(23) { listOf("Agjpq R$it", "Colonna") })
    val page = NotePage(height = 2500f, text = PageText("\nDopo", tables = listOf(table)))
    val actual = PrintText(app, page).lines.single { it.role == BandRole.TABLE }
    val capacity = a4Capacity(page.width)
    assertTrue(actual.bottom <= capacity)
    val manual = capacity + 2 * manualStep(capacity)
    val sheet = preview(page, OversizedPolicy.SPLIT, listOf(manual))
    assertTrue(sheet.slices.any { it.bottom == manual })
    assertTrue(sheet.slices.any { it.top <= actual.blockTop && it.bottom >= actual.bottom })
  }

  @Test fun eachPrintPassReadsTheLongListOfStrokesOnlyOnce() = runBlocking {
    val ink = List(480) { i -> PenStroke(brush = Brush.MONOLINE, width = 8f,
      points = InkPoints.Builder().apply {
        add(300f, 60f + 48f * i, 0)
        add(900f, 60f + 48f * i, 30)
      }.build())
    }
    var reads = 0
    val strokes = object : AbstractList<PenStroke>() {
      override val size get() = ink.size
      override fun get(index: Int): PenStroke = ink[index].also { reads++ }
    }
    val page = NotePage(height = 24000f, strokes = strokes)
    val slices = printSlices(page, false)
    assertTrue(slices.size >= 15)
    val budget = PrintBudget()
    budget.include(page, true)
    reads = 0
    val layers = budget.plan(page, slices)
    val measured = reads
    budget.allocate(layers)
    val graphics = PrintGraphics(media, "a4", page, budget)
    val bitmap = Bitmap.createBitmap(270, 383, Bitmap.Config.ARGB_8888)
    reads = 0
    try {
      for (layer in layers) {
        bitmap.eraseColor(Color.WHITE)
        val canvas = Canvas(bitmap)
        canvas.scale(.25f, .25f)
        canvas.translate(0f, -layer.slice.top)
        canvas.clipRect(0f, layer.slice.top, page.width, layer.slice.bottom)
        graphics.drawPdf(canvas, layer)
        assertTrue("No ink in " + layer.slice, (0 until bitmap.height).any { Color.red(bitmap.getPixel(110, it)) < 128 })
      }
    } finally { bitmap.recycle() }
    assertEquals("Strokes read by preflight", ink.size, measured)
    assertEquals("Strokes read by renderer", ink.size, reads)
  }

  @Test fun onlyPaintedCharactersExtendThePrintableText() {
    val mark = TextStyle(highlight = Color.RED, underline = true)
    for (tail in listOf("\n".repeat(49), "\n".repeat(33000), "\n".repeat(49) + "\t".repeat(12),
      "\n".repeat(49) + "\u200b\u200d\u00ad\uFEFF")) {
      val value = "Prima" + tail
      val page = NotePage(text = PageText(value, spans = listOf(TextSpan(0, value.length, mark))))
      val layout = PrintText(app, page)
      assertEquals(1, layout.lines.size)
      assertSame(page, layout.forPrint(page, true))
      val growing = page.copy(height = 2400f)
      assertEquals(1, printSlices(growing, false, layout.lines).size)
    }
  }

  @Test fun theHighlightOnCarriageReturnsRemainsOnTheSecondPage() {
    val value = "Prima" + "\r\n".repeat(60)
    val style = TextStyle(highlight = Color.RED, underline = true)
    val page = NotePage(height = 2600f, text = PageText(value, spans = listOf(TextSpan(0, value.length, style))))
    val layout = PrintText(app, page)
    val parts = printSlices(page, false, layout.lines)
    assertEquals(2, parts.size)
    val bitmap = Bitmap.createBitmap(1080, 2600, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(bitmap)
      val row = IntArray(bitmap.width)
      fun lowerInk(): Int {
        var count = 0
        for (y in 1530 until bitmap.height) {
          bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
          count += row.count { it == Color.RED }
        }
        return count
      }
      bitmap.eraseColor(Color.WHITE)
      layout.draw(canvas)
      val reference = lowerInk()
      assertTrue(reference > 0)
      bitmap.eraseColor(Color.WHITE)
      for (part in parts) {
        val token = canvas.save()
        canvas.clipRect(0f, part.top, page.width, part.bottom)
        layout.draw(canvas)
        canvas.restoreToCount(token)
      }
      assertEquals(reference, lowerInk())
    } finally { bitmap.recycle() }
  }
}
