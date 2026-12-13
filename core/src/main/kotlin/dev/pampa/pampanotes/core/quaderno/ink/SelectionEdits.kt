package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.editing.pinPhotos
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object SelectionEdits {
  fun adjust(page: NotePage, selected: Set<String>, scale: Float, degrees: Float, rgb: Int?): NotePage? {
    val result = transform(page, selected, scale, degrees) ?: return null
    val placed = if (result === page) page else result.fit(selected) ?: return null
    if (rgb == null) return placed
    return placed.copy(strokes = placed.strokes.map { stroke ->
      if (stroke.id !in selected) stroke
      else stroke.copy(color = (stroke.color and 0xff000000.toInt()) or (rgb and 0xffffff))
    })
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
    page: NotePage, selected: Set<String>, selection: Selection, scale: Float, degrees: Float, cx: Double, cy: Double,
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
      stroke.copy(width = stroke.width * scale, points = result.build())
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
  private fun NotePage.measure(selected: Set<String>, scale: Float, duplicate: Boolean): Selection? {
    if (selected.isEmpty() || width !in 1f..100_000f || height !in 1f..10_000_000f) return null
    if (strokes.size > NotebookDocument.MAX_STROKES) return null
    val bounds = Bounds()
    var strokeCount = 0
    var imageCount = 0
    var samples = 0L
    for (stroke in strokes) {
      samples += stroke.points.size
      if (stroke.id in selected) {
        if (stroke.width !in .01f..1024f || stroke.width * scale !in .01f..1024f) return null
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

    private fun include(x: Double, y: Double, rx: Double, ry: Double) {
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
