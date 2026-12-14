package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.quaderno.ink.clipBox
import dev.pampa.pampanotes.core.quaderno.ink.TapeCap
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.paperTemplate
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import java.io.InterruptedIOException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

internal fun checkpoint() {
  if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Notebook export interrupted")
}

class FigureOutsidePage : IllegalArgumentException("A linked image exceeds the page bounds")

internal class WordSheet(
  val pageIndex: Int,
  val top: Float,
  val height: Float,
  private val backgroundId: Int?,
  private val tapeId: Int?,
) {
  val hasGraphics get() = backgroundId != null || tapeId != null

  inline fun forEachImage(draw: (id: Int, tape: Boolean) -> Unit) {
    if (backgroundId != null) draw(backgroundId, false)
    if (tapeId != null) draw(tapeId, true)
  }
}

internal fun pageRegions(note: NotebookDocument, separateTape: Boolean = false): List<WordSheet> = buildList {
  checkpoint()
  require(note.pages.size in 1..NotebookDocument.MAX_PAGES && (note.paginated || note.pages.size == 1))
  note.pages.forEachIndexed { index, page ->
    checkpoint()
    require(page.width in 1f..100_000f && page.height in 1f..10_000_000f)
    val step = if (note.paginated || page.pdf != null) page.height else ceil(page.width * 297.0 / 210).toFloat()
    val count = ceil(page.height.toDouble() / step).toInt()
    require(count <= NotebookDocument.MAX_PAGES - size) { "Too many output pages" }
    val background = IntArray(count + 1)
    val tape = if (separateTape) IntArray(count + 1) else null
    page.markGraphics(step, background, tape)
    var backgroundCount = 0
    var tapeCount = 0
    repeat(count) { slice ->
      if (slice % 4096 == 0) checkpoint()
      backgroundCount += background[slice]
      tapeCount += tape?.get(slice) ?: 0
      val top = step * slice
      // Keep the original one-based sheet IDs for backgrounds. Tape IDs cannot overlap.
      val id = size + 1
      add(WordSheet(index, top, minOf(step, page.height - top),
        backgroundId = if (backgroundCount > 0 || tapeCount > 0 && (page.paper != Paper.PLAIN || page.paperTemplate != PaperTemplate.STANDARD)) id else null,
        tapeId = if (tapeCount > 0) NotebookDocument.MAX_PAGES + id else null))
    }
  }
}

// Difference arrays keep the cost of a long stroke independent of how many sheets it crosses.
private fun NotePage.markGraphics(step: Float, background: IntArray, tape: IntArray?) {
  fun IntArray.mark(top: Double, bottom: Double) {
    if (bottom <= 0.0 || top >= height) return
    val start = (top / step).toInt().coerceIn(0, lastIndex - 1)
    val end = ceil(bottom / step).toInt().coerceIn(start + 1, lastIndex)
    this[start]++
    this[end]--
  }

  fun markBackground(left: Float, top: Float, right: Float, bottom: Float) {
    if (right > 0f && left < width) background.mark(top.toDouble(), bottom.toDouble())
  }

  if (pdf != null) background[0] = 1
  val linked = text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
  val pictures = if (pdf != null && linked.isEmpty()) emptyList() else images
  for (image in pictures) {
    checkpoint()
    val angle = Math.toRadians(image.rotation.toDouble())
    val x = image.left + image.width / 2f
    val y = image.top + image.height / 2f
    val c = abs(cos(angle)).toFloat()
    val s = abs(sin(angle)).toFloat()
    val dx = (image.width * c + image.height * s) / 2f
    val dy = (image.width * s + image.height * c) / 2f
    if (image.id in linked && (x - dx < -.01f || x + dx > width + .01f ||
      y - dy < -.01f || y + dy > height + .01f)) throw FigureOutsidePage()
    markBackground(x - dx, y - dy, x + dx, y + dy)
  }
  if (pdf != null && tape == null) return
  for (stroke in strokes) {
    checkpoint()
    if (stroke.brush == Brush.TAPE) {
      val layer = tape ?: background
      stroke.tapeRanges(this) { top, bottom -> layer.mark(top, bottom) }
      continue
    }
    if (pdf != null || stroke.color ushr 24 == 0) continue
    val points = stroke.points
    var left = points.x(0)
    var right = left
    var top = points.y(0)
    var bottom = top
    for (i in 1 until points.size) {
      if (i % 4096 == 0) checkpoint()
      left = minOf(left, points.x(i))
      right = maxOf(right, points.x(i))
      top = minOf(top, points.y(i))
      bottom = maxOf(bottom, points.y(i))
    }
    val pad = stroke.width * 2f
    markBackground(left - pad, top - pad, right + pad, bottom + pad)
  }
}

// A tape stroke can leave the paper and return several sheets later. Clip each segment
// before marking its vertical range, including the square caps and single-point strokes.
private inline fun PenStroke.tapeRanges(page: NotePage, mark: (Double, Double) -> Unit) {
  val radius = width * .5
  for (i in 0 until points.size) {
    if (i % 4096 == 0) checkpoint()
    val x = points.x(i).toDouble()
    val y = points.y(i).toDouble()
    if (i == 0 || i == points.size - 1) {
      val cap = TapeCap(this, atStart = i == 0)
      if (cap.right > 0 && cap.left < page.width) mark(cap.top, cap.bottom)
    }
    if (i == 0) continue
    val previousX = points.x(i - 1).toDouble()
    if (maxOf(x, previousX) <= -radius || minOf(x, previousX) >= page.width + radius) continue
    val dx = previousX - x
    val dy = points.y(i - 1) - y
    clipBox(x, y, dx, dy, -radius, page.width + radius, -radius, page.height + radius) { start, end ->
      val a = y + start * dy
      val b = y + end * dy
      mark(minOf(a, b) - radius, maxOf(a, b) + radius)
      true
    }
  }
}
