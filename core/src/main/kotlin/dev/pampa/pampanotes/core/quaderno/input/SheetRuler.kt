package dev.pampa.pampanotes.core.quaderno.input

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * U05 · Parte del righello virtuale colpita da un tocco in coordinate schermo.
 */
enum class RulerHit {
  BODY,
  ROTATE_START,
  ROTATE_END,
}

/**
 * U05 · Aggancio di un tratto a uno dei due bordi lunghi del righello virtuale, in coordinate schermo.
 * Tutti i campioni del tratto vengono proiettati sulla retta `origin + t * dir` (versore unitario)
 * così la linea risultante è rigorosamente diritta preservando pressione, inclinazione e punta.
 */
data class RulerEdgeLock(
  val side: Int,
  val originX: Double,
  val originY: Double,
  val dirX: Double,
  val dirY: Double,
) {
  /** Proietta [point] (coordinate schermo) ortogonalmente sul bordo agganciato del righello. */
  fun project(point: ScreenPoint): ScreenPoint {
    val t = (point.x - originX) * dirX + (point.y - originY) * dirY
    return ScreenPoint(originX + t * dirX, originY + t * dirY)
  }

  /**
   * Proietta [point] (coordinate foglio) lungo la retta corrispondente trasformata in coordinate foglio
   * (`originSheet + t * dirSheet`) e tronca il parametro `t` all'interno del rettangolo `[0..width] × [0..height]`
   * con Liang-Barsky: anche se la penna esce dal foglio la linea rimane rigorosamente collineare, senza pieghe sui bordi.
   */
  companion object {
    fun clipToSheetBounds(
      origin: SheetPoint,
      dirX: Double,
      dirY: Double,
      point: SheetPoint,
      sheetWidth: Double,
      sheetHeight: Double,
    ): SheetPoint? {
      if (!sheetWidth.isFinite() || !sheetHeight.isFinite() || sheetWidth <= 0.0 || sheetHeight <= 0.0) return null
      if (!origin.x.isFinite() || !origin.y.isFinite() || !point.x.isFinite() || !point.y.isFinite()) return null
      val len = hypot(dirX, dirY)
      if (!len.isFinite() || len < 1e-9) return null
      val ux = dirX / len
      val uy = dirY / len
      var tMin = Double.NEGATIVE_INFINITY
      var tMax = Double.POSITIVE_INFINITY

      fun clipAxis(p0: Double, d: Double, minBound: Double, maxBound: Double): Boolean {
        if (abs(d) < 1e-12) return p0 in minBound..maxBound
        var t0 = (minBound - p0) / d
        var t1 = (maxBound - p0) / d
        if (t0 > t1) {
          val tmp = t0
          t0 = t1
          t1 = tmp
        }
        if (t0 > tMin) tMin = t0
        if (t1 < tMax) tMax = t1
        return tMin <= tMax
      }

      if (!clipAxis(origin.x, ux, 0.0, sheetWidth)) return null
      if (!clipAxis(origin.y, uy, 0.0, sheetHeight)) return null

      val rawT = (point.x - origin.x) * ux + (point.y - origin.y) * uy
      val clampedT = rawT.coerceIn(tMin, tMax)
      return SheetPoint(
        (origin.x + clampedT * ux).coerceIn(0.0, sheetWidth),
        (origin.y + clampedT * uy).coerceIn(0.0, sheetHeight),
      )
    }
  }
}

/**
 * U05 · Geometria pura del righello interattivo sul foglio, in coordinate schermo (pixel).
 * Resta un controllo temporaneo della vista: non entra mai nel modello `.pn`, nella cronologia né in stampa/PDF.
 */
data class SheetRuler(
  val cx: Double,
  val cy: Double,
  val degrees: Double = 0.0,
  val halfWidth: Double = 60.0,
  val halfLength: Double = 360.0,
  val snapped: Boolean = true,
) {
  init {
    require(cx.isFinite() && cy.isFinite() && degrees.isFinite())
    require(halfWidth.isFinite() && halfWidth > 0.0)
    require(halfLength.isFinite() && halfLength > halfWidth)
  }

  /** Angolo normalizzato in `[0, 360)`. */
  val normalizedDegrees: Double get() = normalize360(degrees)

  /** Angolo leggibile nel distintivo centrale in `[0, 179]` (un righello girato di 180° è simmetrico). */
  val displayDegrees: Int
    get() = (normalize180(degrees).roundToInt() % 180 + 180) % 180

  val radians: Double get() = normalizedDegrees * PI / 180.0

  /** Versore lungo l'asse principale del righello. */
  val dirX: Double get() = cos(radians)
  val dirY: Double get() = sin(radians)

  /** Normale verso il bordo positivo (`+halfWidth`). */
  val normalX: Double get() = -sin(radians)
  val normalY: Double get() = cos(radians)

  /** Coordinate locali `(along, across)` di [point] rispetto al centro e all'angolo del righello. */
  fun toLocal(point: ScreenPoint): Pair<Double, Double> {
    val dx = point.x - cx
    val dy = point.y - cy
    val c = cos(radians)
    val s = sin(radians)
    return (dx * c + dy * s) to (-dx * s + dy * c)
  }

  /** Centro del maniglione di rotazione iniziale (`-1`) o finale (`+1`). */
  fun handleCenter(endSign: Int, inset: Double): ScreenPoint {
    val offset = (halfLength - inset).coerceAtLeast(halfWidth) * if (endSign < 0) -1.0 else 1.0
    return ScreenPoint(cx + dirX * offset, cy + dirY * offset)
  }

  /**
   * Verifica se [point] colpisce una maniglia di rotazione o il corpo del righello.
   * [handleInset] è la distanza dal bordo corto del righello; [handleRadius] il raggio di presa (almeno 24 dp).
   */
  fun hitTest(
    point: ScreenPoint,
    handleInset: Double,
    handleRadius: Double,
    bodyPadding: Double = 0.0,
  ): RulerHit? {
    val (lx, ly) = toLocal(point)
    val handleOffset = (halfLength - handleInset).coerceAtLeast(halfWidth)
    if (hypot(lx + handleOffset, ly) <= handleRadius) return RulerHit.ROTATE_START
    if (hypot(lx - handleOffset, ly) <= handleRadius) return RulerHit.ROTATE_END
    if (abs(lx) <= halfLength + bodyPadding && abs(ly) <= halfWidth + bodyPadding) return RulerHit.BODY
    return null
  }

  /**
   * Se [point] cade vicino a uno dei due bordi lunghi del righello (entro [outerMargin] fuori o [innerTolerance]
   * sul bordo interno), aggancia la punta a quel bordo per disegnare una linea perfettamente diritta.
   */
  fun lockEdge(
    point: ScreenPoint,
    outerMargin: Double,
    innerTolerance: Double,
  ): RulerEdgeLock? {
    val (lx, ly) = toLocal(point)
    if (abs(lx) > halfLength + outerMargin) return null
    val distPos = abs(ly - halfWidth)
    val distNeg = abs(ly + halfWidth)
    val nearPos = ly >= halfWidth - innerTolerance && ly <= halfWidth + outerMargin
    val nearNeg = ly <= -halfWidth + innerTolerance && ly >= -halfWidth - outerMargin
    val side = when {
      nearPos && nearNeg -> if (distPos <= distNeg) 1 else -1
      nearPos -> 1
      nearNeg -> -1
      else -> return null
    }
    val ox = cx + normalX * (side * halfWidth)
    val oy = cy + normalY * (side * halfWidth)
    return RulerEdgeLock(side = side, originX = ox, originY = oy, dirX = dirX, dirY = dirY)
  }

  /** Trasla il righello mantenendo il centro sempre raggiungibile nella vista. */
  fun moveBy(dx: Double, dy: Double, viewportWidth: Double, viewportHeight: Double): SheetRuler {
    if (!dx.isFinite() || !dy.isFinite()) return this
    return copy(cx = cx + dx, cy = cy + dy).clampToViewport(viewportWidth, viewportHeight)
  }

  /** Ruota il righello a partire da un angolo grezzo (non agganciato) applicando lo scatto magnetico. */
  fun rotatedTo(rawDegrees: Double, snapThreshold: Double = DEFAULT_SNAP_DEGREES): SheetRuler {
    if (!rawDegrees.isFinite()) return this
    val (angle, didSnap) = snapAngle(rawDegrees, snapThreshold)
    return copy(degrees = angle, snapped = didSnap)
  }

  /** Aggiorna il centro per mantenerlo sempre dentro la vista anche dopo rotazione schermo o ridimensionamento. */
  fun clampToViewport(viewportWidth: Double, viewportHeight: Double): SheetRuler {
    if (!viewportWidth.isFinite() || !viewportHeight.isFinite() || viewportWidth <= 0.0 || viewportHeight <= 0.0) {
      return this
    }
    val marginX = minOf(halfWidth, viewportWidth * 0.25)
    val marginY = minOf(halfWidth, viewportHeight * 0.25)
    val clampedX = cx.coerceIn(marginX, (viewportWidth - marginX).coerceAtLeast(marginX))
    val clampedY = cy.coerceIn(marginY, (viewportHeight - marginY).coerceAtLeast(marginY))
    return if (clampedX == cx && clampedY == cy) this else copy(cx = clampedX, cy = clampedY)
  }

  /** Adatta le misure fisiche del righello a una nuova vista preservando angolo e posizione relativa. */
  fun resizedForViewport(
    viewportWidth: Double,
    viewportHeight: Double,
    density: Double,
  ): SheetRuler {
    val sized = centeredIn(viewportWidth, viewportHeight, density)
    return copy(
      halfWidth = sized.halfWidth,
      halfLength = sized.halfLength,
    ).clampToViewport(viewportWidth, viewportHeight)
  }

  companion object {
    const val DEFAULT_SNAP_DEGREES = 3.0

    /** Angoli notevoli su `[0, 180)` a cui il righello scatta magneticamente. */
    val SNAP_ANGLES = doubleArrayOf(0.0, 30.0, 45.0, 60.0, 90.0, 120.0, 135.0, 150.0)

    fun centeredIn(viewportWidth: Double, viewportHeight: Double, density: Double): SheetRuler {
      val d = if (density.isFinite()) density.coerceAtLeast(0.5) else 1.0
      val w = if (viewportWidth.isFinite()) viewportWidth.coerceAtLeast(1.0) else 1.0
      val h = if (viewportHeight.isFinite()) viewportHeight.coerceAtLeast(1.0) else 1.0
      val maxHalfW = (minOf(w, h) * 0.22).coerceAtLeast(0.5)
      val minHalfW = minOf(18.0, maxHalfW)
      val halfW = (28.0 * d).coerceIn(minHalfW, maxHalfW)
      val idealHalfLen = maxOf(w, h) * 0.42
      val maxHalfLen = 360.0 * d
      val minHalfLen = maxOf(halfW * 1.5, minOf(w, h) * 0.34)
      val halfLen = idealHalfLen.coerceIn(minHalfLen, maxOf(minHalfLen, maxHalfLen))
      return SheetRuler(
        cx = w / 2.0,
        cy = h / 2.0,
        degrees = 0.0,
        halfWidth = halfW,
        halfLength = halfLen,
        snapped = true,
      )
    }

    fun normalize360(degrees: Double): Double {
      val m = degrees % 360.0
      return if (m < 0.0) m + 360.0 else if (m == -0.0) 0.0 else m
    }

    fun normalize180(degrees: Double): Double {
      val m = degrees % 180.0
      return if (m < 0.0) m + 180.0 else if (m == -0.0) 0.0 else m
    }

    /** Differenza angolare con segno in `(-180, 180]`. */
    fun shortestDelta(fromDegrees: Double, toDegrees: Double): Double {
      var d = (toDegrees - fromDegrees) % 360.0
      if (d > 180.0) d -= 360.0
      if (d <= -180.0) d += 360.0
      return d
    }

    /** Angolo in gradi `[0, 360)` del segmento da [a] a [b]. */
    fun angleBetween(a: ScreenPoint, b: ScreenPoint): Double =
      normalize360(atan2(b.y - a.y, b.x - a.x) * 180.0 / PI)

    /**
     * Scatto magnetico sugli angoli notevoli (`0°, 30°, 45°, 60°, 90°, 120°, 135°, 150°` mod 180°).
     * Restituisce `(angoloRisultante, agganciato)` preservando il quadrante `0..360` di [rawDegrees].
     */
    fun snapAngle(rawDegrees: Double, threshold: Double = DEFAULT_SNAP_DEGREES): Pair<Double, Boolean> {
      val norm = normalize360(rawDegrees)
      val half = normalize180(norm)
      var bestTarget = -1.0
      var bestDist = Double.POSITIVE_INFINITY
      for (target in SNAP_ANGLES) {
        val diff = abs(half - target)
        val wrapped = minOf(diff, 180.0 - diff)
        if (wrapped < bestDist) {
          bestDist = wrapped
          bestTarget = target
        }
      }
      if (bestDist <= threshold && bestTarget >= 0.0) {
        // Sceglie tra `bestTarget` e `bestTarget + 180` il più vicino a `norm`.
        val candidateA = bestTarget
        val candidateB = bestTarget + 180.0
        val dA = abs(shortestDelta(norm, candidateA))
        val dB = abs(shortestDelta(norm, candidateB))
        return (if (dA <= dB) candidateA else candidateB) to true
      }
      return norm to false
    }
  }
}
