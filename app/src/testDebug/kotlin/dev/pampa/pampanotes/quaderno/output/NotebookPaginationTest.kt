package dev.pampa.pampanotes.quaderno.output

import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.*
import org.junit.Test

class NotebookPaginationTest {
  private val picture = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
    left = 20f, top = 820f, width = 240f, height = 100f)

  @Test fun conservaIlFormatoDellePagineEUsaA4PerLaStriscia() {
    val page = NotePage(width = 900f, height = 400f)
    assertEquals(listOf(PrintSlice(0f, 400f, 900, 400)), printSlices(page, paginated = true))
    assertEquals(listOf(PrintSlice(0f, 400f, 595, 842)), printSlices(page, paginated = false))
    assertEquals(1, printSlices(NotePage(), paginated = false).size)
    val slices = printSlices(NotePage(width = 1190f, height = 3368f, paper = Paper.GRID), paginated = false)
    assertEquals(listOf(1684f, 3368f), slices.map { it.bottom })
  }

  @Test fun arretraOltreFiguraRigaETrattoSenzaPerdereODuplicareSpazio() {
    val stroke = PenStroke(width = 4f, points = InkPoints.Builder().apply {
      add(10f, 810f, 0)
      add(20f, 790f, 1)
      add(30f, 810f, 2)
    }.build())
    val page = NotePage(width = 595f, height = 1777f, images = listOf(picture), strokes = listOf(stroke))
    // Give the first and last pages content, so they are not empty margins.
    val slices = printSlices(page, false, listOf(PrintBand(20f, 60f), PrintBand(800f, 830f), PrintBand(1740f, 1760f)))
    assertEquals(3, slices.size)
    assertEquals(790f - stroke.tipRadius(1), slices.first().bottom, .001f)
    assertEquals(0f, slices.first().top, 0f)
    assertEquals(page.height, slices.last().bottom, 0f)
    assertTrue(slices.all { it.bottom > it.top && it.bottom - it.top <= 842f })
    slices.zipWithNext().forEach { (a, b) -> assertEquals(a.bottom, b.top, 0f) }
  }

  @Test fun calcolaLingombroRuotatoIntornoAlCentro() {
    val rotated = picture.copy(top = 720f, width = 250f, height = 30f, rotation = 90f)
    val page = NotePage(width = 595f, height = 1300f, images = listOf(rotated))
    assertEquals(610f, printSlices(page, false, listOf(PrintBand(20f, 60f))).first().bottom, 0.001f)
    assertEquals(610f, printSlices(page, false).single().top, 0.001f)
  }

  @Test fun seUnaFiguraSuperaA4TagliaComunqueFraDueRighe() {
    val page = NotePage(width = 595f, height = 2100f, images = listOf(picture.copy(top = 0f, height = 2100f)))
    val lines = listOf(PrintBand(790f, 830f), PrintBand(830f, 870f), PrintBand(1660f, 1700f))
    assertEquals(listOf(830f, 1660f, 2100f), printSlices(page, false, lines).map { it.bottom })
  }

  @Test fun unaFiguraPiuAltaDiA4NonAggiungeUnaPrimaPaginaVuota() {
    val page = NotePage(width = 595f, height = 1600f, images = listOf(picture.copy(top = 10f, height = 1500f)))
    assertEquals(listOf(842f, 1600f), printSlices(page, false).map { it.bottom })
  }

  @Test fun rifiutaFormatiOLunghezzeEccessiviPrimaDiDisegnare() {
    val page = NotePage(width = 1f, height = 10_000_000f)
    assertThrows(IllegalArgumentException::class.java) { printSlices(page, true) }
    assertThrows(IllegalArgumentException::class.java) { printSlices(page, false) }
  }
}
