package dev.pampa.pampanotes.core.quaderno.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class WheelPlacementTest {

  private val viewport = Viewport(widthPx = 540.0, heightPx = 840.0, marginPx = 20.0, leftPx = 60.0, topPx = 10.0)
  private val sheet = SheetTransform(500.0, 1000.0, viewport)

  @Test
  fun `la ruota si centra sotto la punta e mantiene la propria misura in pixel a ogni zoom`() {
    val tip = ScreenPoint(400.0, 230.0)
    val wheel = WheelPlacement(anchor = tip, center = tip, radiusPx = 75.0)
    assertEquals(wheel, sheet.placeWheel(tip, 75.0))
    assertEquals(wheel, sheet.zoomBy(3.0, tip).placeWheel(tip, 75.0))
  }

  @Test
  fun `ai quattro angoli e nei margini il riferimento rimane la punta e la ruota resta sul foglio`() {
    val bottom = sheet.panBy(0.0, -1000.0)
    for ((x, centerX) in listOf(60.0 to 130.0, 600.0 to 530.0)) {
      val topTip = ScreenPoint(x, 10.0)
      val bottomTip = ScreenPoint(x, 850.0)
      assertEquals(WheelPlacement(topTip, ScreenPoint(centerX, 80.0), 50.0), sheet.placeWheel(topTip, 50.0))
      assertEquals(WheelPlacement(bottomTip, ScreenPoint(centerX, 780.0), 50.0), bottom.placeWheel(bottomTip, 50.0))
    }
  }

  @Test
  fun `la parte del foglio fuori dalla finestra non offre spazio alla ruota`() {
    val zoomed = sheet.zoomBy(3.0, viewport.center)
    val corner = ScreenPoint(599.0, 849.0)
    assertEquals(ScreenPoint(540.0, 790.0), zoomed.placeWheel(corner, 60.0)?.center)
    assertNull(zoomed.placeWheel(ScreenPoint(600.1, 150.0), 60.0))
    assertNull(zoomed.placeWheel(ScreenPoint(300.0, 851.0), 60.0))
  }

  @Test
  fun `spazio insufficiente per il diametro richiesto su un foglio corto o con la tastiera`() {
    val short = SheetTransform(500.0, 30.0, viewport)
    val tip = ScreenPoint(240.0, 31.0)
    assertEquals(WheelPlacement(tip, ScreenPoint(240.0, 45.0), 15.0), short.placeWheel(tip, 60.0))
    val tiny = sheet.withViewport(viewport.copy(heightPx = 65.0))
    assertEquals(WheelPlacement(tip, ScreenPoint(240.0, 52.5), 22.5), tiny.placeWheel(tip, 60.0))
    assertThrows(IllegalArgumentException::class.java) { sheet.placeWheel(tip, -1.0) }
    assertThrows(IllegalArgumentException::class.java) { sheet.placeWheel(tip, Double.NaN) }
  }
}
