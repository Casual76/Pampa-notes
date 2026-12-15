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
import java.util.TreeMap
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

/** Q8 · Verifica leggera senza allocare regioni o PNG se qualche immagine collegata in linea esce dai bordi della pagina. */
internal fun noteHasFigureOutsidePage(note: NotebookDocument): Boolean {
  for (page in note.pages) {
    val linked = page.text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
    if (linked.isEmpty()) continue
    for (image in page.images) {
      if (image.id !in linked) continue
      val angle = Math.toRadians(image.rotation.toDouble())
      val x = image.left + image.width / 2f
      val y = image.top + image.height / 2f
      val c = abs(cos(angle)).toFloat()
      val s = abs(sin(angle)).toFloat()
      val dx = (image.width * c + image.height * s) / 2f
      val dy = (image.width * s + image.height * c) / 2f
      if (x - dx < -.01f || x + dx > page.width + .01f || y - dy < -.01f || y + dy > page.height + .01f) {
        return true
      }
    }
  }
  return false
}

internal fun pageRegions(
  note: NotebookDocument,
  separateTape: Boolean = false,
  avoidSplits: Boolean = false,
): List<WordSheet> = buildList {
  checkpoint()
  require(note.pages.size in 1..NotebookDocument.MAX_PAGES && (note.paginated || note.pages.size == 1))
  note.pages.forEachIndexed { index, page ->
    checkpoint()
    require(page.width in 1f..100_000f && page.height in 1f..10_000_000f)
    val fixed = note.paginated || page.pdf != null
    val step = if (fixed) page.height else ceil(page.width * 297.0 / 210).toFloat()
    if (!avoidSplits || fixed || page.height <= step) {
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
    } else {
      // Q8 · Anti-split su fogli continui: calcola i tagli evitando di dividere a metà immagini, formule/tratti e tabelle <= step.
      val collected = page.collectBandsAndIntervals(separateTape)
      val bounds = computeAntiSplitCuts(page.height, step, collected.avoidBands, maxSlices = NotebookDocument.MAX_PAGES - size)
      val sliceCount = bounds.size - 1
      val background = IntArray(sliceCount + 1)
      val tape = if (separateTape) IntArray(sliceCount + 1) else null
      for (band in collected.bgIntervals) markVariable(bounds, background, band.first, band.second)
      if (tape != null) {
        for (band in collected.tapeIntervals) markVariable(bounds, tape, band.first, band.second)
      }
      var backgroundCount = 0
      var tapeCount = 0
      repeat(sliceCount) { slice ->
        if (slice % 4096 == 0) checkpoint()
        backgroundCount += background[slice]
        tapeCount += tape?.get(slice) ?: 0
        val top = bounds[slice]
        val bottom = bounds[slice + 1]
        var sliceHeight = bottom - top
        // Guard against 1-ULP float32 rounding (`top + (page.height - top) > page.height`) in `WordGraphics.render`.
        while (top + sliceHeight > page.height && sliceHeight > 0f) {
          sliceHeight = Math.nextDown(sliceHeight)
        }
        val id = size + 1
        add(WordSheet(index, top, sliceHeight,
          backgroundId = if (backgroundCount > 0 || tapeCount > 0 && (page.paper != Paper.PLAIN || page.paperTemplate != PaperTemplate.STANDARD)) id else null,
          tapeId = if (tapeCount > 0) NotebookDocument.MAX_PAGES + id else null))
      }
    }
  }
}

private data class CollectedWordBands(
  val avoidBands: List<Pair<Float, Float>>,
  val bgIntervals: List<Pair<Double, Double>>,
  val tapeIntervals: List<Pair<Double, Double>>,
)

private fun NotePage.collectBandsAndIntervals(separateTape: Boolean): CollectedWordBands {
  val avoid = mutableListOf<Pair<Float, Float>>()
  val bg = mutableListOf<Pair<Double, Double>>()
  val tape = mutableListOf<Pair<Double, Double>>()
  val linked = text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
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
    if (x + dx > 0f && x - dx < width && y + dy > 0f && y - dy < height) {
      val top = (y - dy).coerceIn(0f, height)
      val bottom = (y + dy).coerceIn(0f, height)
      if (bottom > top) {
        bg += top.toDouble() to bottom.toDouble()
        avoid += top to bottom
      }
    }
  }
  val inkBands = mutableListOf<Pair<Float, Float>>()
  for (stroke in strokes) {
    checkpoint()
    if (stroke.brush == Brush.TAPE) {
      var minT = Double.POSITIVE_INFINITY
      var maxB = Double.NEGATIVE_INFINITY
      stroke.tapeRanges(this) { top, bottom ->
        if (bottom > 0.0 && top < height) {
          val clampedT = top.coerceIn(0.0, height.toDouble())
          val clampedB = bottom.coerceIn(0.0, height.toDouble())
          if (clampedB > clampedT) {
            if (separateTape) tape += clampedT to clampedB else bg += clampedT to clampedB
            minT = minOf(minT, clampedT)
            maxB = maxOf(maxB, clampedB)
          }
        }
      }
      if (minT < maxB) avoid += minT.toFloat() to maxB.toFloat()
      continue
    }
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
    if (right + pad > 0f && left - pad < width && bottom + pad > 0f && top - pad < height) {
      val t = (top - pad).coerceIn(0f, height)
      val b = (bottom + pad).coerceIn(0f, height)
      if (b > t) {
        bg += t.toDouble() to b.toDouble()
        inkBands += t to b
      }
    }
  }
  // Raggruppa tratti vicini (es. una formula scritta a mano) in bande coese <= 45% di una pagina così non vengano spezzati.
  if (inkBands.isNotEmpty()) {
    inkBands.sortBy { it.first }
    val maxCluster = ceil(width * 297.0 / 210).toFloat() * 0.45f
    var cTop = inkBands[0].first
    var cBot = inkBands[0].second
    for (i in 1 until inkBands.size) {
      val (t, b) = inkBands[i]
      if (t <= cBot + 16f && maxOf(cBot, b) - cTop <= maxCluster) {
        cBot = maxOf(cBot, b)
      } else {
        avoid += cTop to cBot
        cTop = t
        cBot = b
      }
    }
    avoid += cTop to cBot
  }
  return CollectedWordBands(avoid, bg, tape)
}

private fun computeAntiSplitCuts(
  pageHeight: Float,
  step: Float,
  bands: List<Pair<Float, Float>>,
  maxSlices: Int,
): FloatArray {
  class Edge(var starts: Int = 0, var ends: Int = 0, var crossing: Int = 0)
  val edges = TreeMap<Float, Edge>()
  for ((top, bottom) in bands) {
    if (top >= bottom || bottom - top > step) continue
    edges.getOrPut(top) { Edge() }.starts += 1
    edges.getOrPut(bottom) { Edge() }.ends += 1
  }
  var active = 0
  for (edge in edges.values) {
    edge.crossing = active - edge.ends
    active = edge.crossing + edge.starts
  }
  val cuts = mutableListOf(0f)
  var top = 0f
  val minAdvance = step * 0.15f
  while (top < pageHeight) {
    require(cuts.size - 1 < maxSlices) { "Too many output pages" }
    val limit = minOf(top + step, pageHeight)
    val bottom = if (limit >= pageHeight) {
      pageHeight
    } else {
      val prev = edges.floorEntry(limit)
      var cost = if (prev == null) 0 else prev.value.crossing + if (prev.key == limit) 0 else prev.value.starts
      var best = limit
      if (cost > 0) {
        val floor = top + minAdvance
        for ((y, edge) in edges.subMap(floor, true, limit, true).descendingMap()) {
          if (edge.crossing < cost) {
            best = y
            cost = edge.crossing
            if (cost == 0) break
          }
        }
      }
      best
    }
    require(bottom > top)
    cuts += bottom
    top = bottom
  }
  return cuts.toFloatArray()
}

private fun markVariable(bounds: FloatArray, diff: IntArray, top: Double, bottom: Double) {
  val sliceCount = bounds.size - 1
  if (sliceCount <= 0 || bottom <= bounds[0] || top >= bounds[sliceCount]) return
  // Trova la prima fetta con bounds[i + 1] > top
  var lo = 0
  var hi = sliceCount - 1
  while (lo < hi) {
    val mid = (lo + hi) ushr 1
    if (bounds[mid + 1] <= top) lo = mid + 1 else hi = mid
  }
  val start = lo
  // Trova la prima fetta con bounds[i] >= bottom
  lo = start + 1
  hi = sliceCount
  while (lo < hi) {
    val mid = (lo + hi) ushr 1
    if (bounds[mid] < bottom) lo = mid + 1 else hi = mid
  }
  val end = lo.coerceIn(start + 1, sliceCount)
  diff[start]++
  diff[end]--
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
