package dev.pampa.pampanotes.quaderno.output

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.intersects
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal const val MAX_PRINT_PAGES = 512
private const val A4_WIDTH = 595
private const val A4_HEIGHT = 842

internal data class PrintSlice(val top: Float, val bottom: Float, val width: Int, val height: Int)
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

internal fun printSlices(page: NotePage, paginated: Boolean, lines: List<PrintBand> = emptyList()): List<PrintSlice> {
  if (paginated) {
    require(page.width in 1f..14_400f && page.height in 1f..14_400f) { "Formato della pagina PDF non supportato" }
    return listOf(PrintSlice(0f, page.height, page.width.roundToInt(), page.height.roundToInt()))
  }
  val capacity = (page.width.toDouble() * A4_HEIGHT / A4_WIDTH).toFloat()
  require(page.height <= capacity * MAX_PRINT_PAGES) { "Striscia troppo lunga" }
  if (page.height <= capacity) return listOf(PrintSlice(0f, page.height, A4_WIDTH, A4_HEIGHT))
  val breaks = Breaks(capacity)
  val sheet = SheetArea(0.0, 0.0, page.width.toDouble(), page.height.toDouble())
  page.images.forEach { if (it.intersects(sheet)) breaks.avoid(it.verticalBand()) }
  page.strokes.forEach { breaks.avoid(it.verticalBand()) }
  val lineWeight = page.images.size + page.strokes.size + 1
  lines.forEach { breaks.avoid(it, lineWeight) }
  return buildList {
    var top = 0f
    while (top < page.height) {
      require(size < MAX_PRINT_PAGES) { "Troppe pagine da stampare" }
      val limit = top + capacity
      val bottom = if (limit >= page.height) page.height else breaks.best(top, limit)
      require(bottom > top) { "Taglio della pagina non valido" }
      add(PrintSlice(top, bottom, A4_WIDTH, A4_HEIGHT))
      top = bottom
    }
  }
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
