package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.editing.pinPhotos
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.*

object InkEdits {
  fun erase(
    page: NotePage,
    path: List<SheetPoint>,
    radius: Float,
    highlighterOnly: Boolean,
    wholeStroke: Boolean,
    tapeOnly: Boolean = false,
  ): NotePage {
    if (path.isEmpty() || page.strokes.isEmpty() || !radius.isFinite() || radius < 0f) return page
    return Eraser(if (wholeStroke) path else straightSections(path), radius, wholeStroke).erase(page, highlighterOnly, tapeOnly)
  }

  fun select(
    page: NotePage,
    polygon: List<SheetPoint>,
    pens: Boolean,
    highlighters: Boolean,
    images: Boolean,
    partial: Boolean,
    tapes: Boolean = pens,
  ): Set<String> {
    val ink = pens || highlighters || tapes
    if ((!ink && !images) || polygon.size < 3) return emptySet()
    val a = polygon.first()
    val b = polygon.firstOrNull { it.x != a.x || it.y != a.y } ?: return emptySet()
    if (polygon.none { (it.x - a.x) * (b.y - a.y) != (it.y - a.y) * (b.x - a.x) }) return emptySet()
    val lasso = EdgeIndex(polygon, closed = true)
    return buildSet {
      if (ink) for (stroke in page.strokes) {
        val enabled = when (stroke.brush) {
          Brush.HIGHLIGHTER -> highlighters
          Brush.TAPE -> tapes
          else -> pens
        }
        if (enabled && lasso.matches(stroke, partial)) add(stroke.id)
      }
      if (images) for (image in page.images) {
        if (!image.locked && lasso.matches(image, partial)) add(image.id)
      }
    }
  }

  fun move(page: NotePage, selected: Set<String>, dx: Float, dy: Float): NotePage {
    if (selected.isEmpty() || (dx == 0f && dy == 0f) || !dx.isFinite() || !dy.isFinite()) return page
    val images = page.images.editSelected { image ->
      if (image.locked || image.id !in selected) return@editSelected image
      val x = image.left + dx
      val y = image.top + dy
      if (x !in -100_000f..100_000f || y !in -100_000f..10_000_000f) return page
      image.copy(left = x, top = y)
    }
    val strokes = page.strokes.editSelected { stroke ->
      if (stroke.id !in selected) return@editSelected stroke
      val points = try {
        stroke.points.translated(dx, dy)
      } catch (_: IllegalArgumentException) {
        return page
      }
      stroke.copy(points = points)
    }
    if (images === page.images && strokes === page.strokes) return page
    return page.copy(strokes = strokes, images = images,
      text = if (images === page.images) page.text else page.text.pinPhotos(selected))
  }

  fun straighten(stroke: PenStroke): PenStroke = regularize(stroke)
}

private inline fun <T> List<T>.editSelected(edit: (T) -> T): List<T> {
  var changed: MutableList<T>? = null
  forEachIndexed { index, original ->
    val edited = edit(original)
    if (edited !== original) {
      if (changed == null) changed = toMutableList()
      changed[index] = edited
    }
  }
  return changed ?: this
}

private fun EdgeIndex.matches(stroke: PenStroke, partial: Boolean): Boolean {
  if (!stroke.width.isFinite() || stroke.width <= 0f) return false
  val points = stroke.points
  val inside = contains(points.x(0).toDouble(), points.y(0).toDouble())
  if (inside == partial) return partial
  val radius = maxOf(0.0, stroke.width * 0.5 - if (partial) 0.0 else 1e-8)
  val square = stroke.brush == Brush.TAPE || stroke.brush == Brush.HIGHLIGHTER
  points.forEachSegment { _, x0, y0, x1, y1 ->
    val hit = if (square) contactsSquare(x0, y0, x1, y1, radius) { _, _ -> true }
    else contacts(x0, y0, x1, y1, radius) { _, _ -> true }
    if (hit) return partial
  }
  return inside
}

private fun EdgeIndex.matches(image: PageImage, partial: Boolean): Boolean {
  val halfWidth = image.width * 0.5
  val halfHeight = image.height * 0.5
  val x = image.left + halfWidth
  val y = image.top + halfHeight
  val inside = contains(x, y)
  if (inside == partial) return partial
  val radians = Math.toRadians(image.rotation.toDouble() % 360.0)
  val u = cos(radians)
  val v = sin(radians)
  val padding = if (partial) 1e-8 else -1e-8
  val w = halfWidth + padding
  val h = halfHeight + padding
  val rx = abs(u) * w + abs(v) * h
  val ry = abs(v) * w + abs(u) * h
  val intersects = any(x - rx, y - ry, x + rx, y + ry) { edge ->
    val ax = edge.a.x - x
    val ay = edge.a.y - y
    clipBox(u * ax + v * ay, u * ay - v * ax, u * edge.dx + v * edge.dy, u * edge.dy - v * edge.dx,
      -w, w, -h, h) { _, _ -> true }
  }
  return if (intersects) partial else inside
}

internal inline fun InkPoints.forEachSegment(visit: (Int, Double, Double, Double, Double) -> Unit) {
  forEachSegment(0, size - 1, visit)
}

internal inline fun InkPoints.forEachSegment(
  first: Int, last: Int,
  visit: (Int, Double, Double, Double, Double) -> Unit,
) {
  var x = x(first).toDouble()
  var y = y(first).toDouble()
  if (size == 1) visit(0, x, y, x, y)
  for (i in first + 1..last) {
    val nextX = x(i).toDouble()
    val nextY = y(i).toDouble()
    visit(i - 1, x, y, nextX, nextY)
    x = nextX
    y = nextY
  }
}
