package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import java.util.UUID
import kotlin.math.*

/** With neither filter selected the eraser applies to all ink. Selected filters form a union. */
internal fun Brush.matchesEraser(highlighterOnly: Boolean, tapeOnly: Boolean): Boolean =
  (!highlighterOnly && !tapeOnly) || (highlighterOnly && this == Brush.HIGHLIGHTER) ||
    (tapeOnly && this == Brush.TAPE)

/** A completed cut can arrive after a page change. This transient mapping applies to
 * the edit only. Committed fragments are ordinary, independently editable strokes. */
internal class ErasedStrokes(
  private val result: List<PenStroke>,
  val parents: Map<String, String>,
) : AbstractList<PenStroke>(), RandomAccess {
  override val size get() = result.size
  override fun get(index: Int) = result[index]
}

/** An extra sample on a straight pass must not move a pressure-dependent cut to that sample.
 * Keep the two extremes, but never join a turn, a backtrack or a break between visits. */
internal fun straightSections(path: List<SheetPoint>, lead: SheetPoint? = null): List<SheetPoint> {
  if (lead == null && path.size <= 2) return path
  val result = ArrayList<SheetPoint>(path.size + 1)
  if (lead != null && path.size > 1 && straight(lead, path[0], path[1])) result.add(lead)
  for (point in path) {
    val end = result.lastIndex
    if (end >= 0 && result[end] == point) continue
    if (end > 0 && straight(result[end - 1], result[end], point)) {
      result[end] = point
      continue
    }
    result.add(point)
  }
  return result
}

private fun straight(a: SheetPoint, b: SheetPoint, c: SheetPoint): Boolean {
  val dx = c.x - a.x
  val dy = c.y - a.y
  val cross = dx * (b.y - a.y) - dy * (b.x - a.x)
  return abs(cross) <= 1e-9 * max(abs(dx), abs(dy)) &&
    (b.x - a.x) * (c.x - b.x) + (b.y - a.y) * (c.y - b.y) > 0.0
}

/** A long original is immutable for the duration of a pass. Share its bounds between successive cuts. */
internal class EraserBlocks(points: InkPoints) {
  private val bounds = FloatArray(((points.size - 2) / COUNT + 1) * 4)

  init {
    for (i in 0 until points.size - 1 step COUNT) {
      val offset = i / COUNT * 4
      var left = points.x(i)
      var top = points.y(i)
      var right = left
      var bottom = top
      for (j in i + 1..minOf(points.size - 1, i + COUNT)) {
        val x = points.x(j)
        val y = points.y(j)
        left = minOf(left, x)
        top = minOf(top, y)
        right = maxOf(right, x)
        bottom = maxOf(bottom, y)
      }
      bounds[offset] = left
      bounds[offset + 1] = top
      bounds[offset + 2] = right
      bounds[offset + 3] = bottom
    }
  }

  fun outside(index: Int, pad: Double, area: EdgeIndex): Boolean {
    val offset = index / COUNT * 4
    return area.outside(bounds[offset] - pad, bounds[offset + 1] - pad,
      bounds[offset + 2] + pad, bounds[offset + 3] + pad)
  }

  companion object { const val COUNT = 256 }
}

internal class Eraser @JvmOverloads constructor(
  path: List<SheetPoint>, private val radius: Float, private val whole: Boolean,
  private val window: EraserWindow? = null, recent: List<SheetPoint> = path,
) {
  private val gesture = EdgeIndex(path, closed = false)
  private val active = if (recent.first() == path.first()) gesture else EdgeIndex(recent, closed = false)
  private val cuts = ArrayList<Cut>()
  private data class Cut(val start: Double, val end: Double)

  fun erase(page: NotePage, highlighterOnly: Boolean, tapeOnly: Boolean): NotePage {
    var changed = false
    val strokes = ArrayList<PenStroke>(page.strokes.size)
    val ids by lazy {
      page.strokes.mapTo(hashSetOf(page.id)) { it.id }.also { used -> page.images.mapTo(used) { it.id } }
    }
    val parents = hashMapOf<String, String>()
    fun fragmentId(stroke: PenStroke, fingerprint: Int, start: Double): String {
      val stored = stroke.points.cutKey(start)
      var index = 0
      while (true) {
        val key = "${page.id}/${stroke.id}/$fingerprint/$stored/${index++}"
        val id = UUID.nameUUIDFromBytes(key.toByteArray()).toString()
        if (ids.add(id)) {
          parents[id] = stroke.id
          return id
        }
      }
    }

    var pointCount = 0
    for (stroke in page.strokes) {
      val first = strokes.size
      val enabled = stroke.brush.matchesEraser(highlighterOnly, tapeOnly)
      val touched = enabled && pieces(stroke, strokes, ::fragmentId)
      if (strokes.size > NotebookDocument.MAX_STROKES) return page
      when {
        !touched -> strokes.add(stroke)
        strokes.size == first + 1 && strokes[first] == stroke -> strokes[first] = stroke
        else -> changed = true
      }
      for (i in first until strokes.size) pointCount += strokes[i].points.size
      if (pointCount > NotebookDocument.MAX_POINTS || strokes.size > NotebookDocument.MAX_STROKES) return page
    }
    if (!changed) return page
    return page.copy(strokes = if (parents.isEmpty()) strokes else ErasedStrokes(strokes, parents))
  }

  /**
   * Adds to [into] what remains of one stroke and returns whether the gesture touched it. The first piece keeps the
   * stroke's id, the others get [fragmentId] (stroke, fingerprint of its points, start of the piece). Shared by the
   * whole-gesture [erase] and by the live eraser, so both cut and name pieces the same way.
   */
  fun pieces(stroke: PenStroke, into: MutableList<PenStroke>, fragmentId: (PenStroke, Int, Double) -> String): Boolean {
    val first = into.size
    var fingerprint = 0
    return cut(stroke) { from, to ->
      if (stroke.points.collapsedBetweenCuts(from, to)) return@cut
      if (into.size == first + 1) fingerprint = stroke.points.hashCode()
      val id = if (first == into.size) stroke.id else fragmentId(stroke, fingerprint, from)
      into.add(stroke.fragment(id, from, to))
    }
  }

  private fun contact(
    stroke: PenStroke, i: Int, x: Double, y: Double, nextX: Double, nextY: Double, from: Double, to: Double,
  ): Boolean {
    if (window != null && !window.clip(stroke, i, x, y, nextX, nextY, from, to)) return false
    val start = window?.start ?: from
    val end = window?.end ?: to
    if (whole || (start == 0.0 && end == 1.0)) return true
    if (end > start) cuts.add(Cut(start, end))
    return false
  }

  private inline fun nearSegments(
    points: InkPoints, first: Int, through: Int, blocks: EraserBlocks?, pad: Double, intervals: List<EraseGesture.Section>?,
    visit: (Int, Double, Double, Double, Double) -> Unit,
  ) {
    if (intervals == null) return points.forEachSegment(first, through, visit)
    // The ink in a deleted loop can still be directly under the eraser. Skip the deleted
    // sample intervals themselves, even if their bounding box overlaps the two surviving ends.
    var cursor = first
    val size = EraserBlocks.COUNT
    for (part in intervals) {
      val begin = maxOf(cursor, part.from.toInt())
      val end = ceil(part.to).toInt()
      if (end <= begin) continue
      if (blocks == null) points.forEachSegment(begin, end, visit)
      else for (i in begin / size * size until end step size) {
        if (!blocks.outside(i, pad, active)) {
          points.forEachSegment(maxOf(i, begin), minOf(i + size, end), visit)
        }
      }
      cursor = end
    }
  }

  fun cut(
    stroke: PenStroke, first: Int = 0, through: Int = stroke.points.size - 1, blocks: EraserBlocks? = null,
    intervals: List<EraseGesture.Section>? = null, keep: (Double, Double) -> Unit,
  ): Boolean {
    val square = stroke.brush == Brush.TAPE || stroke.brush == Brush.HIGHLIGHTER
    val halfSide = stroke.width * 0.5
    val round = !square && stroke.brush != Brush.MONOLINE
    val saturated = round && !whole && stroke.fullAttributes()
    val limit = radius + stroke.width * 1.2
    var lastRadius = 0.0
    var lastIndex = -1
    val last = stroke.points.size - 1
    var visibleFrom = 0.0
    nearSegments(stroke.points, first, through, blocks, limit, intervals) { i, x, y, nextX, nextY ->
      val covered = if (square) {
        gesture.contactsSquare(x, y, nextX, nextY, halfSide, radius.toDouble()) { start, end ->
          contact(stroke, i, x, y, nextX, nextY, start, end)
        }
      } else {
        // The renderer joins two round tips along their common tangents.
        // Only compute their pressure and incline for nearby segments.
        if (active.outside(minOf(x, nextX) - limit, minOf(y, nextY) - limit,
            maxOf(x, nextX) + limit, maxOf(y, nextY) + limit)) return@nearSegments
        val firstRadius = when {
          !round -> radius + halfSide
          i == lastIndex -> lastRadius
          else -> radius + stroke.tipRadius(i).toDouble()
        }
        lastIndex = minOf(last, i + 1)
        lastRadius = if (round && i != lastIndex) radius + stroke.tipRadius(lastIndex).toDouble() else firstRadius
        gesture.contactsWithEdge(x, y, nextX, nextY, firstRadius, lastRadius) { edge, start, end ->
          if (!saturated || end <= start || last == 0) contact(stroke, i, x, y, nextX, nextY, start, end)
          else if (window != null && !window.clip(stroke, i, x, y, nextX, nextY, start, end)) false
          else {
            // No slot for the exact radii. Keep all foreign attributes intact and leave
            // enough room at this edge for the nib that the unmodified sensors will draw.
            val low = boundary(stroke, i, edge, start, 0.0, firstRadius, lastRadius)
            val high = boundary(stroke, i, edge, end, 1.0, firstRadius, lastRadius)
            contact(stroke, i, x, y, nextX, nextY, low, high)
          }
        }
      }
      if (covered) {
        if (whole || last == 0) return true
        if (visibleFrom < i) keep(visibleFrom, i.toDouble())
        visibleFrom = i + 1.0
      } else if (cuts.isNotEmpty()) {
        if (cuts.size > 1) cuts.sortBy { it.start }
        for (cut in cuts) {
          val start = i + cut.start
          if (start > visibleFrom) keep(visibleFrom, start)
          visibleFrom = maxOf(visibleFrom, i + cut.end)
        }
      }
      cuts.clear()
    }
    if (visibleFrom == 0.0) return false
    if (visibleFrom < last) keep(visibleFrom, last.toDouble())
    return true
  }

  private fun boundary(
    stroke: PenStroke, i: Int, edge: Edge, t: Double, outside: Double, r0: Double, r1: Double,
  ): Double {
    if (t <= 0.0 || t >= 1.0) return t
    val p = stroke.points
    val x = p.x(i).toDouble()
    val y = p.y(i).toDouble()
    val dx = p.x(i + 1) - x
    val dy = p.y(i + 1) - y
    val direction = if (stroke.brush == Brush.FOUNTAIN) atan2(dy.toFloat(), dx.toFloat()) else 0f
    fun reach(at: Double): Double = radius.toDouble() + stroke.nibRadius(
      p.boundaryPressure(i, at, limited = true), channel(p.tilt(i), p.tilt(i + 1), at),
      if (stroke.brush == Brush.FOUNTAIN) angle(p.orientation(i), p.orientation(i + 1), at) else null, direction,
    )
    val nib = reach(t)
    if (nib <= r0 + (r1 - r0) * t + 1e-6) return t
    fun meets(at: Double, r: Double): Boolean {
      val px = x + dx * at - edge.a.x
      val py = y + dy * at - edge.a.y
      val u = if (edge.length == 0.0) 0.0 else
        ((px * edge.dx + py * edge.dy) / (edge.length * edge.length)).coerceIn(0.0, 1.0)
      val ax = px - u * edge.dx
      val ay = py - u * edge.dy
      return ax * ax + ay * ay < r * r
    }
    if (!meets(t, nib)) return t
    var clear = outside
    var covered = t
    repeat(32) {
      val mid = (clear + covered) * .5
      if (meets(mid, reach(mid))) covered = mid else clear = mid
    }
    return clear
  }
}

/** Name a child by its stored boundary. Sub-ulp differences in a projection are not new fragments. */
internal fun InkPoints.cutKey(position: Double): String {
  val i = position.toInt()
  val t = position - i
  if (t == 0.0) return position.toString()
  val x = interpolate(x(i), x(i + 1), t)
  val y = interpolate(y(i), y(i + 1), t)
  return "$i/$x/$y/${timeAt(position)}"
}

/** A vanishing interval between two cuts must not be redrawn as a full-size stationary tap. */
internal fun InkPoints.collapsedBetweenCuts(from: Double, to: Double): Boolean {
  if (to - from >= 2.0 || timeAt(from) != timeAt(to)) return false
  val i = from.toInt()
  val j = ceil(to).toInt()
  if (i == j || ceil(from) < floor(to)) return false
  val firstX = interpolate(x(i), x(i + 1), from - i)
  val firstY = interpolate(y(i), y(i + 1), from - i)
  val lastX = interpolate(x(j), x(j - 1), j - to)
  val lastY = interpolate(y(j), y(j - 1), j - to)
  if (firstX != lastX || firstY != lastY) return false
  if (j == i + 2 && (x(i + 1) != firstX || y(i + 1) != firstY)) return false
  // Genuine stationary samples (possibly with different pressure) still represent ink.
  return x(i) != firstX || y(i) != firstY || x(j) != lastX || y(j) != lastY
}

internal fun PenStroke.fragment(id: String, from: Double, to: Double): PenStroke {
  val first = from.toInt() + 1
  val last = ceil(to).toInt() - 1
  val start = points.timeAt(from)
  val end = points.timeAt(to)
  val builder = InkPoints.Builder(last - first + 3)
  val limited = (brush == Brush.PENCIL || brush == Brush.BRUSH || brush == Brush.FOUNTAIN) && fullAttributes()
  points.addBoundary(builder, from, 0, limited)
  for (i in first..last) {
    builder.add(points.x(i), points.y(i), points.timeMs(i) - start,
      points.pressure(i), points.tilt(i), points.orientation(i))
  }
  points.addBoundary(builder, to, end - start, limited)
  val trimmed = audio?.run {
    val origin = points.timeMs(0)
    fun audioTime(time: Int) = startMs + minOf(endMs - startMs, (time - origin).toLong())
    copy(startMs = audioTime(start), endMs = audioTime(end))
  }
  return copy(id = id, points = builder.build(), audio = trimmed).withCutNibs(this, from, to)
}

private fun InkPoints.timeAt(position: Double): Int {
  val i = position.toInt()
  if (position == i.toDouble()) return timeMs(i)
  return timeMs(i) + ((position - i) * (timeMs(i + 1) - timeMs(i))).roundToInt()
}

private fun PenStroke.fullAttributes() = storedAttributes.size >= 32 && storedAttributes.none(CutRadii::known)

/** Only when every attribute belongs to another writer, interpolate the pressure that the
 * renderer actually used at an unmeasured end. Never replace a recorded sample, and keep
 * pressure absent if neither end was measured. */
private fun InkPoints.boundaryPressure(i: Int, t: Double, limited: Boolean): Float? {
  val a = pressure(i)
  val b = pressure(i + 1)
  if (limited && (a != null || b != null)) return interpolate(a ?: .5f, b ?: .5f, t)
  return channel(a, b, t)
}

private fun InkPoints.addBoundary(builder: InkPoints.Builder, position: Double, time: Int, limited: Boolean) {
  val i = position.toInt()
  val t = position - i
  if (t == 0.0) {
    builder.add(x(i), y(i), time, pressure(i), tilt(i), orientation(i))
    return
  }
  val px = interpolate(x(i), x(i + 1), t)
  val py = interpolate(y(i), y(i + 1), t)
  // Reapplying a tangent can move its parameter a fraction of a Float unit. Keep the existing
  // sensor readings when the point and the clock are still exactly the recorded sample.
  val nearest = if (t <= .5) i else i + 1
  if (px == x(nearest) && py == y(nearest) && timeAt(position) == timeMs(nearest) &&
    (x(i) != x(i + 1) || y(i) != y(i + 1))) {
    builder.add(px, py, time, pressure(nearest), tilt(nearest), orientation(nearest))
    return
  }
  builder.add(px, py, time, boundaryPressure(i, t, limited), channel(tilt(i), tilt(i + 1), t),
    angle(orientation(i), orientation(i + 1), t))
}

private fun interpolate(a: Float, b: Float, t: Double) = (a + (b.toDouble() - a) * t).toFloat()

private fun channel(a: Float?, b: Float?, t: Double) =
  if (a == null || b == null) null else interpolate(a, b, t)

private fun angle(a: Float?, b: Float?, t: Double): Float? {
  if (a == null || b == null) return null
  val delta = b.toDouble() - a
  if (abs(delta) <= PI) return (a + t * delta).toFloat()
  val value = a + t * atan2(sin(delta), cos(delta))
  return atan2(sin(value), cos(value)).toFloat()
}
