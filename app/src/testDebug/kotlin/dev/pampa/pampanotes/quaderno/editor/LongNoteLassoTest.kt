package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Rect
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LongNoteLassoTest {
  private val tools = NotebookTools()

  private fun sheet(page: NotePage) = NotebookSheet(ApplicationProvider.getApplicationContext<Application>()).apply {
    bind(page, tools, dark = false, paginated = false)
    measure(MeasureSpec.makeMeasureSpec(800, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(1200, MeasureSpec.EXACTLY))
    layout(0, 0, 800, 1200)
  }

  private fun box(x: Double, y: Double, w: Double, h: Double) = listOf(
    SheetPoint(x, y), SheetPoint(x + w, y), SheetPoint(x + w, y + h), SheetPoint(x, y + h),
  )

  @Test fun hundredPolygonsMatchLinearSelectionAtEveryFilterAndBothModes() {
    val asset = Asset("a".repeat(64), 100, "image/png")
    val page = S07.page(List(S07.IMAGES) { i ->
      PageImage(id = "img-$i", asset = asset, left = 560f, top = 100f + i * 690f, width = 400f, height = 330f,
        rotation = i * 17f, locked = i % 7 == 0)
    })
    val sheet = sheet(page)
    val mask = page.strokes.associate { it.id to when (it.brush) {
      Brush.HIGHLIGHTER -> 2
      Brush.TAPE -> 4
      else -> 1
    } }
    val rng = Random(707)
    val zooms = listOf(.75, 1.0, 3.0, 8.0)
    repeat(100) { i ->
      val x = rng.nextDouble(100.0, 1450.0)
      val y = if (i == 0) 2400.0 else rng.nextDouble(100.0, 38000.0)
      sheet.restore(SheetPoint(x, y), zooms[i % zooms.size])
      val polygon = if (i == 0) box(650.0, 2250.0, 310.0, 300.0) else {
        val w = rng.nextDouble(10.0, 700.0) / sheet.transform!!.zoom
        val h = rng.nextDouble(10.0, 1300.0) / sheet.transform!!.zoom
        val corners = box(x - w / 2, y - h / 2, w, h)
        (if (i % 2 == 0) corners else corners + SheetPoint(x, y)).map { sheet.screenToPage(sheet.pageToScreen(it)) }
      }
      // Il primo rilascio precede il disegno. Poi una finestra volutamente più piccola del poligono.
      if (i > 0) sheet.inkIndex.prepareSnapshot(page.strokes, Rect(700, y.toInt(), 900, y.toInt() + 40))
      for (partial in listOf(false, true)) {
        // Un solo oracolo integrale per modalità: ogni filtro indipendente elimina soltanto la propria classe.
        val all = InkEdits.select(page, polygon, true, true, true, partial, true)
        for (flags in 0..15) {
          val options = tools.copy(lassoPens = flags and 1 != 0, lassoHighlighters = flags and 2 != 0,
            lassoTapes = flags and 4 != 0, lassoImages = flags and 8 != 0, lassoPartial = partial)
          val expected = all.filterTo(linkedSetOf()) { flags and (mask[it] ?: 8) != 0 }
          assertEquals("polygon=$i partial=$partial filters=$flags", expected, sheet.lasso(polygon, options))
        }
      }
    }
    assertTrue(sheet.strokesNear(700.0, 2350.0, 900.0, 2450.0).size < 50)
    assertEquals(1, sheet.inkIndex.rebuilds)
  }

  @Test fun crossingsSquareTipsAndUndoUseWholeCurrentStrokesEvenWithAStaleIndex() = runBlocking {
    fun line(id: String, brush: Brush, y: Float) = PenStroke(id = id, brush = brush, width = 30f,
      points = InkPoints.Builder(2).apply { add(400f, y, 0); add(900f, y, 4) }.buildOwned())
    val base = S07.page()
    val page = base.copy(strokes = base.strokes + listOf(line("through", Brush.MONOLINE, 2400f),
      line("tape-tip", Brush.TAPE, 2450f), line("marker-tip", Brush.HIGHLIGHTER, 2450f),
      line("round-tip", Brush.MONOLINE, 2450f)))
    val session = NotebookSession(NotebookDocument(pages = listOf(page))) { note, _ -> note }
    val sheet = sheet(page)
    val crossing = box(798.0, 2398.0, 4.0, 4.0)
    val corner = box(910.0, 2460.0, 2.0, 2.0)
    // Dall'estremo (900, 2450) la distanza minima è √(13² + 13²) > 15, ma entrambi gli assi restano entro 15.
    val squareOnly = box(913.0, 2463.0, 1.0, 1.0)
    fun compare() {
      for (polygon in listOf(crossing, corner, squareOnly)) {
        assertEquals(InkEdits.select(page, polygon, true, true, true, true), sheet.lasso(polygon, tools))
      }
      assertTrue(sheet.lasso(crossing, tools).containsAll(listOf("through", "cross-0")))
      assertTrue(sheet.lasso(corner, tools).containsAll(listOf("tape-tip", "marker-tip", "round-tip")))
      val tips = sheet.lasso(squareOnly, tools)
      assertTrue(tips.containsAll(listOf("tape-tip", "marker-tip")))
      assertFalse("round-tip" in tips)
    }
    compare()
    session.edit(page.copy(strokes = page.strokes.take(80)))
    sheet.bind(session.state.value.page, tools, false, false)
    sheet.inkIndex.prepareSnapshot(sheet.page.strokes, Rect(0, 0, 1600, 2400))
    session.undo()
    sheet.bind(session.state.value.page, tools, false, false)
    compare()
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }
}
