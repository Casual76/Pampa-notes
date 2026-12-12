package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.InterruptedIOException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

internal fun checkpoint() {
  if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Notebook export interrupted")
}

class FigureOutsidePage : IllegalArgumentException("A linked image exceeds the page bounds")

internal fun pageRegions(note: NotebookDocument): List<NotebookWord.Region> = buildList {
  checkpoint()
  require(note.pages.size in 1..NotebookDocument.MAX_PAGES && (note.paginated || note.pages.size == 1))
  note.pages.forEachIndexed { index, page ->
    checkpoint()
    require(page.width in 1f..100_000f && page.height in 1f..10_000_000f)
    val step = if (note.paginated || page.pdf != null) page.height else ceil(page.width * 297.0 / 210).toFloat()
    val count = ceil(page.height.toDouble() / step).toInt()
    require(count <= NotebookDocument.MAX_PAGES - size) { "Too many output pages" }
    val changes = page.graphicRanges(step, count)
    var visible = 0
    repeat(count) { slice ->
      visible += changes[slice]
      val top = step * slice
      add(NotebookWord.Region(index, top, minOf(step, page.height - top), visible > 0))
    }
  }
}

private fun NotePage.graphicRanges(step: Float, count: Int): IntArray {
  val changes = IntArray(count + 1)
  fun mark(left: Float, top: Float, right: Float, bottom: Float) {
    if (right <= 0f || left >= width || bottom <= 0f || top >= height) return
    val start = (top / step).toInt().coerceIn(0, count - 1)
    val end = ceil(bottom.toDouble() / step).toInt().coerceIn(start + 1, count)
    changes[start]++
    changes[end]--
  }

  if (pdf != null) changes[0] = 1
  val linked = text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
  if (pdf != null && linked.isEmpty()) return changes
  for (image in images) {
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
    mark(x - dx, y - dy, x + dx, y + dy)
  }
  if (pdf != null) return changes
  for (stroke in strokes) {
    checkpoint()
    if (stroke.color ushr 24 == 0) continue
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
    mark(left - pad, top - pad, right + pad, bottom + pad)
  }
  return changes
}
