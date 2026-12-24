package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.newId
import kotlin.math.abs

/** A line of words printed on the page, or a part of it, in the units of the sheet. On a page on its side its words go up or down. */
data class PrintedLine(val left: Float, val top: Float, val right: Float, val bottom: Float, val vertical: Boolean = false) {
  val width get() = right - left
  val height get() = bottom - top
}

/**
 * The highlighter over the words printed on a page: one straight stroke for each line, which covers exactly its words. They are strokes
 * like the others, and nothing new enters the note: the eraser takes them away, the lasso moves them, the print has them.
 *
 * What was drawn by hand, or came from elsewhere, is never touched from here. These strokes have two points in the same instant, no
 * pressure, and a pen which leans by [SIGN]: no hand and no other app gives them. Neither is one touched which the lasso has made of
 * another size: it is not over its words any more.
 */
object PrintedHighlight {
  /**
   * What was highlighted from here under [lines] takes the new [color] instead of getting darker. A line which was already highlighted,
   * for the most part, keeps the minute of the lesson it had: [audio] is for the new ones.
   */
  fun mark(page: NotePage, lines: List<PrintedLine>, color: Int, audio: AudioAnchor? = null): NotePage {
    val before = page.strokes.mapNotNull { stroke -> stroke.audio?.let { time -> stroke.band()?.let { it to time } } }
    val drawn = lines.mapNotNull {
      it.onPage(page)?.let { seen ->
        val line = seen.flat(seen.vertical)
        // In pieces, it is still the line which was highlighted then: what is left white of it counts, and not how many they are.
        val had = before.map { (band, time) -> band.flat(seen.vertical) to time }.filter { (band, _) -> band.lies(line) }.groupBy({ it.second }, { it.first }).mapValues { (_, bands) ->
          val white = bands.fold(listOf(line.left to line.right)) { left, band -> left.minus(band.left, band.right) }
          line.width - white.sumOf { (it.second - it.first).toDouble() }
        }.maxByOrNull { it.value }?.takeIf { it.value >= line.width / 2 }
        stroke(seen, color, had?.key ?: audio)
      }
    }
    return if (drawn.isEmpty()) page else page.copy(strokes = without(page.strokes, lines) + drawn)
  }

  /** The same instance when there was nothing to take away. */
  fun clear(page: NotePage, lines: List<PrintedLine>): NotePage {
    val left = without(page.strokes, lines)
    return if (left === page.strokes) page else page.copy(strokes = left)
  }

  /** Whether all of [lines] is highlighted from here, and so a touch takes it away. */
  fun covers(page: NotePage, lines: List<PrintedLine>): Boolean {
    if (lines.isEmpty()) return false
    val bands = page.strokes.mapNotNull { it.band() }
    val sideways by lazy { bands.map { it.flat(true) } }
    return lines.all { seen ->
      val line = seen.flat(seen.vertical)
      var missing = listOf(line.left to line.right)
      for (band in if (seen.vertical) sideways else bands) if (band.lies(line)) missing = missing.minus(band.left, band.right)
      missing.sumOf { (it.second - it.first).toDouble() } <= minOf(line.height, line.width) * .25f
    }
  }

  /** Whether [document] can still be saved with [after] in the place of the page with the same id. */
  fun fits(document: NotebookDocument, after: NotePage): Boolean {
    var strokes = NotebookDocument.editableStrokes
    var points = NotebookDocument.editablePoints
    for (page in document.pages) {
      val counted = if (page.id == after.id) after else page
      strokes -= counted.strokes.size
      for (stroke in counted.strokes) points -= stroke.points.size
      if (strokes < 0 || points < 0) return false
    }
    return true
  }

  /** As if the words went from left to right: what is along them and what across is then said in the same way for all. */
  private fun PrintedLine.flat(vertical: Boolean) = if (vertical) PrintedLine(top, left, bottom, right) else this

  private fun without(strokes: List<PenStroke>, lines: List<PrintedLine>): List<PenStroke> {
    val (upright, level) = lines.partition { it.vertical }
    val ways = listOf(false to level, true to upright.map { it.flat(true) }).filter { it.second.isNotEmpty() }
    var changed = false
    val kept = ArrayList<PenStroke>(strokes.size)
    for (stroke in strokes) {
      val band = stroke.band()
      var left: List<PenStroke>? = null
      // Two ways over the same words, one across the other: what one of them takes whole is gone, whatever the other leaves.
      if (band != null) for ((vertical, words) in ways) {
        val flat = band.flat(vertical)
        val whole = listOf(flat.left to flat.right)
        var parts = whole
        for (line in words) if (flat.lies(line)) parts = parts.minus(line.left, line.right)
        if (parts == whole || left != null && parts.any { it.second - it.first >= MIN_SIDE }) continue
        // Thinner than this there is nothing to see.
        left = parts.filter { it.second - it.first >= MIN_SIDE }.mapIndexed { index, (from, to) ->
          stroke(flat.copy(left = from, right = to).flat(vertical), stroke.color, stroke.audio).copy(id = if (index == 0) stroke.id else newId())
        }
      }
      if (left == null) kept += stroke else {
        changed = true
        kept += left
      }
    }
    return if (changed) kept else strokes
  }

  /** The tip is a square, and reaches half its side beyond the points: along the line, or across it for a single narrow letter. */
  private fun stroke(line: PrintedLine, color: Int, audio: AudioAnchor?): PenStroke {
    val side = minOf(line.width, line.height, MAX_SIDE)
    val half = side / 2
    val points = InkPoints.Builder(2)
    if (line.width >= line.height) {
      val y = (line.top + line.bottom) / 2
      points.add(line.left + half, y, 0, tilt = SIGN, orientation = SIGN)
      points.add(line.right - half, y, 0, tilt = SIGN, orientation = SIGN)
    } else {
      val x = (line.left + line.right) / 2
      points.add(x, line.top + half, 0, tilt = SIGN, orientation = SIGN)
      points.add(x, line.bottom - half, 0, tilt = SIGN, orientation = SIGN)
    }
    return PenStroke(brush = Brush.HIGHLIGHTER, color = color, width = side, points = points.snapshot(), audio = audio)
  }

  /** What a stroke of [stroke] covers. Null for any other. */
  private fun PenStroke.band(): PrintedLine? {
    if (brush != Brush.HIGHLIGHTER || points.size != 2 || storedAttributes.isNotEmpty() || points.timeMs(1) != 0) return null
    for (i in 0..1) if (points.pressure(i) != null || points.tilt(i) != SIGN || points.orientation(i) != SIGN) return null
    val x = points.x(0)
    val y = points.y(0)
    val endX = points.x(1)
    val endY = points.y(1)
    if (x != endX && y != endY) return null
    val half = width / 2
    return PrintedLine(minOf(x, endX) - half, minOf(y, endY) - half, maxOf(x, endX) + half, maxOf(y, endY) + half)
  }

  /** On that line of words, as tall as it is, and not on the one above. */
  private fun PrintedLine.lies(line: PrintedLine): Boolean =
    abs(height - line.height) <= line.height / 4 && minOf(line.bottom, bottom) - maxOf(line.top, top) >= minOf(line.height, height) / 2

  private fun PrintedLine.onPage(page: NotePage): PrintedLine? {
    val inside = PrintedLine(left.coerceIn(0f, page.width), top.coerceIn(0f, page.height), right.coerceIn(0f, page.width), bottom.coerceIn(0f, page.height))
    return inside.takeIf { it.width >= MIN_SIDE && it.height >= MIN_SIDE }
  }

  /** Takes [from]..[to] away from these pieces. */
  private fun List<Pair<Float, Float>>.minus(from: Float, to: Float): List<Pair<Float, Float>> = flatMap { (a, b) ->
    if (to <= a || from >= b) listOf(a to b)
    else buildList {
      if (from > a) add(a to from)
      if (to < b) add(to to b)
    }
  }

  private const val MIN_SIDE = .01f
  /** 1/1024 of a radian. It is saved as it is. */
  private const val SIGN = .0009765625f
  /** The widest tip that a note can have. */
  private const val MAX_SIDE = 1024f
}
