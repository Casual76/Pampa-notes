package dev.pampa.pampanotes.core.quaderno.input

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SheetTransformTest {

  // La porzione libera della finestra, esclusi pannello, barra e tastiera.
  private val viewport = Viewport(widthPx = 540.0, heightPx = 840.0, marginPx = 20.0, leftPx = 60.0, topPx = 10.0)
  private val sheet = SheetTransform(sheetWidth = 1000.0, sheetHeight = 38_454.0, viewport, maxZoom = 6.0)
  private val focus = ScreenPoint(205.0, 330.0)

  @Test
  fun `a larghezza pagina valgono i margini e la stessa scala sulle due direzioni`() {
    assertEquals(0.5, sheet.scale, 0.0)
    assertEquals(ScreenPoint(80.0, 30.0), sheet.origin)
    assertEquals(ScreenPoint(580.0, 530.0), sheet.toScreen(SheetPoint(1000.0, 1000.0)))
    assertEquals(SheetPoint(250.0, 600.0), sheet.toSheet(focus))
    // Nessun accumulo di punti sul bordo quando la punta entra nella cornice.
    assertEquals(SheetPoint(-40.0, -40.0), sheet.toSheet(ScreenPoint(60.0, 10.0)))
  }

  @Test
  fun `uno zoom con baricentro mobile conserva il punto sotto le dita anche al limite superiore`() {
    val end = ScreenPoint(260.0, 320.0)
    val enlarged = sheet.zoomBy(3.0, focus, end)
    assertEquals(3.0, enlarged.zoom, 0.0)
    assertEquals(sheet.toSheet(focus), enlarged.toSheet(end))
    val capped = enlarged.zoomBy(10.0, end)
    assertEquals(6.0, capped.zoom, 0.0)
    assertEquals(sheet.toSheet(focus), capped.toSheet(end))
    // D43: in uscita ci si ferma al 75% della larghezza adattata, non più al 100%.
    assertEquals(SheetTransform.MIN_ZOOM, capped.zoomBy(0.01, end, focus).zoom, 0.0)
  }

  @Test
  fun `D43 lo zoom scende fino al 75 per cento con il foglio al centro e lo stesso spessore logico`() {
    val smaller = sheet.zoomBy(0.5, focus)
    assertEquals(0.75, smaller.zoom, 0.0)
    assertEquals(0.375, smaller.scale, 1e-12)
    val left = smaller.toScreen(SheetPoint(0.0, 0.0)).x
    val right = smaller.toScreen(SheetPoint(1000.0, 0.0)).x
    assertEquals(viewport.leftPx + viewport.widthPx - right, left - viewport.leftPx, 1e-9)
    assertTrue(left > viewport.leftPx + viewport.marginPx)
    // Più stretto della finestra, il foglio non scorre di lato; in verticale sì.
    assertEquals(smaller.origin.x, smaller.panBy(120.0, 0.0).origin.x, 0.0)
    assertEquals(smaller.origin.y - 50.0, smaller.panBy(0.0, -50.0).origin.y, 1e-9)
    // Lo zoom è una lente: lo spessore sul foglio resta quello della punta.
    assertEquals(0.9375, smaller.strokeWidthPx(2.5), 1e-12)
    val back = smaller.zoomBy(4.0 / 3.0, focus)
    assertEquals(1.0, back.zoom, 1e-12)
    assertEquals(sheet.origin.x, back.origin.x, 1e-9)
  }

  @Test
  fun `D43 il minimo resta con rotazione pannello e una vista salvata troppo piccola`() {
    val smaller = sheet.zoomBy(0.1, focus).panBy(0.0, -3_000.0)
    val reading = smaller.toSheet(viewport.center).y
    val narrow = Viewport(340.0, 510.0, 10.0, leftPx = 125.0, topPx = 42.0)
    val rotated = smaller.withViewport(narrow)
    assertEquals(SheetTransform.MIN_ZOOM, rotated.zoom, 0.0)
    assertEquals(reading, rotated.toSheet(narrow.center).y, 1e-7)
    val left = rotated.toScreen(SheetPoint(0.0, 0.0)).x
    val right = rotated.toScreen(SheetPoint(1000.0, 0.0)).x
    assertEquals(narrow.leftPx + narrow.widthPx - right, left - narrow.leftPx, 1e-9)
    assertEquals(SheetTransform.MIN_ZOOM, SheetTransform(1000.0, 5000.0, viewport, zoom = 0.2).zoom, 0.0)
    // Il pizzico non scende sotto il minimo e non sposta il punto di lettura al limite.
    assertEquals(rotated.readingPoint, rotated.zoomBy(0.5, narrow.center).readingPoint)
  }

  @Test
  fun `il pan segue le dita in pixel e si ferma ai margini senza accumulare la corsa in eccesso`() {
    assertEquals(sheet.origin, sheet.panBy(-900.0, 2000.0).origin)
    val zoomed = sheet.zoomBy(3.0, focus)
    val moved = zoomed.panBy(51.0, -73.0)
    assertEquals(ScreenPoint(focus.x + 51.0, focus.y - 73.0), moved.toScreen(sheet.toSheet(focus)))
    val bottom = moved.panBy(-1e8, -1e8)
    assertEquals(ScreenPoint(580.0, 830.0), bottom.toScreen(SheetPoint(1000.0, 38_454.0)))
    assertEquals(ScreenPoint(581.0, 831.0), bottom.panBy(1.0, 1.0).toScreen(SheetPoint(1000.0, 38_454.0)))
    assertEquals(sheet.origin, bottom.panBy(1e8, 1e8).origin)
  }

  @Test
  fun `un foglio corto parte in alto e la crescita della striscia non sposta la vista`() {
    val short = SheetTransform(1000.0, 500.0, viewport)
    assertEquals(sheet.origin, short.panBy(-60.0, -500.0).origin)
    val bottom = sheet.panBy(0.0, -1e8)
    val longer = bottom.withSheetHeight(50_000.0)
    assertEquals(bottom.origin, longer.origin)
    assertEquals(bottom.origin.y - 30.0, longer.panBy(0.0, -30.0).origin.y, 0.0)
  }

  @Test
  fun `pannello rotazione e tastiera conservano lo zoom e il punto di lettura tra i centri`() {
    val initial = sheet.zoomBy(3.0, focus).panBy(0.0, -20_000.0)
    val reading = initial.toSheet(viewport.center)
    val narrow = Viewport(340.0, 510.0, 10.0, leftPx = 125.0, topPx = 42.0)
    val changed = initial.withViewport(narrow)
    assertEquals(initial.zoom, changed.zoom, 0.0)
    assertEquals(0.96, changed.scale, 1e-12)
    assertClose(reading, changed.toSheet(narrow.center))
    assertClose(reading, changed.withViewport(viewport).toSheet(viewport.center))
  }

  @Test
  fun `aprire e richiudere un pannello al fondo preserva il punto anche dopo un vincolo temporaneo`() {
    val initial = sheet.panBy(0.0, -1e8)
    val narrow = initial.withViewport(Viewport(300.0, 840.0, 20.0))
    assertEquals(820.0, narrow.toScreen(SheetPoint(0.0, sheet.sheetHeight)).y, 1e-9)
    assertEquals(initial.origin.y, narrow.withViewport(viewport).origin.y, 1e-9)
  }

  @Test
  fun `un gesto senza spostamento al limite non cambia il punto di lettura conservato`() {
    val initial = sheet.panBy(0.0, -1e8)
    val narrow = initial.withViewport(Viewport(300.0, 840.0, 20.0))
    assertEquals(narrow.readingPoint, narrow.panBy(0.0, 0.0).readingPoint)
    assertEquals(initial.origin.y, narrow.panBy(1.0, 0.0).withViewport(viewport).origin.y, 1e-9)
    val least = narrow.zoomBy(0.5, focus)
    assertEquals(least.readingPoint, least.zoomBy(0.5, focus).readingPoint)
  }

  @Test
  fun `a pari pressione lo spessore salvato resta quello della punta al 100 e al 300 per cento`() {
    val widthOnSheet = 2.5
    val triple = sheet.zoomBy(3.0, focus)
    assertEquals(1.25, sheet.strokeWidthPx(widthOnSheet), 0.0)
    assertEquals(3.75, triple.strokeWidthPx(widthOnSheet), 0.0)
    assertEquals(1.25, triple.zoomBy(1.0 / 3.0, focus).strokeWidthPx(widthOnSheet), 1e-12)
    assertEquals(2.5, sheet.withViewport(Viewport(1000.0, 1800.0)).strokeWidthPx(widthOnSheet), 0.0)
    assertEquals(0.0, sheet.strokeWidthPx(0.0), 0.0)
  }

  @Test
  fun `andata e ritorno restano precisi anche oltre il milionesimo punto dopo gesti e cambi di vista`() {
    val random = Random(23)
    var view = sheet.withSheetHeight(2_000_000.0).panBy(0.0, -800_000.0)
    repeat(1000) {
      val screen = ScreenPoint(random.nextDouble(80.0, 550.0), random.nextDouble(30.0, 820.0))
      val point = SheetPoint(random.nextDouble(1000.0), random.nextDouble(1_000_000.0, 2_000_000.0))
      view = view.zoomBy(random.nextDouble(0.5, 1.8), screen)
        .panBy(random.nextDouble(-800.0, 800.0), random.nextDouble(-300.0, 300.0))
      if (it % 10 == 0) view = view.withViewport(viewport.copy(widthPx = random.nextDouble(300.0, 1500.0)))
      assertClose(point, view.toSheet(view.toScreen(point)))
      val back = view.toScreen(view.toSheet(screen))
      assertEquals(screen.x, back.x, 1e-7)
      assertEquals(screen.y, back.y, 1e-7)
      val end = view.toScreen(SheetPoint(view.sheetWidth, view.sheetHeight))
      assertTrue(view.origin.y <= 30.0 + 1e-7 && end.y >= 830.0)
      val inner = view.viewport.leftPx + view.viewport.widthPx - 20.0
      if (view.zoom >= 1.0) assertTrue(view.origin.x <= 80.0 + 1e-7 && end.x >= inner - 1e-7)
      else assertEquals(inner - end.x, view.origin.x - 80.0, 1e-7)
    }
  }

  @Test
  fun `geometria non valida e valori non finiti non producono una trasformazione`() {
    for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
      assertThrows(IllegalArgumentException::class.java) { SheetTransform(bad, 1200.0, viewport) }
      assertThrows(IllegalArgumentException::class.java) { sheet.withSheetHeight(bad) }
      assertThrows(IllegalArgumentException::class.java) { viewport.copy(heightPx = bad) }
      assertThrows(IllegalArgumentException::class.java) { sheet.zoomBy(bad, focus) }
    }
    assertThrows(IllegalArgumentException::class.java) { viewport.copy(marginPx = 270.0) }
    assertThrows(IllegalArgumentException::class.java) { viewport.copy(marginPx = -10.0) }
    assertThrows(IllegalArgumentException::class.java) { sheet.panBy(0.0, Double.NaN) }
    assertThrows(IllegalArgumentException::class.java) { sheet.strokeWidthPx(-1.0) }
    assertThrows(IllegalArgumentException::class.java) { sheet.strokeWidthPx(Double.POSITIVE_INFINITY) }
    assertThrows(IllegalArgumentException::class.java) { SheetTransform(500.0, 900.0, viewport, maxZoom = 0.5) }
  }

  private fun assertClose(expected: SheetPoint, actual: SheetPoint) {
    assertEquals(expected.x, actual.x, 1e-7)
    assertEquals(expected.y, actual.y, 1e-7)
  }
}
