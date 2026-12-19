package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.editing.pinPhotos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object SelectionEdits {
  /**
   * N1 / N6b · Trasforma (scala/ruota) e opzionalmente ricolora o modifica spessore/pennello dei tratti selezionati in
   * un unico passo atomico. [strokeWidth] vale per tutti i tratti non-nastro (`width in 0.01..1024`); [brush] cambia
   * solo i tratti di penna (mai nastri o evidenziatori, né conversioni verso `TAPE`/`HIGHLIGHTER`).
   */
  fun adjust(
    page: NotePage,
    selected: Set<String>,
    scale: Float,
    degrees: Float,
    rgb: Int?,
    strokeWidth: Float? = null,
    brush: Brush? = null,
  ): NotePage? {
    if (strokeWidth != null && (!strokeWidth.isFinite() || strokeWidth !in .01f..1024f)) return null
    if (brush != null && (brush == Brush.TAPE || brush == Brush.HIGHLIGHTER)) return null
    if (!scale.isFinite() || scale <= 0f || !degrees.isFinite()) return null
    val selection = page.measure(selected, scale, duplicate = false, strokeWidth = strokeWidth) ?: return null
    val result = turnAndScale(page, selected, selection, scale, degrees, selection.bounds.centerX, selection.bounds.centerY, strokeWidth) ?: return null
    val styled = if (rgb == null && strokeWidth == null && brush == null) {
      result
    } else {
      result.copy(strokes = result.strokes.map { stroke ->
        if (stroke.id !in selected) stroke
        else {
          val nextColor = if (rgb == null) stroke.color else (stroke.color and 0xff000000.toInt()) or (rgb and 0xffffff)
          val nextWidth = if (strokeWidth != null && stroke.brush != Brush.TAPE) strokeWidth else stroke.width
          val nextBrush = if (brush != null && stroke.brush != Brush.TAPE && stroke.brush != Brush.HIGHLIGHTER) brush else stroke.brush
          if (nextColor == stroke.color && nextWidth == stroke.width && nextBrush == stroke.brush) stroke
          else stroke.copy(color = nextColor, width = nextWidth, brush = nextBrush)
        }
      })
    }
    return if (result === page && strokeWidth == null) styled else styled.fit(selected)
  }

  fun duplicateIn(
    document: NotebookDocument,
    page: NotePage,
    selected: Set<String>,
    maxStrokes: Int = NotebookDocument.editableStrokes,
    maxPoints: Int = NotebookDocument.editablePoints,
  ): NotePage? {
    if (document.pages.none { it === page }) return null
    var room = minOf(maxStrokes, NotebookDocument.editableStrokes)
    var samples = minOf(maxPoints, NotebookDocument.editablePoints)
    for (sheet in document.pages) for (stroke in sheet.strokes) {
      val copies = if (sheet === page && stroke.id in selected) 2 else 1
      room -= copies
      samples -= copies * stroke.points.size
      if (room < 0 || samples < 0) return null
    }
    val result = duplicate(page, selected) ?: return null
    val ids = buildSet {
      for (i in page.strokes.size until result.strokes.size) add(result.strokes[i].id)
      for (i in page.images.size until result.images.size) add(result.images[i].id)
    }
    return result.fit(ids)
  }

  private fun NotePage.fit(selected: Set<String>): NotePage? {
    val frame = measure(selected, 1f, duplicate = false)?.bounds ?: return null
    val dx = frame.offsetX(width) ?: return null
    val dy = frame.offsetY(height) ?: return null
    if (dx == 0f && dy == 0f) return this
    return InkEdits.move(this, selected, dx, dy).takeUnless { it === this }
  }

  /** Positive angles turn clockwise in sheet coordinates. Only editable objects contribute to the pivot. */
  fun transform(page: NotePage, selected: Set<String>, scale: Float, degrees: Float): NotePage? {
    if (!scale.isFinite() || scale <= 0f || !degrees.isFinite()) return null
    val selection = page.measure(selected, scale, duplicate = false) ?: return null
    return turnAndScale(page, selected, selection, scale, degrees, selection.bounds.centerX, selection.bounds.centerY)
  }

  /** N1 · Come [transform], attorno a un punto scelto: l'angolo opposto della maniglia, o il centro per ruotare. */
  fun transformAround(
    page: NotePage, selected: Set<String>, scale: Float, degrees: Float, pivotX: Double, pivotY: Double,
  ): NotePage? {
    if (!scale.isFinite() || scale <= 0f || !degrees.isFinite() || !pivotX.isFinite() || !pivotY.isFinite()) return null
    val selection = page.measure(selected, scale, duplicate = false) ?: return null
    return turnAndScale(page, selected, selection, scale, degrees, pivotX, pivotY)
  }

  /**
   * N1 · Ruota attorno a un punto e, se la selezione esce dalla carta, la riporta dentro. `null` se ruotata non ci sta
   * (più lunga del foglio in quella direzione): l'inchiostro fuori dal foglio non si vede e il lazo non lo raggiunge.
   */
  fun rotateAround(page: NotePage, selected: Set<String>, degrees: Float, pivotX: Double, pivotY: Double): NotePage? {
    val turned = transformAround(page, selected, 1f, degrees, pivotX, pivotY) ?: return null
    if (turned === page) return page
    return turned.fit(selected)
  }

  /**
   * N1 · L'ingombro di una selezione da ruotare, preparato una volta per gesto: [offset] dice di quanto spostarla dopo la
   * rotazione perché resti sulla carta, con la stessa misura di [rotateAround] (punti col mezzo spessore, foto col loro
   * riquadro), così l'anteprima e il risultato coincidono. Oltre [EXACT_POINTS] punti si misura l'ingombro di ogni tratto
   * invece dei suoi punti: l'anteprima resta dentro, al più un poco più spostata.
   */
  class RotationFrame internal constructor(private val circles: DoubleArray, private val boxes: DoubleArray) {
    fun offset(degrees: Float, pivotX: Double, pivotY: Double, width: Float, height: Float): FloatArray? {
      val turn = Turn(degrees)
      val bounds = Bounds()
      var i = 0
      while (i < circles.size) {
        val x = circles[i] - pivotX
        val y = circles[i + 1] - pivotY
        val r = circles[i + 2]
        bounds.include(pivotX + turn.cosine * x - turn.sine * y, pivotY + turn.sine * x + turn.cosine * y, r, r)
        i += 3
      }
      i = 0
      while (i < boxes.size) {
        val x = boxes[i] - pivotX
        val y = boxes[i + 1] - pivotY
        val image = Turn((boxes[i + 4] + degrees).toFloat())
        val c = abs(image.cosine)
        val s = abs(image.sine)
        val w = boxes[i + 2]
        val h = boxes[i + 3]
        bounds.include(pivotX + turn.cosine * x - turn.sine * y, pivotY + turn.sine * x + turn.cosine * y,
          c * w + s * h, s * w + c * h)
        i += 5
      }
      val dx = bounds.offsetX(width) ?: return null
      val dy = bounds.offsetY(height) ?: return null
      return floatArrayOf(dx, dy)
    }
  }

  fun rotationFrame(page: NotePage, selected: Set<String>): RotationFrame? {
    var total = 0L
    for (stroke in page.strokes) if (stroke.id in selected) total += stroke.points.size
    val exact = total <= EXACT_POINTS
    val circles = ArrayList<Double>()
    for (stroke in page.strokes) if (stroke.id in selected) {
      val radius = stroke.width * .5
      val points = stroke.points
      if (exact) for (i in 0 until points.size) {
        circles += points.x(i).toDouble(); circles += points.y(i).toDouble(); circles += radius
      } else {
        var left = Double.POSITIVE_INFINITY
        var top = Double.POSITIVE_INFINITY
        var right = Double.NEGATIVE_INFINITY
        var bottom = Double.NEGATIVE_INFINITY
        for (i in 0 until points.size) {
          left = minOf(left, points.x(i).toDouble()); right = maxOf(right, points.x(i).toDouble())
          top = minOf(top, points.y(i).toDouble()); bottom = maxOf(bottom, points.y(i).toDouble())
        }
        for ((x, y) in listOf(left to top, right to top, left to bottom, right to bottom)) {
          circles += x; circles += y; circles += radius
        }
      }
    }
    val boxes = ArrayList<Double>()
    for (image in page.images) if (!image.locked && image.id in selected) {
      boxes += image.left + image.width * .5; boxes += image.top + image.height * .5
      boxes += image.width * .5; boxes += image.height * .5; boxes += image.rotation.toDouble()
    }
    if (circles.isEmpty() && boxes.isEmpty()) return null
    return RotationFrame(circles.toDoubleArray(), boxes.toDoubleArray())
  }

  private const val EXACT_POINTS = 20_000L

  /** A non-uniform scale of an oblique rectangle would require a shear, which a PN photo cannot store. */
  fun canStretchAxes(image: PageImage): Boolean = image.rotation % 90f == 0f

  /**
   * N1 · Allunga la selezione su un asse (o due) attorno a un punto, come una maniglia di lato. I punti seguono
   * l'allungamento; lo spessore dei tratti, che è uno solo, prende la media geometrica dei due fattori. Una foto
   * ruotata allunga i suoi lati secondo la loro direzione (esatto a 0°, 90°, 180°, 270°).
   */
  fun stretch(page: NotePage, selected: Set<String>, sx: Float, sy: Float, pivotX: Double, pivotY: Double): NotePage? {
    if (!sx.isFinite() || !sy.isFinite() || sx <= 0f || sy <= 0f || !pivotX.isFinite() || !pivotY.isFinite()) return null
    val mean = sqrt(sx.toDouble() * sy).toFloat()
    val selection = page.measure(selected, mean, duplicate = false) ?: return null
    if (sx == 1f && sy == 1f) return page
    fun mapX(x: Double) = pivotX + sx * (x - pivotX)
    fun mapY(y: Double) = pivotY + sy * (y - pivotY)
    val images = page.images.edited(selection.images) { image ->
      if (image.locked || image.id !in selected) return@edited image
      if (sx != sy && !canStretchAxes(image)) return null
      val turn = Turn(image.rotation)
      val fw = sqrt((sx * turn.cosine).let { it * it } + (sy * turn.sine).let { it * it })
      val fh = sqrt((sx * turn.sine).let { it * it } + (sy * turn.cosine).let { it * it })
      val width = image.width * fw
      val height = image.height * fh
      val left = mapX(image.left + image.width * .5) - width * .5
      val top = mapY(image.top + image.height * .5) - height * .5
      if (!validOrigin(left, top) || width !in .01..100_000.0 || height !in .01..100_000.0) return null
      image.copy(left = left.toFloat(), top = top.toFloat(), width = width.toFloat(), height = height.toFloat())
    }
    val strokes = page.strokes.edited(selection.strokes) { stroke ->
      if (stroke.id !in selected) return@edited stroke
      val points = stroke.points
      val result = InkPoints.Builder(points.size)
      for (i in 0 until points.size) {
        val nextX = mapX(points.x(i).toDouble())
        val nextY = mapY(points.y(i).toDouble())
        if (abs(nextX) > 10_000_000.0 || abs(nextY) > 10_000_000.0) return null
        result.add(nextX.toFloat(), nextY.toFloat(), points.timeMs(i), points.pressure(i), points.tilt(i),
          points.orientation(i))
      }
      stroke.copy(width = stroke.width * mean, points = result.build())
    }
    return page.copy(strokes = strokes, images = images,
      text = if (images === page.images) page.text else page.text.pinPhotos(selected))
  }

  private fun turnAndScale(
    page: NotePage,
    selected: Set<String>,
    selection: Selection,
    scale: Float,
    degrees: Float,
    cx: Double,
    cy: Double,
    strokeWidth: Float? = null,
  ): NotePage? {
    val turn = Turn(degrees)
    if (scale == 1f && turn.degrees == 0.0) return page
    val u = turn.cosine * scale
    val v = turn.sine * scale
    fun mapX(x: Double, y: Double) = cx + (u * (x - cx) - v * (y - cy))
    fun mapY(x: Double, y: Double) = cy + (v * (x - cx) + u * (y - cy))

    val images = page.images.edited(selection.images) { image ->
      if (image.locked || image.id !in selected) return@edited image
      val x = image.left + image.width * .5
      val y = image.top + image.height * .5
      val width = image.width.toDouble() * scale
      val height = image.height.toDouble() * scale
      val left = mapX(x, y) - width * .5
      val top = mapY(x, y) - height * .5
      if (!validOrigin(left, top)) return null
      val rotation = if (turn.degrees == 0.0) image.rotation
        else ((image.rotation.toDouble() % 360.0 + turn.degrees) % 360.0).toFloat()
      image.copy(left = left.toFloat(), top = top.toFloat(), width = width.toFloat(), height = height.toFloat(),
        rotation = rotation)
    }
    val strokes = page.strokes.edited(selection.strokes) { stroke ->
      if (stroke.id !in selected) return@edited stroke
      val points = stroke.points
      val result = InkPoints.Builder(points.size)
      for (i in 0 until points.size) {
        val x = points.x(i).toDouble()
        val y = points.y(i).toDouble()
        val nextX = mapX(x, y)
        val nextY = mapY(x, y)
        if (abs(nextX) > 10_000_000.0 || abs(nextY) > 10_000_000.0) return null
        result.add(nextX.toFloat(), nextY.toFloat(), points.timeMs(i), points.pressure(i),
          points.tilt(i), points.orientation(i))
      }
      val nextWidth = if (strokeWidth != null && stroke.brush != Brush.TAPE) strokeWidth else stroke.width * scale
      stroke.copy(width = nextWidth, points = result.build())
    }
    return page.copy(strokes = strokes, images = images,
      text = if (images === page.images) page.text else page.text.pinPhotos(selected))
  }

  fun duplicate(page: NotePage, selected: Set<String>): NotePage? {
    val selection = page.measure(selected, 1f, duplicate = true) ?: return null
    val shift = page.width / 60f
    val images = page.images.edited(selection.images, append = true) { image ->
      if (image.locked || image.id !in selected) return@edited image
      val left = image.left.toDouble() + shift
      val top = image.top.toDouble() + shift
      if (!validOrigin(left, top)) return null
      image.copy(id = newId(), left = left.toFloat(), top = top.toFloat())
    }
    val strokes = page.strokes.edited(selection.strokes, append = true) { stroke ->
      if (stroke.id !in selected) return@edited stroke
      val points = stroke.points
      for (i in 0 until points.size) {
        if (points.x(i).toDouble() + shift > 10_000_000.0 || points.y(i).toDouble() + shift > 10_000_000.0) return null
      }
      stroke.copy(id = newId(), points = points.translated(shift, shift), audio = null)
    }
    return page.copy(strokes = strokes, images = images)
  }

  private class Selection(val strokes: Int, val images: Int, val bounds: Bounds)

  // Count originals and any copies before allocating point buffers. The caller owns cross-page budgets.
  private fun NotePage.measure(
    selected: Set<String>,
    scale: Float,
    duplicate: Boolean,
    strokeWidth: Float? = null,
  ): Selection? {
    if (selected.isEmpty() || width !in 1f..100_000f || height !in 1f..10_000_000f) return null
    if (strokes.size > NotebookDocument.MAX_STROKES) return null
    val bounds = Bounds()
    var strokeCount = 0
    var imageCount = 0
    var samples = 0L
    for (stroke in strokes) {
      samples += stroke.points.size
      if (stroke.id in selected) {
        val targetWidth = if (strokeWidth != null && stroke.brush != Brush.TAPE) strokeWidth else stroke.width * scale
        if (stroke.width !in .01f..1024f || targetWidth !in .01f..1024f) return null
        strokeCount++
        if (duplicate) {
          if (strokes.size + strokeCount > NotebookDocument.MAX_STROKES) return null
          samples += stroke.points.size
        } else bounds.include(stroke)
      }
      if (samples > NotebookDocument.MAX_POINTS) return null
    }
    for (image in images) {
      if (image.locked || image.id !in selected) continue
      if (!image.rotation.isFinite() || !validOrigin(image.left.toDouble(), image.top.toDouble())) return null
      if (image.width !in .01f..100_000f || image.height !in .01f..100_000f ||
        image.width * scale !in .01f..100_000f || image.height * scale !in .01f..100_000f) return null
      with(image.crop) {
        if (!(left >= 0f && left < right && right <= 1f && top >= 0f && top < bottom && bottom <= 1f)) return null
      }
      imageCount++
      if (duplicate && imageCount > Int.MAX_VALUE - images.size) return null
      if (!duplicate) bounds.include(image)
    }
    if (imageCount == 0 && strokeCount == 0) return null
    return Selection(strokeCount, imageCount, bounds)
  }

  private fun validOrigin(x: Double, y: Double) = x in -100_000.0..100_000.0 && y in -100_000.0..10_000_000.0

  private class Turn(angle: Float) {
    val degrees = angle.toDouble() % 360.0
    private val radians = Math.toRadians(degrees)
    // Keep the zero component exact even for points millions of sheet units from the pivot.
    val cosine = if (abs(degrees % 180.0) == 90.0) 0.0 else cos(radians)
    val sine = if (degrees % 180.0 == 0.0) 0.0 else sin(radians)
  }

  private class Bounds {
    private var left = Double.POSITIVE_INFINITY
    private var top = Double.POSITIVE_INFINITY
    private var right = Double.NEGATIVE_INFINITY
    private var bottom = Double.NEGATIVE_INFINITY
    val centerX get() = (left + right) * .5
    val centerY get() = (top + bottom) * .5

    fun offsetX(width: Float) = offset(left, right, width)
    fun offsetY(height: Float) = offset(top, bottom, height)

    private fun offset(first: Double, last: Double, extent: Float): Float? {
      if (last - first > extent + 0.0001) return null
      return when {
        first < 0 -> -first.toFloat()
        last > extent -> (extent - last).toFloat()
        else -> 0f
      }
    }

    fun include(stroke: PenStroke) {
      val radius = stroke.width * .5
      val points = stroke.points
      for (i in 0 until points.size) {
        include(points.x(i).toDouble(), points.y(i).toDouble(), radius, radius)
      }
    }

    fun include(image: PageImage) {
      // The frame already describes the cropped image on paper. Crop is in source coordinates.
      val turn = Turn(image.rotation)
      val c = abs(turn.cosine)
      val s = abs(turn.sine)
      val w = image.width * .5
      val h = image.height * .5
      include(image.left + w, image.top + h, c * w + s * h, s * w + c * h)
    }

    fun include(x: Double, y: Double, rx: Double, ry: Double) {
      left = minOf(left, x - rx)
      right = maxOf(right, x + rx)
      top = minOf(top, y - ry)
      bottom = maxOf(bottom, y + ry)
    }
  }

  private inline fun <T> List<T>.edited(count: Int, append: Boolean = false, change: (T) -> T): List<T> {
    if (count == 0) return this
    val result = ArrayList<T>(if (append) size + count else size)
    if (append) result.addAll(this)
    for (original in this) {
      val edited = change(original)
      if (!append || edited !== original) result.add(edited)
    }
    return result
  }
}
