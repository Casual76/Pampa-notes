package dev.pampa.pampanotes.core.quaderno.input

/** Coordinate logiche del foglio con origine in alto a sinistra. */
data class SheetPoint(val x: Double, val y: Double) {
  init {
    require(x.isFinite() && y.isFinite())
  }
}

/** Pixel nello stesso sistema di riferimento della [Viewport] e del puntatore. */
data class ScreenPoint(val x: Double, val y: Double) {
  init {
    require(x.isFinite() && y.isFinite())
  }
}

/**
 * Rettangolo disponibile dopo aver escluso barre, pannelli e tastiera.
 * [marginPx] è lo spazio attorno alla carta a fine corsa, costante in pixel.
 */
data class Viewport(
  val widthPx: Double,
  val heightPx: Double,
  val marginPx: Double = 0.0,
  val leftPx: Double = 0.0,
  val topPx: Double = 0.0,
) {
  init {
    require(widthPx.isFinite() && heightPx.isFinite())
    require(marginPx >= 0.0 && 2 * marginPx < minOf(widthPx, heightPx))
    require((leftPx + widthPx).isFinite() && (topPx + heightPx).isFinite())
  }

  val center = ScreenPoint(leftPx + widthPx / 2, topPx + heightPx / 2)
}

/**
 * Una sola vista immutabile per carta, tratti, testo, cursore e hit test.
 * Lo zoom 1 adatta la larghezza ai margini; in uscita si scende fino a [MIN_ZOOM] (D43), con il foglio al centro
 * in orizzontale. Il foglio corto parte in alto.
 * [readingPoint] è il punto che si vuole al centro, anche se per ora un bordo lo impedisce.
 */
class SheetTransform(
  val sheetWidth: Double,
  val sheetHeight: Double,
  val viewport: Viewport,
  val maxZoom: Double = 8.0,
  zoom: Double = 1.0,
  val readingPoint: SheetPoint = SheetPoint(sheetWidth / 2, 0.0),
) {
  init {
    require(sheetWidth.isFinite() && sheetWidth > 0.0 && sheetHeight.isFinite() && sheetHeight > 0.0)
    require(maxZoom.isFinite() && maxZoom >= 1.0 && zoom.isFinite() && zoom > 0.0)
  }

  val zoom = zoom.coerceIn(MIN_ZOOM, maxZoom)
  private val fitScale = (viewport.widthPx - 2 * viewport.marginPx) / sheetWidth

  /** Pixel per unità foglio. [origin] è la traslazione in pixel da applicare dopo la scala. */
  val scale = fitScale * this.zoom
  val origin: ScreenPoint

  init {
    require(scale > 0.0 && (sheetWidth * scale).isFinite() && (sheetHeight * scale).isFinite())
    origin = ScreenPoint(
      leftOrTop(viewport.leftPx, viewport.widthPx, sheetWidth, readingPoint.x, centred = true),
      leftOrTop(viewport.topPx, viewport.heightPx, sheetHeight, readingPoint.y, centred = false),
    )
  }

  /** Più stretto dello spazio, il foglio sta al centro in orizzontale e in alto in verticale. */
  private fun leftOrTop(startPx: Double, sizePx: Double, extent: Double, target: Double, centred: Boolean): Double {
    val first = startPx + viewport.marginPx
    val last = startPx + sizePx - viewport.marginPx - extent * scale
    if (centred && last > first) return (first + last) / 2
    return (startPx + sizePx / 2 - target * scale).coerceIn(minOf(first, last), first)
  }

  fun toScreen(point: SheetPoint) = ScreenPoint(origin.x + point.x * scale, origin.y + point.y * scale)

  /** Anche nella cornice l'inversa è esatta. Il chiamante può distinguere i punti fuori foglio. */
  fun toSheet(point: ScreenPoint) = SheetPoint((point.x - origin.x) / scale, (point.y - origin.y) / scale)

  /** Proiezione per il disegno. La punta e la pressione determinano la larghezza in unità foglio. */
  fun strokeWidthPx(widthOnSheet: Double): Double {
    require(widthOnSheet >= 0.0 && widthOnSheet.isFinite())
    return widthOnSheet * scale
  }

  /** Spostamento della carta nel verso delle dita, in pixel. */
  fun panBy(dxPx: Double, dyPx: Double): SheetTransform {
    val center = viewport.center
    return zoomBy(1.0, center, ScreenPoint(center.x + dxPx, center.y + dyPx))
  }

  /** Il punto sotto [focus] rimane sotto [newFocus] fin dove lo consentono i bordi. */
  fun zoomBy(factor: Double, focus: ScreenPoint, newFocus: ScreenPoint = focus): SheetTransform {
    require(factor.isFinite() && factor > 0.0)
    val nextZoom = (zoom * factor).coerceIn(MIN_ZOOM, maxZoom)
    if (nextZoom == zoom && newFocus == focus) return this

    // Prima spostiamo l'origine in pixel. Nel pan puro il rapporto è esattamente uno.
    val ratio = nextZoom / zoom
    val left = newFocus.x - (focus.x - origin.x) * ratio
    val top = newFocus.y - (focus.y - origin.y) * ratio
    val nextScale = fitScale * nextZoom
    val target = SheetPoint(
      ((viewport.center.x - left) / nextScale).coerceIn(0.0, sheetWidth),
      ((viewport.center.y - top) / nextScale).coerceIn(0.0, sheetHeight),
    )
    val moved = SheetTransform(sheetWidth, sheetHeight, viewport, maxZoom, nextZoom, target)
    if (nextZoom != zoom) return moved
    if (moved.origin == origin) return this
    val anchor = SheetPoint(
      if (moved.origin.x == origin.x) readingPoint.x else target.x,
      if (moved.origin.y == origin.y) readingPoint.y else target.y,
    )
    return if (anchor == target) moved else SheetTransform(sheetWidth, sheetHeight, viewport, maxZoom, zoom, anchor)
  }

  /** Conserva il punto richiesto anche se un pannello lo allontana temporaneamente dal centro. */
  fun withViewport(viewport: Viewport) =
    SheetTransform(sheetWidth, sheetHeight, viewport, maxZoom, zoom, readingPoint)

  /** Quando la striscia cresce si riparte dalla posizione visibile, senza seguire il nuovo fondo. */
  fun withSheetHeight(height: Double) =
    SheetTransform(sheetWidth, height, viewport, maxZoom, zoom, toSheet(viewport.center))

  companion object {
    /** D43: in uscita lo zoom si ferma al 75% della larghezza adattata. */
    const val MIN_ZOOM = 0.75
  }
}
