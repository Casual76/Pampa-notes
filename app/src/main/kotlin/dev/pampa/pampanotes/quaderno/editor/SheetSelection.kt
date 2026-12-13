package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.ink.transferRadius
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.Lifted
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * N1 · Dove si prende una selezione: dentro per spostarla, agli angoli per scalarla tenendo le proporzioni (attorno
 * all'angolo opposto), ai lati per allungarla su un asse (attorno al lato opposto), sopra per ruotarla (attorno al
 * centro). Ogni maniglia prende il tocco su 48 dp.
 */
internal enum class Grip { MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, LEFT, RIGHT, TOP, BOTTOM, ROTATE }

/**
 * N1 · La selezione del lazo e la sua trasformazione dal vivo. Durante il gesto il foglio disegna gli oggetti scelti
 * con [live] (la stessa geometria, spostata da una matrice) e salta gli originali; al sollevamento il risultato è un
 * solo cambio della pagina, uguale a quello che si vedeva.
 */
internal class SheetSelection(private val sheet: NotebookSheet) {
  /** Gli oggetti presi e il loro ingombro, in coordinate del foglio. */
  var ids: Set<String> = emptySet()
    private set
  val area = RectF()

  /**
   * Quello che il foglio disegna mentre la selezione si muove: i tratti per il renderer e le foto con la loro matrice.
   * Spostare, scalare, allungare e ruotare riusano la geometria in cache sotto [matrix] e ricostruiscono solo al
   * sollevamento.
   */
  class Live(val lifted: Lifted, val images: List<PageImage>, val matrix: Matrix?)

  private var grip: Grip? = null
  private var base: NotePage? = null
  private var start = SheetPoint(0.0, 0.0)
  private val origin = RectF()
  private var pivotX = 0.0
  private var pivotY = 0.0
  private var handleX = 0.0
  private var handleY = 0.0
  private var startAngle = 0.0
  private var dx = 0f
  private var dy = 0f
  private var scale = 1f
  private var angle = 0f
  private var sx = 1f
  private var sy = 1f
  private val matrix = Matrix()
  private var picked: Pair<List<PenStroke>, List<PageImage>> = emptyList<PenStroke>() to emptyList()
  private var rotationFrame: SelectionEdits.RotationFrame? = null
  private var live: Live? = null

  private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val knob = Paint(Paint.ANTI_ALIAS_FLAG)
  private val outlinePath = Path()
  private val corners = FloatArray(8)

  val active: Boolean get() = grip != null

  fun live(): Live? = live

  /** Sceglie gli oggetti [ids] della pagina attuale e ne misura l'ingombro. */
  fun select(ids: Set<String>, page: NotePage = sheet.page) {
    this.ids = ids
    measure(page)
    sheet.onSelection(ids)
    sheet.invalidate()
  }

  /** Dopo un cambio della pagina gli id restano, l'ingombro si rimisura. Quelli spariti escono dalla selezione. */
  fun refresh(page: NotePage) {
    if (ids.isEmpty()) return
    val onPage = HashSet<String>(page.strokes.size + page.images.size)
    page.strokes.forEach { onPage += it.id }
    page.images.forEach { if (!it.locked) onPage += it.id }
    val present = ids.filterTo(HashSet()) { it in onPage }
    if (present.isEmpty()) {
      clear()
      return
    }
    if (present.size != ids.size) {
      ids = present
      if (active) {
        picked = picked.first.filter { it.id in present } to picked.second.filter { it.id in present }
        live = Live(Lifted(ids, picked.first, matrix), picked.second, matrix)
      }
      sheet.onSelection(ids)
    }
    measure(page)
  }

  fun clear() {
    cancel()
    if (ids.isEmpty()) return
    ids = emptySet()
    area.setEmpty()
    sheet.onSelection(ids)
    sheet.invalidate()
  }

  private fun measure(page: NotePage) {
    area.setEmpty()
    for (image in page.images) if (image.id in ids) {
      val angle = Math.toRadians(image.rotation.toDouble() % 360.0)
      val halfX = ((abs(cos(angle)) * image.width + abs(sin(angle)) * image.height) / 2).toFloat()
      val halfY = ((abs(sin(angle)) * image.width + abs(cos(angle)) * image.height) / 2).toFloat()
      val cx = image.left + image.width * .5f
      val cy = image.top + image.height * .5f
      area.union(cx - halfX, cy - halfY, cx + halfX, cy + halfY)
    }
    for (stroke in page.strokes) if (stroke.id in ids) {
      val points = stroke.points
      val flat = stroke.brush == Brush.TAPE || stroke.brush == Brush.HIGHLIGHTER
      for (index in 0 until points.size) {
        val half = if (flat && (index == 0 || index == points.size - 1)) stroke.transferRadius(index).toFloat()
          else stroke.width / 2
        area.union(points.x(index) - half, points.y(index) - half, points.x(index) + half, points.y(index) + half)
      }
    }
  }

  private fun dp(value: Float) = sheet.resources.displayMetrics.density * value

  /** Le maniglie visibili e il loro centro sullo schermo. Quelle dei lati solo dove non si sovrappongono agli angoli. */
  fun center(grip: Grip, view: SheetTransform): ScreenPoint? {
    if (ids.isEmpty()) return null
    // Mentre si sposta le maniglie seguono il riquadro; mentre cambia forma spariscono (tornano al sollevamento).
    val shiftX = if (this.grip == Grip.MOVE) dx else 0f
    val shiftY = if (this.grip == Grip.MOVE) dy else 0f
    if (active && this.grip != Grip.MOVE) return null
    val rect = if (active) origin else area
    val topLeft = sheet.pageToScreen(SheetPoint((rect.left + shiftX).toDouble(), (rect.top + shiftY).toDouble()))
    val bottomRight = sheet.pageToScreen(SheetPoint((rect.right + shiftX).toDouble(), (rect.bottom + shiftY).toDouble()))
    val midX = (topLeft.x + bottomRight.x) / 2
    val midY = (topLeft.y + bottomRight.y) / 2
    val wide = bottomRight.x - topLeft.x >= 2 * dp(TOUCH_DP)
    val tall = bottomRight.y - topLeft.y >= 2 * dp(TOUCH_DP)
    // M1 · Le maniglie dei lati compaiono solo se entrambi i lati lasciano aria per spostare la selezione dal centro.
    val room = wide && tall
    return when (grip) {
      Grip.MOVE -> null
      Grip.TOP_LEFT -> topLeft
      Grip.TOP_RIGHT -> ScreenPoint(bottomRight.x, topLeft.y)
      Grip.BOTTOM_LEFT -> ScreenPoint(topLeft.x, bottomRight.y)
      Grip.BOTTOM_RIGHT -> bottomRight
      Grip.LEFT -> if (room) ScreenPoint(topLeft.x, midY) else null
      Grip.RIGHT -> if (room) ScreenPoint(bottomRight.x, midY) else null
      Grip.TOP -> if (room) ScreenPoint(midX, topLeft.y) else null
      Grip.BOTTOM -> if (room) ScreenPoint(midX, bottomRight.y) else null
      Grip.ROTATE -> {
        val gap = dp(ROTATE_GAP_DP)
        if (topLeft.y - gap >= dp(TOUCH_DP) / 2) ScreenPoint(midX, topLeft.y - gap) else ScreenPoint(midX, bottomRight.y + gap)
      }
    }
  }

  /**
   * La maniglia più vicina entro 24 dp, poi l'interno della selezione. Dentro una selezione piccola o sottile il raggio
   * delle maniglie si riduce a un quarto del lato corto, così dal centro si sposta sempre e gli angoli si prendono da fuori.
   */
  fun gripAt(point: ScreenPoint, view: SheetTransform): Grip? {
    if (ids.isEmpty()) return null
    val inside = sheet.screenToPage(point)
    val inArea = area.contains(inside.x.toFloat(), inside.y.toFloat())
    val reach = dp(TOUCH_DP) / 2.0
    var distance = if (inArea) {
      val topLeft = sheet.pageToScreen(SheetPoint(area.left.toDouble(), area.top.toDouble()))
      val bottomRight = sheet.pageToScreen(SheetPoint(area.right.toDouble(), area.bottom.toDouble()))
      minOf(reach, minOf(bottomRight.x - topLeft.x, bottomRight.y - topLeft.y) / 4.0)
    } else reach
    var best: Grip? = null
    for (candidate in Grip.entries) {
      val at = center(candidate, view) ?: continue
      val d = hypot(at.x - point.x, at.y - point.y)
      if (d <= distance) {
        distance = d
        best = candidate
      }
    }
    if (best != null) return best
    return Grip.MOVE.takeIf { inArea }
  }

  fun begin(grip: Grip, at: SheetPoint) {
    val page = sheet.page
    this.grip = grip
    base = page
    start = at
    origin.set(area)
    dx = 0f
    dy = 0f
    scale = 1f
    angle = 0f
    sx = 1f
    sy = 1f
    rotationFrame = null
    picked = page.strokes.filter { it.id in ids } to page.images.filter { it.id in ids && !it.locked }
    when (grip) {
      Grip.TOP_LEFT -> anchor(origin.right, origin.bottom, origin.left, origin.top)
      Grip.TOP_RIGHT -> anchor(origin.left, origin.bottom, origin.right, origin.top)
      Grip.BOTTOM_LEFT -> anchor(origin.right, origin.top, origin.left, origin.bottom)
      Grip.BOTTOM_RIGHT -> anchor(origin.left, origin.top, origin.right, origin.bottom)
      Grip.LEFT -> anchor(origin.right, origin.centerY(), origin.left, origin.centerY())
      Grip.RIGHT -> anchor(origin.left, origin.centerY(), origin.right, origin.centerY())
      Grip.TOP -> anchor(origin.centerX(), origin.bottom, origin.centerX(), origin.top)
      Grip.BOTTOM -> anchor(origin.centerX(), origin.top, origin.centerX(), origin.bottom)
      Grip.ROTATE -> {
        pivotX = origin.centerX().toDouble()
        pivotY = origin.centerY().toDouble()
        startAngle = atan2(at.y - pivotY, at.x - pivotX)
        rotationFrame = SelectionEdits.rotationFrame(page, ids)
      }
      Grip.MOVE -> Unit
    }
    matrix.reset()
    live = Live(Lifted(ids, picked.first, matrix), picked.second, matrix)
  }

  private fun anchor(px: Float, py: Float, hx: Float, hy: Float) {
    pivotX = px.toDouble()
    pivotY = py.toDouble()
    handleX = hx.toDouble()
    handleY = hy.toDouble()
  }

  fun drag(at: SheetPoint) {
    val grip = grip ?: return
    val page = base ?: return
    matrix.reset()
    when (grip) {
      Grip.MOVE -> {
        dx = (at.x - start.x).toFloat().coerceIn(minOf(0f, -origin.left), maxOf(0f, page.width - origin.right))
        dy = (at.y - start.y).toFloat().coerceIn(minOf(0f, -origin.top), maxOf(0f, page.height - origin.bottom))
        matrix.setTranslate(dx, dy)
      }
      Grip.TOP_LEFT, Grip.TOP_RIGHT, Grip.BOTTOM_LEFT, Grip.BOTTOM_RIGHT -> {
        val vx = handleX - pivotX
        val vy = handleY - pivotY
        val length = vx * vx + vy * vy
        val wanted = if (length > 0) ((at.x - pivotX) * vx + (at.y - pivotY) * vy) / length else 1.0
        scale = wanted.coerceIn(minScale(), maxScale(page, vx, vy)).toFloat()
        matrix.setScale(scale, scale, pivotX.toFloat(), pivotY.toFloat())
      }
      Grip.LEFT, Grip.RIGHT -> {
        val span = handleX - pivotX
        sx = if (span == 0.0) 1f else ((at.x - pivotX) / span).coerceIn(minScale(), axisLimit(page.width, pivotX, span)).toFloat()
        matrix.setScale(sx, 1f, pivotX.toFloat(), pivotY.toFloat())
      }
      Grip.TOP, Grip.BOTTOM -> {
        val span = handleY - pivotY
        sy = if (span == 0.0) 1f else ((at.y - pivotY) / span).coerceIn(minScale(), axisLimit(page.height, pivotY, span)).toFloat()
        matrix.setScale(1f, sy, pivotX.toFloat(), pivotY.toFloat())
      }
      Grip.ROTATE -> {
        var degrees = Math.toDegrees(atan2(at.y - pivotY, at.x - pivotX) - startAngle)
        degrees = ((degrees % 360.0) + 540.0) % 360.0 - 180.0
        // Vicino a un angolo retto, si ferma lì: una figura storta di un grado non la vuole nessuno.
        val square = (degrees / 90.0).roundToInt() * 90.0
        if (abs(degrees - square) <= SNAP_DEGREES) degrees = square
        val candidate = degrees.toFloat()
        // M2 · La selezione ruotata resta sempre sul foglio: se a questo angolo non ci sta, resta all'ultimo valido.
        val shift = rotationFrame?.offset(candidate, pivotX, pivotY, page.width, page.height)
        if (shift != null) {
          angle = candidate
          dx = shift[0]
          dy = shift[1]
        }
        matrix.setRotate(angle, pivotX.toFloat(), pivotY.toFloat())
        matrix.postTranslate(dx, dy)
      }
    }
  }

  // Mai più piccola di qualche unità: una selezione schiacciata a zero non si riprende più.
  private fun minScale() = maxOf(MIN_SCALE, 4.0 / maxOf(origin.width(), origin.height(), 1f))

  private fun maxScale(page: NotePage, vx: Double, vy: Double): Double {
    val w = origin.width().toDouble().coerceAtLeast(1e-3)
    val h = origin.height().toDouble().coerceAtLeast(1e-3)
    val x = if (vx >= 0) (page.width - pivotX) / w else pivotX / w
    val y = if (vy >= 0) (page.height - pivotY) / h else pivotY / h
    val widest = picked.first.maxOfOrNull { it.width } ?: 1f
    return minOf(x, y, MAX_SCALE, 1024.0 / widest).coerceAtLeast(minScale())
  }

  private fun axisLimit(extent: Float, pivot: Double, span: Double): Double {
    val room = if (span > 0) (extent - pivot) / span else pivot / -span
    val widest = picked.first.maxOfOrNull { it.width } ?: 1f
    val widthCap = (1024.0 / widest).let { it * it }
    return minOf(room, MAX_SCALE, widthCap).coerceAtLeast(minScale())
  }

  /**
   * La pagina dopo il gesto, o `null` se non è cambiato niente (o il risultato supera i limiti del foglio). La stessa
   * trasformazione si applica alla pagina di adesso: se nel frattempo è arrivata una modifica da un altro dispositivo,
   * resta.
   */
  fun finish(): NotePage? {
    val grip = grip ?: return null
    val page = sheet.page
    val result = when (grip) {
      Grip.MOVE -> if (dx == 0f && dy == 0f) page else InkEdits.move(page, ids, dx, dy)
      Grip.TOP_LEFT, Grip.TOP_RIGHT, Grip.BOTTOM_LEFT, Grip.BOTTOM_RIGHT ->
        if (scale == 1f) page else SelectionEdits.transformAround(page, ids, scale, 0f, pivotX, pivotY)
      Grip.LEFT, Grip.RIGHT, Grip.TOP, Grip.BOTTOM ->
        if (sx == 1f && sy == 1f) page else SelectionEdits.stretch(page, ids, sx, sy, pivotX, pivotY)
      Grip.ROTATE -> if (angle == 0f) page else SelectionEdits.rotateAround(page, ids, angle, pivotX, pivotY)
    }
    cancel()
    return result?.takeUnless { it === page }
  }

  fun cancel() {
    grip = null
    base = null
    live = null
    rotationFrame = null
    picked = emptyList<PenStroke>() to emptyList()
  }

  /** Il rettangolo come appare adesso sullo schermo (trasformato durante il gesto): il suo ingombro. */
  fun outline(view: SheetTransform): RectF? {
    if (ids.isEmpty()) return null
    outlineCorners(view)
    val out = RectF(corners[0], corners[1], corners[0], corners[1])
    for (i in 2 until 8 step 2) out.union(corners[i], corners[i + 1])
    return out
  }

  private fun outlineCorners(view: SheetTransform) {
    val rect = if (active) origin else area
    corners[0] = rect.left; corners[1] = rect.top
    corners[2] = rect.right; corners[3] = rect.top
    corners[4] = rect.right; corners[5] = rect.bottom
    corners[6] = rect.left; corners[7] = rect.bottom
    if (active) matrix.mapPoints(corners)
    for (i in 0 until 8 step 2) {
      val screen = sheet.pageToScreen(SheetPoint(corners[i].toDouble(), corners[i + 1].toDouble()))
      corners[i] = screen.x.toFloat()
      corners[i + 1] = screen.y.toFloat()
    }
  }

  /** Il contorno tratteggiato e, fuori dal gesto, le maniglie. */
  fun drawOverlay(canvas: Canvas, view: SheetTransform, dark: Boolean) {
    if (ids.isEmpty()) return
    val ink = if (dark) Color.WHITE else Color.BLACK
    val paper = if (dark) Color.BLACK else Color.WHITE
    outlineCorners(view)
    outlinePath.rewind()
    outlinePath.moveTo(corners[0], corners[1])
    for (i in 2 until 8 step 2) outlinePath.lineTo(corners[i], corners[i + 1])
    outlinePath.close()
    line.color = ink
    line.strokeWidth = dp(1.5f)
    line.pathEffect = DashPathEffect(floatArrayOf(dp(5f), dp(4f)), 0f)
    canvas.drawPath(outlinePath, line)
    if (active && grip != Grip.MOVE) return
    line.pathEffect = null
    val top = center(Grip.TOP_LEFT, view)
    val rotate = center(Grip.ROTATE, view)
    if (top != null && rotate != null) {
      val bottom = center(Grip.BOTTOM_RIGHT, view) ?: top
      val midX = ((top.x + bottom.x) / 2).toFloat()
      val edge = if (rotate.y < top.y) top.y else bottom.y
      canvas.drawLine(midX, edge.toFloat(), rotate.x.toFloat(), rotate.y.toFloat(), line)
    }
    val radius = dp(KNOB_DP)
    for (candidate in Grip.entries) {
      val at = center(candidate, view) ?: continue
      knob.color = paper
      canvas.drawCircle(at.x.toFloat(), at.y.toFloat(), radius, knob)
      canvas.drawCircle(at.x.toFloat(), at.y.toFloat(), radius, line)
    }
  }

  private companion object {
    /** Il tocco di una maniglia: 48 dp di diametro. */
    const val TOUCH_DP = 48f
    const val KNOB_DP = 6f
    const val ROTATE_GAP_DP = 40f
    const val SNAP_DEGREES = 4.0
    const val MIN_SCALE = .05
    const val MAX_SCALE = 20.0
  }
}
