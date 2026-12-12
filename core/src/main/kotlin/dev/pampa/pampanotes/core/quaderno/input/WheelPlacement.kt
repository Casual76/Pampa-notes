package dev.pampa.pampanotes.core.quaderno.input

/**
 * [anchor] è il punto di rilascio, [center] il centro disponibile sul foglio.
 * Un raggio inferiore al richiesto segnala che serve la disposizione compatta.
 */
data class WheelPlacement(val anchor: ScreenPoint, val center: ScreenPoint, val radiusPx: Double)

/**
 * Proietta il controllo sulla sola carta visibile, senza cambiare la vista.
 * Un rilascio oltre la viewport, per esempio sulla barra, non richiama la ruota.
 */
fun SheetTransform.placeWheel(at: ScreenPoint, radiusPx: Double): WheelPlacement? {
  require(radiusPx.isFinite() && radiusPx > 0.0)
  val rightPx = viewport.leftPx + viewport.widthPx
  val bottomPx = viewport.topPx + viewport.heightPx
  if (at.x !in viewport.leftPx..rightPx || at.y !in viewport.topPx..bottomPx) return null

  val left = maxOf(viewport.leftPx, origin.x)
  val top = maxOf(viewport.topPx, origin.y)
  val right = minOf(rightPx, origin.x + sheetWidth * scale)
  val bottom = minOf(bottomPx, origin.y + sheetHeight * scale)
  val radius = minOf(radiusPx, (right - left) / 2, (bottom - top) / 2)
  if (radius <= 0.0) return null
  val center = ScreenPoint(
    at.x.coerceAtLeast(left + radius).coerceAtMost(right - radius),
    at.y.coerceAtLeast(top + radius).coerceAtMost(bottom - radius),
  )
  return WheelPlacement(at, center, radius)
}
