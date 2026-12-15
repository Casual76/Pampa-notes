package dev.pampa.pampanotes.quaderno.output

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.paperTemplate
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.intersects
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val MAX_PRINT_PAGES = 512
internal const val A4_WIDTH = 595
internal const val A4_HEIGHT = 842

enum class OversizedKind { IMAGE, STROKE, TABLE }

enum class OversizedPolicy { SPLIT, FIT_PAGE }

data class OversizedElement(
  val noteId: String,
  val pageId: String,
  val kind: OversizedKind,
  val top: Float,
  val bottom: Float,
)

internal data class PrintSlice(
  val top: Float,
  val bottom: Float,
  val width: Int,
  val height: Int,
  val fitToPage: Boolean = false,
)

internal data class PrintBand(val top: Float, val bottom: Float)

internal fun PageImage.verticalBand(): PrintBand {
  val radians = Math.toRadians((rotation % 360f).toDouble())
  val half = ((abs(sin(radians)) * width + abs(cos(radians)) * height) / 2).toFloat()
  val center = top + height / 2
  return PrintBand(center - half, center + half)
}

private fun PenStroke.verticalBand(): PrintBand {
  var top = points.y(0)
  var bottom = top
  for (i in 1 until points.size) {
    top = minOf(top, points.y(i))
    bottom = maxOf(bottom, points.y(i))
  }
  val padding = width * 1.25f
  return PrintBand(top - padding, bottom + padding)
}

internal fun a4Capacity(pageWidth: Float): Float = (pageWidth.toDouble() * A4_HEIGHT / A4_WIDTH).toFloat()

/** Q8 · Individua immagini, tratti o bande di testo/tabella più alti di una pagina A4 su foglio continuo. */
internal fun findOversizedElements(
  noteId: String,
  page: NotePage,
  paginated: Boolean,
  lines: List<PrintBand> = emptyList(),
): List<OversizedElement> {
  if (paginated) return emptyList()
  val capacity = a4Capacity(page.width)
  if (page.height <= capacity) return emptyList()
  val sheet = SheetArea(0.0, 0.0, page.width.toDouble(), page.height.toDouble())
  val found = mutableListOf<OversizedElement>()
  for (img in page.images) {
    if (!img.intersects(sheet)) continue
    val b = img.verticalBand()
    val t = b.top.coerceIn(0f, page.height)
    val bot = b.bottom.coerceIn(t, page.height)
    if (bot - t > capacity) found += OversizedElement(noteId, page.id, OversizedKind.IMAGE, t, bot)
  }
  for (stroke in page.strokes) {
    if (stroke.color ushr 24 == 0) continue
    if (!strokeIntersectsSheet(stroke, sheet)) continue
    val b = stroke.verticalBand()
    val t = b.top.coerceIn(0f, page.height)
    val bot = b.bottom.coerceIn(t, page.height)
    if (bot - t > capacity) found += OversizedElement(noteId, page.id, OversizedKind.STROKE, t, bot)
  }
  for (line in lines) {
    val t = line.top.coerceIn(0f, page.height)
    val bot = line.bottom.coerceIn(t, page.height)
    if (bot - t > capacity) found += OversizedElement(noteId, page.id, OversizedKind.TABLE, t, bot)
  }
  return found.sortedBy { it.top }
}

internal fun printSlices(
  page: NotePage,
  paginated: Boolean,
  lines: List<PrintBand> = emptyList(),
  manualBreaks: List<Float> = emptyList(),
  oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
): List<PrintSlice> {
  if (paginated) {
    require(page.width in 1f..14_400f && page.height in 1f..14_400f) { "Formato della pagina PDF non supportato" }
    return listOf(PrintSlice(0f, page.height, page.width.roundToInt(), page.height.roundToInt()))
  }
  val capacity = a4Capacity(page.width)
  require(page.height <= capacity * MAX_PRINT_PAGES) { "Striscia troppo lunga" }
  val cleanManual = manualBreaks
    .asSequence()
    .filter { it.isFinite() && it > 1f && it < page.height - 1f }
    .sorted()
    .distinct()
    .toList()
  if (page.height <= capacity && cleanManual.isEmpty()) {
    return listOf(PrintSlice(0f, page.height, A4_WIDTH, A4_HEIGHT))
  }
  val breaks = Breaks(capacity)
  val sheet = SheetArea(0.0, 0.0, page.width.toDouble(), page.height.toDouble())
  page.images.forEach { if (it.intersects(sheet)) breaks.avoid(it.verticalBand()) }
  page.strokes.forEach { breaks.avoid(it.verticalBand()) }
  val lineWeight = page.images.size + page.strokes.size + 1
  lines.forEach { breaks.avoid(it, lineWeight) }

  val maxFitHeight = if (page.paper == dev.pampa.pampanotes.core.quaderno.model.Paper.PLAIN &&
    page.paperTemplate == dev.pampa.pampanotes.core.quaderno.model.PaperTemplate.STANDARD) Float.MAX_VALUE
  else page.width * 64f
  val oversizedBands = if (oversizedPolicy == OversizedPolicy.FIT_PAGE) {
    mergeBands(
      findOversizedElements("", page, paginated = false, lines)
        .filter { it.bottom - it.top <= maxFitHeight }
        .map { PrintBand(it.top, it.bottom) },
    )
  } else emptyList()

  // Segmenta per eventuali interruzioni manuali dell'utente; ogni segmento > capacity usa i tagli automatici.
  val checkpoints = cleanManual + page.height
  return buildList {
    var top = 0f
    for (targetEnd in checkpoints) {
      if (targetEnd <= top + 0.5f) continue
      while (top < targetEnd - 0.5f) {
        require(size < MAX_PRINT_PAGES) { "Troppe pagine da stampare" }
        val nextOversized = oversizedBands.firstOrNull { it.bottom > top + 0.5f && it.top < targetEnd - 0.5f }
        if (nextOversized != null) {
          if (nextOversized.top > top + 1f && nextOversized.top <= top + capacity) {
            if (hasContentInBand(page, sheet, lines, top, nextOversized.top)) {
              // Chiude pulito subito prima dell'elemento > A4 solo se c'è contenuto sopra di esso.
              add(PrintSlice(top, nextOversized.top, A4_WIDTH, A4_HEIGHT))
              top = nextOversized.top
              continue
            } else {
              // Margine vuoto sopra l'elemento > A4: lo include direttamente nella pagina adattata senza pagina bianca.
              val fitEnd = minOf(nextOversized.bottom, targetEnd)
              if (fitEnd - top <= maxFitHeight) {
                add(PrintSlice(top, fitEnd, A4_WIDTH, A4_HEIGHT, fitToPage = fitEnd - top > capacity))
                top = fitEnd
                continue
              }
            }
          }
          if (nextOversized.top <= top + 1f) {
            val fitEnd = minOf(nextOversized.bottom, targetEnd)
            if (fitEnd - top <= maxFitHeight) {
              add(PrintSlice(top, fitEnd, A4_WIDTH, A4_HEIGHT, fitToPage = fitEnd - top > capacity))
              top = fitEnd
              continue
            }
          }
        }
        val limit = minOf(top + capacity, targetEnd)
        val bottom = if (limit >= targetEnd) targetEnd else breaks.best(top, limit)
        require(bottom > top) { "Taglio della pagina non valido" }
        add(PrintSlice(top, bottom, A4_WIDTH, A4_HEIGHT))
        top = bottom
      }
    }
  }
}

private fun strokeIntersectsSheet(stroke: PenStroke, sheet: SheetArea): Boolean {
  val pad = stroke.width * 1.25f
  var minX = Float.POSITIVE_INFINITY
  var maxX = Float.NEGATIVE_INFINITY
  var minY = Float.POSITIVE_INFINITY
  var maxY = Float.NEGATIVE_INFINITY
  for (i in 0 until stroke.points.size) {
    val x = stroke.points.x(i)
    val y = stroke.points.y(i)
    if (x < minX) minX = x
    if (x > maxX) maxX = x
    if (y < minY) minY = y
    if (y > maxY) maxY = y
  }
  return maxX + pad > sheet.left && minX - pad < sheet.right && maxY + pad > sheet.top && minY - pad < sheet.bottom
}

private fun hasContentInBand(
  page: NotePage,
  sheet: SheetArea,
  lines: List<PrintBand>,
  top: Float,
  bottom: Float,
): Boolean {
  if (bottom <= top + 0.5f) return false
  if (lines.any { it.bottom > top + 0.5f && it.top < bottom - 0.5f }) return true
  if (page.images.any { img ->
      img.intersects(sheet) && img.verticalBand().let { it.bottom > top + 0.5f && it.top < bottom - 0.5f }
    }
  ) return true
  return page.strokes.any { s ->
    s.color ushr 24 != 0 && strokeIntersectsSheet(s, sheet) &&
      s.verticalBand().let { it.bottom > top + 0.5f && it.top < bottom - 0.5f }
  }
}

private fun mergeBands(sorted: List<PrintBand>): List<PrintBand> {
  if (sorted.size <= 1) return sorted
  val out = mutableListOf<PrintBand>()
  var cur = sorted.first()
  for (i in 1 until sorted.size) {
    val next = sorted[i]
    cur = if (next.top <= cur.bottom) PrintBand(cur.top, maxOf(cur.bottom, next.bottom)) else {
      out += cur
      next
    }
  }
  out += cur
  return out
}

private class Breaks(private val capacity: Float) {
  private class Edge(var starts: Int = 0, var ends: Int = 0, var crossing: Int = 0)
  private val edges = TreeMap<Float, Edge>()
  private var scored = false

  fun avoid(band: PrintBand, weight: Int = 1) {
    if (band.top >= band.bottom || band.bottom - band.top > capacity) return
    edges.getOrPut(band.top) { Edge() }.starts += weight
    edges.getOrPut(band.bottom) { Edge() }.ends += weight
  }

  fun best(top: Float, limit: Float): Float {
    if (!scored) {
      var active = 0
      for (edge in edges.values) {
        edge.crossing = active - edge.ends
        active = edge.crossing + edge.starts
      }
      scored = true
    }
    val previous = edges.floorEntry(limit) ?: return limit
    var cost = previous.value.crossing + if (previous.key == limit) 0 else previous.value.starts
    if (cost == 0) return limit
    var best = limit
    for ((y, edge) in edges.subMap(top, false, limit, true).descendingMap()) {
      if (edge.crossing < cost) {
        best = y
        cost = edge.crossing
        if (cost == 0) break
      }
    }
    return best
  }
}
