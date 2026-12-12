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

internal class Eraser(path: List<SheetPoint>, private val radius: Float, private val whole: Boolean) {
  private val gesture = EdgeIndex(path, closed = false)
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
      var index = 0
      while (true) {
        val key = "${page.id}/${stroke.id}/$fingerprint/$start/${index++}"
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
      if (into.size == first + 1) fingerprint = stroke.points.hashCode()
      val id = if (first == into.size) stroke.id else fragmentId(stroke, fingerprint, from)
      into.add(stroke.fragment(id, from, to))
    }
  }

  private inline fun cut(stroke: PenStroke, keep: (Double, Double) -> Unit): Boolean {
    if (stroke.brush != Brush.TAPE) return cutRound(stroke, keep)
    val first = TapeCap(stroke, atStart = true)
    val start = first.contact(gesture, radius.toDouble())
    if (first.dot) return start > 0
    val last = TapeCap(stroke, atStart = false)
    val end = last.contact(gesture, radius.toDouble())
    if (start == 0.0 && end == 0.0) return cutRound(stroke, keep)
    if (whole) return true
    val from = first.inset(start)
    val to = last.inset(end)
    if (from < to) {
      val trimmed = cutRound(stroke) { a, b ->
        val left = max(a, from)
        val right = min(b, to)
        if (left < right) keep(left, right)
      }
      if (!trimmed) keep(from, to)
    }
    return true
  }

  private inline fun cutRound(stroke: PenStroke, keep: (Double, Double) -> Unit): Boolean {
    val contactRadius = radius + stroke.width * 0.5
    val last = stroke.points.size - 1
    var visibleFrom = 0.0
    stroke.points.forEachSegment { i, x, y, nextX, nextY ->
      val covered = gesture.contacts(x, y, nextX, nextY, contactRadius) { start, end ->
        if (whole || (start == 0.0 && end == 1.0)) return@contacts true
        if (end > start) cuts.add(Cut(start, end))
        false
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
}

private fun PenStroke.fragment(id: String, from: Double, to: Double): PenStroke {
  val first = from.toInt() + 1
  val last = ceil(to).toInt() - 1
  val start = points.timeAt(from)
  val end = points.timeAt(to)
  val builder = InkPoints.Builder(last - first + 3)
  points.addBoundary(builder, from, 0)
  for (i in first..last) {
    builder.add(points.x(i), points.y(i), points.timeMs(i) - start,
      points.pressure(i), points.tilt(i), points.orientation(i))
  }
  points.addBoundary(builder, to, end - start)
  val trimmed = audio?.run {
    val origin = points.timeMs(0)
    fun audioTime(time: Int) = startMs + minOf(endMs - startMs, (time - origin).toLong())
    copy(startMs = audioTime(start), endMs = audioTime(end))
  }
  return copy(id = id, points = builder.build(), audio = trimmed)
}

private fun InkPoints.timeAt(position: Double): Int {
  val i = position.toInt()
  if (position == i.toDouble()) return timeMs(i)
  return timeMs(i) + ((position - i) * (timeMs(i + 1) - timeMs(i))).roundToInt()
}

private fun InkPoints.addBoundary(builder: InkPoints.Builder, position: Double, time: Int) {
  val i = position.toInt()
  val t = position - i
  if (t == 0.0) {
    builder.add(x(i), y(i), time, pressure(i), tilt(i), orientation(i))
    return
  }
  fun interpolate(a: Float, b: Float) = (a + (b.toDouble() - a) * t).toFloat()
  fun channel(a: Float?, b: Float?) = if (a == null || b == null) null else interpolate(a, b)
  builder.add(interpolate(x(i), x(i + 1)), interpolate(y(i), y(i + 1)), time,
    channel(pressure(i), pressure(i + 1)), channel(tilt(i), tilt(i + 1)),
    angle(orientation(i), orientation(i + 1), t))
}

private fun angle(a: Float?, b: Float?, t: Double): Float? {
  if (a == null || b == null) return null
  val delta = b.toDouble() - a
  if (abs(delta) <= PI) return (a + t * delta).toFloat()
  val value = a + t * atan2(sin(delta), cos(delta))
  return atan2(sin(value), cos(value)).toFloat()
}
