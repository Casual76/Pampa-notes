package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.newId

/** A line of words printed on the page, or a part of it, in the units of the sheet. */
data class PrintedLine(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val width get() = right - left
  val height get() = bottom - top
}

/**
 * The highlighter over the words printed on a page: one straight stroke for each line, as tall as the line. They are strokes like the
 * others, and nothing new enters the note: the eraser takes them away, the lasso moves them, the print has them.
 *
 * A stroke drawn by hand is never perfectly straight, and is never touched from here.
 */
object PrintedHighlight {
  /** What was highlighted from here under [lines] takes the new [color] instead of getting darker. */
  fun mark(page: NotePage, lines: List<PrintedLine>, color: Int, audio: AudioAnchor? = null): NotePage {
    val drawn = lines.mapNotNull { it.onPage(page) }.map { line ->
      stroke(line.left, line.right, (line.top + line.bottom) / 2, line.height, color, audio)
    }
    if (drawn.isEmpty()) return page
    return page.copy(strokes = without(page.strokes, lines) + drawn)
  }

  /** The same instance when there was nothing to take away. */
  fun clear(page: NotePage, lines: List<PrintedLine>): NotePage {
    val left = without(page.strokes, lines)
    return if (left === page.strokes) page else page.copy(strokes = left)
  }

  /** Whether all of [lines] is highlighted from here, and so a touch takes it away. */
  fun covers(page: NotePage, lines: List<PrintedLine>): Boolean {
    if (lines.isEmpty()) return false
    val bands = page.strokes.filter { it.isStraightHighlight() }
    if (bands.isEmpty()) return false
    return lines.all { line ->
      var missing = listOf(line.left to line.right)
      for (band in bands) if (band.lies(line)) missing = missing.minus(band.start, band.end)
      missing.sumOf { (it.second - it.first).toDouble() } <= line.height * SLACK
    }
  }

  private fun without(strokes: List<PenStroke>, lines: List<PrintedLine>): List<PenStroke> {
    var changed = false
    val kept = ArrayList<PenStroke>(strokes.size)
    for (stroke in strokes) {
      val over = if (stroke.isStraightHighlight()) lines.filter { stroke.lies(it) } else emptyList()
      if (over.isEmpty()) {
        kept += stroke
        continue
      }
      var parts = listOf(stroke.start to stroke.end)
      for (line in over) parts = parts.minus(line.left, line.right)
      if (parts.size == 1 && parts[0].first == stroke.start && parts[0].second == stroke.end) {
        kept += stroke
        continue
      }
      changed = true
      // Shorter than this it would be only a stain next to the words.
      parts.filter { it.second - it.first > stroke.width * SLACK }.forEachIndexed { index, (from, to) ->
        kept += stroke(from, to, stroke.points.y(0), stroke.width, stroke.color, stroke.audio)
          .copy(id = if (index == 0) stroke.id else newId())
      }
    }
    return if (changed) kept else strokes
  }

  /** The tip is a square: the stroke reaches half its width beyond its first and its last point. */
  private fun stroke(left: Float, right: Float, y: Float, width: Float, color: Int, audio: AudioAnchor?): PenStroke {
    val half = width / 2
    val points = InkPoints.Builder(2)
    if (right - left <= width) points.add((left + right) / 2, y, 0) else {
      points.add(left + half, y, 0)
      points.add(right - half, y, 0)
    }
    return PenStroke(brush = Brush.HIGHLIGHTER, color = color, width = width, points = points.snapshot(), audio = audio)
  }

  private val PenStroke.start get() = minOf(points.x(0), points.x(points.size - 1)) - width / 2
  private val PenStroke.end get() = maxOf(points.x(0), points.x(points.size - 1)) + width / 2

  /** Two points at most and the same height: only a stroke of [stroke] is like this. */
  private fun PenStroke.isStraightHighlight() = brush == Brush.HIGHLIGHTER && points.size in 1..2 && storedAttributes.isEmpty() &&
    points.pressure(0) == null && points.y(0) == points.y(points.size - 1)

  /** On that line of words, and not on the one above. */
  private fun PenStroke.lies(line: PrintedLine): Boolean {
    val y = points.y(0)
    val shared = minOf(line.bottom, y + width / 2) - maxOf(line.top, y - width / 2)
    return shared >= minOf(line.height, width) / 2
  }

  private fun PrintedLine.onPage(page: NotePage): PrintedLine? {
    val inside = PrintedLine(left.coerceIn(0f, page.width), top.coerceIn(0f, page.height), right.coerceIn(0f, page.width), bottom.coerceIn(0f, page.height))
    return inside.takeIf { it.width > 0f && it.height >= MIN_HEIGHT }
  }

  /** Takes [from]..[to] away from these pieces. */
  private fun List<Pair<Float, Float>>.minus(from: Float, to: Float): List<Pair<Float, Float>> = flatMap { (a, b) ->
    if (to <= a || from >= b) listOf(a to b)
    else buildList {
      if (from > a) add(a to from)
      if (to < b) add(to to b)
    }
  }

  private const val SLACK = .35f
  private const val MIN_HEIGHT = 1f
}
