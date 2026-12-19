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
    if (result === page && strokeWidth == null && brush == null) return styled
    val bounds = selection.bounds
    val pureTurn = scale == 1f && strokeWidth == null && brush == null
    return styled.fit(selected, rotationPrecision(bounds.centerX, bounds.centerY, if (pureTurn) degrees.toDouble() else 0.0))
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
    // Prefer right and down. Near a border choose the direction with room for a full step.
    val shift = page.width / 60f
    val frame = page.measure(selected, 1f, duplicate = false)?.bounds ?: return null
    frame.expandForTips(page, selected, shift)
    val dx = frame.awayX(shift, page.width)
    val dy = frame.awayY(shift, page.height)
    val inside = frame.fitsAfterMove(dx, dy, page)
    val result = duplicate(page, selected, dx, dy, inside) ?: return null
    if (inside) return result
    val ids = buildSet {
      for (i in page.strokes.size until result.strokes.size) add(result.strokes[i].id)
      for (i in page.images.size until result.images.size) add(result.images[i].id)
    }
    return result.fit(ids)
  }

  private fun NotePage.fit(selected: Set<String>, precision: Double = .0001): NotePage? {
    val frame = measure(selected, 1f, duplicate = false)?.bounds ?: return null
    frame.expandForTips(this, selected, 0f)
    val dx = frame.offsetX(width, precision) ?: return null
    val dy = frame.offsetY(height, precision) ?: return null
    val placed = if (dx == 0f && dy == 0f) this else
      InkEdits.move(this, selected, dx, dy).takeUnless { it === this } ?: return null
    if (frame.right - frame.left < width - precision && frame.bottom - frame.top < height - precision) return placed
    // At full width a rigid translation may still leave both endpoints
    // just outside after Float rounding. Store edge samples rounded inward
    // so the result remains transferable to a sheet of exactly this size.
    var changed: MutableList<PenStroke>? = null
    for ((index, stroke) in placed.strokes.withIndex()) if (stroke.id in selected) {
      val points = stroke.points
      var builder: InkPoints.Builder? = null
      val limit = stroke.radiusLimit(stroke.width)
      for (i in 0 until points.size) {
        val x = points.x(i)
        val y = points.y(i)
        var px = x
        var py = y
        if (x < limit || y < limit || width - x < limit || height - y < limit) {
          val r = maxOf(stroke.width * .5, stroke.transferRadius(i))
          px = inward(x, r, width, precision) ?: return null
          py = inward(y, r, height, precision) ?: return null
        }
        if (builder == null && (px != x || py != y)) {
          builder = InkPoints.Builder(points.size)
          for (j in 0 until i) builder.add(points.x(j), points.y(j), points.timeMs(j), points.pressure(j),
            points.tilt(j), points.orientation(j))
        }
        builder?.add(px, py, points.timeMs(i), points.pressure(i), points.tilt(i), points.orientation(i))
      }
      if (builder != null) {
        if (changed == null) changed = placed.strokes.toMutableList()
        changed[index] = stroke.copy(points = builder.buildOwned())
      }
    }
    return if (changed == null) placed else placed.copy(strokes = changed)
  }

  private fun inward(value: Float, radius: Double, extent: Float, tolerance: Double): Float? {
    val end = extent - radius
    if (value >= radius && value <= end) return value
    if (value < radius - tolerance || value > end + tolerance) return null
    val low = radius.toFloat().let { if (it < radius) Math.nextUp(it) else it }
    val high = end.toFloat().let { if (it > end) Math.nextDown(it) else it }
    return if (low <= high) value.coerceIn(low, high) else null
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
    return turned.fit(selected, rotationPrecision(pivotX, pivotY, degrees.toDouble()))
  }

  /** A gesture keeps the original samples and a small envelope per block.
   * The envelopes only exclude work. They never decide that a turn does
   * not fit, regardless of how many samples are selected. */
  class RotationFrame internal constructor(
    private val strokes: List<PenStroke>,
    private val images: List<PageImage>,
  ) {
    private val blocks = FloatArray(strokes.sumOf { (it.points.size + BLOCK - 1) / BLOCK } * 4)

    private val steps = FloatArray(blocks.size / 4)

    init {
      var index = 0
      for (stroke in strokes) {
        val points = stroke.points
        repeat((points.size + BLOCK - 1) / BLOCK) { block ->
          val start = block * BLOCK
          val end = minOf(points.size, start + BLOCK)
          points.positionBounds(blocks, index, start, end)
          val horizontal = blocks[index + 1] == blocks[index + 3]
          if (stroke.brush == Brush.FOUNTAIN && (horizontal || blocks[index] == blocks[index + 2])) {
            steps[index / 4] = points.uniformStep(start, end, horizontal)
          }
          index += 4
        }
      }
    }

    fun offset(degrees: Float, pivotX: Double, pivotY: Double, width: Float, height: Float): FloatArray? =
      fit(Turn(degrees), 1f, 1f, pivotX, pivotY, width, height)

    fun stretchOffset(sx: Float, sy: Float, pivotX: Double, pivotY: Double, width: Float, height: Float): FloatArray? {
      if (!sx.isFinite() || !sy.isFinite() || sx <= 0f || sy <= 0f) return null
      if (sx != sy && images.any { !canStretchAxes(it) }) return null
      return fit(Turn(0f), sx, sy, pivotX, pivotY, width, height)
    }

    private fun fit(
      turn: Turn, sx: Float, sy: Float, cx: Double, cy: Double, width: Float, height: Float,
    ): FloatArray? {
      val mean = sqrt(sx.toDouble() * sy).toFloat()
      val u = turn.cosine * sx
      val v = turn.sine
      val w = turn.cosine * sy
      // Round exactly where the stored stroke and image coordinates round.
      fun x(px: Double, py: Double) = (cx + (u * (px - cx) - v * (py - cy))).toFloat()
      fun y(px: Double, py: Double) = (cy + (v * (px - cx) + w * (py - cy))).toFloat()
      val exact = Bounds()
      for (image in images) {
        val mx = image.left + image.width * .5
        val my = image.top + image.height * .5
        val sideways = abs(image.rotation % 180f) == 90f
        val iw = image.width.toDouble() * (if (sideways) sy else sx)
        val ih = image.height.toDouble() * (if (sideways) sx else sy)
        val rotation = if (turn.degrees == 0.0) image.rotation
          else ((image.rotation.toDouble() % 360.0 + turn.degrees) % 360.0).toFloat()
        exact.include((cx + (u * (mx - cx) - v * (my - cy)) - iw * .5).toFloat(),
          (cy + (v * (mx - cx) + w * (my - cy)) - ih * .5).toFloat(), iw.toFloat(), ih.toFloat(), rotation)
      }
      val outer = Bounds()
      val nib = FountainPreview()
      // First find the greatest possible translation in either direction.
      // Then inspect samples only where a tip could cross the paper edge,
      // including the opposite edge after that translation.
      for (pass in 0..1) {
        var index = 0
        val safeLeft = maxOf(0.0, outer.right - width, exact.right - width)
        val safeTop = maxOf(0.0, outer.bottom - height, exact.bottom - height)
        val safeRight = width + minOf(0.0, outer.left, exact.left)
        val safeBottom = height + minOf(0.0, outer.top, exact.top)
        for (stroke in strokes) {
          val points = stroke.points
          val size = stroke.width * mean
          if (size !in .01f..1024f) return null
          val half = size * .5
          val limit = stroke.radiusLimit(size)
          val count = (points.size + BLOCK - 1) / BLOCK
          for (block in 0 until count) {
            val start = block * BLOCK
            val left = blocks[index++].toDouble()
            val top = blocks[index++].toDouble()
            val right = blocks[index++].toDouble()
            val bottom = blocks[index++].toDouble()
            val minX = x(if (u >= 0) left else right, if (v >= 0) bottom else top).toDouble()
            val minY = y(if (v >= 0) left else right, if (w >= 0) top else bottom).toDouble()
            val maxX = x(if (u >= 0) right else left, if (v >= 0) top else bottom).toDouble()
            val maxY = y(if (v >= 0) right else left, if (w >= 0) bottom else top).toDouble()
            if (pass == 0) {
              outer.include(minX, minY, limit, limit)
              outer.include(maxX, maxY, limit, limit)
              continue
            }
            // The samples already inspected can only push a required
            // translation further. A block within the current extremes
            // in the constrained directions cannot change the result.
            if (minX - limit >= minOf(safeLeft, exact.left) && minY - limit >= minOf(safeTop, exact.top) &&
              maxX + limit <= maxOf(safeRight, exact.right) && maxY + limit <= maxOf(safeBottom, exact.bottom)) continue
            fun atX(i: Int) = x(points.x(i).toDouble(), points.y(i).toDouble())
            fun atY(i: Int) = y(points.x(i).toDouble(), points.y(i).toDouble())
            // At a quarter turn the box of a line is exact. Use one
            // radius only if rounding cannot collapse a pair of neighbours.
            val step = steps[index / 4 - 1]
            if ((u == 0.0 || v == 0.0) && step > 0f) {
              val horizontal = top == bottom
              val alongX = horizontal == (v == 0.0)
              val extent = if (alongX) maxOf(abs(minX), abs(maxX)) else maxOf(abs(minY), abs(maxY))
              if (step * (if (horizontal) sx else sy) > Math.ulp(extent.toFloat())) {
                val before = maxOf(0, start - 1)
                val after = minOf(points.size - 1, start + 1)
                val r = maxOf(half, nib.radius(stroke, start, atX(after) - atX(before), atY(after) - atY(before), size))
                exact.include(minX, minY, r, r)
                exact.include(maxX, maxY, r, r)
                continue
              }
            }
            for (i in start until minOf(start + BLOCK, points.size)) {
              val px = atX(i).toDouble()
              val py = atY(i).toDouble()
              if (px - limit >= minOf(safeLeft, exact.left) && px + limit <= maxOf(safeRight, exact.right) &&
                py - limit >= minOf(safeTop, exact.top) && py + limit <= maxOf(safeBottom, exact.bottom)) continue
              val radius = when (stroke.brush) {
                Brush.FOUNTAIN -> {
                  val before = maxOf(0, i - 1)
                  val after = minOf(points.size - 1, i + 1)
                  nib.radius(stroke, i, atX(after) - atX(before), atY(after) - atY(before), size)
                }
                Brush.PENCIL, Brush.BRUSH -> stroke.tipRadius(i, size).toDouble()
                else -> half
              }
              val full = maxOf(half, radius)
              exact.include(px, py, full, full)
            }
          }
        }
        if (pass == 0 && outer.inside(width, height) && exact.inside(width, height)) return floatArrayOf(0f, 0f)
      }
      val precision = rotationPrecision(cx, cy, turn.degrees)
      val dx = exact.offsetX(width, precision) ?: return null
      val dy = exact.offsetY(height, precision) ?: return null
      return floatArrayOf(dx, dy)
    }
  }

  fun rotationFrame(page: NotePage, selected: Set<String>): RotationFrame? {
    val strokes = page.strokes.filter { it.id in selected }
    val images = page.images.filter { !it.locked && it.id in selected }
    return if (strokes.isEmpty() && images.isEmpty()) null else RotationFrame(strokes, images)
  }

  private const val BLOCK = 128

  // Both Float endpoints round on the outward and the return turn.
  // One can also cross a power of two, where the spacing doubles.
  // A quarter turn maps Y to X. Far down a continuous page even 1/16
  // unit may be unrepresentable there. Keep the extra allowance strictly
  // below one Y step and store the resulting edge samples inside the page.
  private fun rotationPrecision(cx: Double, cy: Double, angle: Double = 0.0): Double {
    val rounding = (3.0 * Math.ulp(maxOf(abs(cx), abs(cy)).toFloat())).coerceIn(.00032, .0625)
    if (abs(angle % 180.0) != 90.0) return rounding
    return maxOf(rounding, Math.nextDown(Math.ulp(cy.toFloat())).toDouble())
  }

  private fun PenStroke.radiusLimit(size: Float) = when (brush) {
    Brush.FOUNTAIN -> size.toDouble()
    Brush.PENCIL, Brush.BRUSH -> size * 1.2
    else -> size * .5
  }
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
      .fit(selected, rotationPrecision(pivotX, pivotY))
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
    val shift = page.width / 60f
    return duplicate(page, selected, shift, shift)
  }

  private fun duplicate(page: NotePage, selected: Set<String>, dx: Float, dy: Float, inside: Boolean = false): NotePage? {
    val selection = page.measure(selected, 1f, duplicate = true) ?: return null
    val images = page.images.edited(selection.images, append = true) { image ->
      if (image.locked || image.id !in selected) return@edited image
      val left = image.left.toDouble() + dx
      val top = image.top.toDouble() + dy
      if (!validOrigin(left, top)) return null
      image.copy(id = newId(), left = left.toFloat(), top = top.toFloat())
    }
    val strokes = page.strokes.edited(selection.strokes, append = true) { stroke ->
      if (stroke.id !in selected) return@edited stroke
      val points = stroke.points
      if (!inside) for (i in 0 until points.size) {
        if (beyond(points.x(i).toDouble() + dx, dx) || beyond(points.y(i).toDouble() + dy, dy)) return null
      }
      stroke.copy(id = newId(), points = points.translated(dx, dy), audio = null)
    }
    return page.copy(strokes = strokes, images = images)
  }

  /** Il limite dei punti nel verso del passo: verso +∞ è quello di sempre, verso −∞ il simmetrico di `InkPoints`. */
  private fun beyond(value: Double, step: Float) = if (step < 0f) value < -10_000_000.0 else value > 10_000_000.0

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

  data class Frame(val left: Float, val top: Float, val right: Float, val bottom: Float)

  /** The handles and Duplicate use the same footprint, including pressure and tilt. */
  fun frame(page: NotePage, selected: Set<String>): Frame? {
    val bounds = page.measure(selected, 1f, duplicate = false)?.bounds ?: return null
    bounds.expandForTips(page, selected)
    return bounds.frame()
  }

  internal class Bounds {
    var left = Double.POSITIVE_INFINITY
      private set
    var top = Double.POSITIVE_INFINITY
      private set
    var right = Double.NEGATIVE_INFINITY
      private set
    var bottom = Double.NEGATIVE_INFINITY
      private set
    val centerX get() = (left + right) * .5
    val centerY get() = (top + bottom) * .5

    fun offsetX(width: Float, tolerance: Double) = offset(left, right, width, tolerance)
    fun offsetY(height: Float, tolerance: Double) = offset(top, bottom, height, tolerance)

    fun inside(width: Float, height: Float) = left >= 0.0 && right <= width && top >= 0.0 && bottom <= height

    fun awayX(shift: Float, width: Float) = away(left, right, width, shift)
    fun awayY(shift: Float, height: Float) = away(top, bottom, height, shift)

    // Compare the actual displacements after fitting to the page. A small
    // tolerance keeps an exact fit stable across Float rounding.
    private fun away(first: Double, last: Double, extent: Float, shift: Float): Float {
      if (!(shift > 0f)) return shift
      val tolerance = shift / 1000.0
      val forward = landing(first, last, extent, shift) ?: return shift
      if (abs(forward) >= shift - tolerance) return shift
      val backward = landing(first, last, extent, -shift) ?: return shift
      if (abs(backward) >= shift - tolerance) return -shift
      return if (abs(backward) > abs(forward) + tolerance) -shift else shift
    }

    private fun landing(first: Double, last: Double, extent: Float, step: Float): Double? {
      val fix = offset(first + step, last + step, extent) ?: return null
      return step.toDouble() + fix
    }

    private fun offset(first: Double, last: Double, extent: Float, tolerance: Double = .0001): Float? {
      if (last - first > extent + tolerance) return null
      if (last - first > extent) return ((extent - last - first) * .5).toFloat()
      return when {
        first < 0 -> -first.toFloat()
        last > extent -> (extent - last).toFloat()
        else -> 0f
      }
    }

    private val extents = FloatArray(4)
    private var padding = 0.0

    fun frame() = Frame(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat())

    fun covers(x: Double, y: Double, radius: Double) =
      x - radius >= left && x + radius <= right && y - radius >= top && y + radius <= bottom

    // A translated fountain stroke can round differently near a margin.
    // Avoid copying and measuring twice only when all tips have room.
    fun fitsAfterMove(dx: Float, dy: Float, page: NotePage) =
      left + dx >= padding && top + dy >= padding &&
        right + dx <= page.width - padding && bottom + dy <= page.height - padding

    fun include(stroke: PenStroke) {
      val half = stroke.width * .5
      stroke.points.positionBounds(extents)
      left = minOf(left, extents[0] - half)
      top = minOf(top, extents[1] - half)
      right = maxOf(right, extents[2] + half)
      bottom = maxOf(bottom, extents[3] + half)
      padding = maxOf(padding, stroke.width.toDouble())
    }

    /** Establish the whole nominal frame first. Even a long sorted line has
     * only a few points near its ends. For fitting, ignore tips altogether
     * when the maximum possible ink is well within the paper. */
    fun expandForTips(page: NotePage, selected: Set<String>, step: Float? = null) {
      for (stroke in page.strokes) if (stroke.id in selected) includeTips(stroke, if (step == null) null else page, step ?: 0f)
    }

    fun includeTips(stroke: PenStroke, page: NotePage? = null, step: Float = 0f) {
      val limit = when (stroke.brush) {
        Brush.FOUNTAIN -> stroke.width.toDouble()
        Brush.PENCIL, Brush.BRUSH -> stroke.width * 1.2
        else -> return
      }
      if (page != null && left >= limit + step && right <= page.width - limit - step &&
        top >= limit + step && bottom <= page.height - limit - step) return
      val points = stroke.points
      val fountain = stroke.brush == Brush.FOUNTAIN
      val half = stroke.width * .5
      var previous = -1
      var radius = 0.0
      for (i in 0 until points.size) {
        val x = points.x(i).toDouble()
        val y = points.y(i).toDouble()
        if (covers(x, y, limit)) continue
        if (previous < 0 || stroke.cutRadii != null || !points.sameTip(previous, i, fountain)) {
          radius = stroke.tipRadius(i).toDouble()
          previous = i
        }
        if (radius > half && !covers(x, y, radius)) include(x, y, radius, radius)
      }
    }

    fun include(image: PageImage) = include(image.left, image.top, image.width, image.height, image.rotation)

    // The projected rectangle already includes the crop.
    fun include(x: Float, y: Float, width: Float, height: Float, angle: Float) {
      val turn = Turn(angle)
      val c = abs(turn.cosine)
      val s = abs(turn.sine)
      val w = width * .5
      val h = height * .5
      include(x + w, y + h, c * w + s * h, s * w + c * h)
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
