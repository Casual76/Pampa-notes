package dev.pampa.pampanotes.quaderno.output

import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.intersects
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import kotlin.math.ceil
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class PrintLayer(
  val slice: PrintSlice,
  val desiredPixels: Float,
  val background: Boolean,
  val vectorCost: Long,
  val hasInk: Boolean,
  val workingBytes: Long,
) {
  val minPixels = minOf(ceil(desiredPixels).toLong(), MIN_PIXELS)
  val savings = vectorCost - if (background) 0L else minPixels * 4
  var rasterInk = false
  val raster get() = background || rasterInk
}

internal class PrintBudget(maxBytes: Long = minOf(96L shl 20, Runtime.getRuntime().maxMemory() / 3)) {
  private var available = maxBytes
  private var mediaBytes = 2L shl 30
  private var imagePages = 0
  private var reservedPixels = 0L
  private var planned = false

  fun include(page: NotePage, text: Boolean) {
    require(page.images.size <= 1024 && page.strokes.size <= 50_000) { "Troppi elementi sul foglio" }
    if (text) {
      require(page.text.value.length <= 250_000 && page.text.spans.size <= 4096) { "Testo troppo complesso" }
      reserve(page.text.value.length * 24L)
    }
    if (page.images.isNotEmpty() || page.pdf != null) imagePages++
  }

  /** For a bitmap the renderer records only the visible paths and evicts old geometry. */
  fun includeRegion(page: NotePage, bounds: Rect, index: InkIndex = InkIndex()) {
    include(page, text = false)
    var largest = 0
    index.visit(page.strokes, bounds) { _, window ->
      largest = maxOf(largest, window.pointCount)
    }
    reserve(page.strokes.size * 256L + largest * 208L)
  }

  suspend fun plan(page: NotePage, slices: List<PrintSlice>): List<PrintLayer> {
    val index = InkIndex()
    return slices.map { slice ->
      currentCoroutineContext().ensureActive()
      val height = slice.bottom - slice.top
      val clip = Rect(0, slice.top.toInt(), ceil(page.width).toInt(), ceil(slice.bottom).toInt())
      var ink = 0L
      var largest = 0
      index.visit(page.strokes, clip) { _, window ->
        ink += 256L + window.pointCount * 208L
        largest = maxOf(largest, window.pointCount)
      }
      val area = SheetArea(0.0, slice.top.toDouble(), page.width.toDouble(), slice.bottom.toDouble())
      val background = page.pdf != null || page.images.any { it.intersects(area) }
      val grid = if (!background && page.paper != Paper.PLAIN) {
        val rows = (36f * height / page.width).toLong() + 3
        val marks = if (page.paper == Paper.DOTS) rows * 39 else rows + 39
        marks * 80L
      } else 0L
      val ideal = minOf(2f, PRINT_EDGE / maxOf(page.width, height))
      PrintLayer(slice, page.width * height * ideal * ideal, background, ink + grid, ink != 0L,
        workingBytes = page.strokes.size * 256L + largest * 208L)
    }
  }

  /** PdfDocument retains vector operations and images up to writeTo. Plan the entire document first. */
  fun allocate(layers: List<PrintLayer>) {
    check(!planned)
    planned = true
    reserve(layers.maxOfOrNull { it.workingBytes } ?: 0L)
    var required = layers.sumOf { it.vectorCost + if (it.background) it.minPixels * 4 else 0L }
    if (required > available) {
      val candidates = layers.filter { it.hasInk && it.savings > 0L }.sortedByDescending { it.savings }
      for (layer in candidates) {
        layer.rasterInk = true
        required -= layer.savings
        if (required <= available) break
      }
    }
    require(required <= available) { "Memoria insufficiente per una resa leggibile" }
    reservedPixels = layers.sumOf { if (it.raster) it.minPixels else 0L }
    imagePages = layers.count { it.raster }
    reserve(layers.sumOf { if (it.rasterInk) 0L else it.vectorCost })
  }

  fun rasterPixels(desired: Float): Float {
    val minimum = minOf(ceil(desired).toLong(), MIN_PIXELS)
    if (planned) reservedPixels -= minimum
    check(reservedPixels >= 0)
    val pixels = minOf(available / 4 - reservedPixels, maxOf(minimum, available / (4 * maxOf(1, imagePages))))
    require(pixels >= minimum) { "Memoria insufficiente per una resa leggibile" }
    if (imagePages > 0) imagePages--
    return pixels.toFloat()
  }

  fun reserve(bytes: Long) {
    require(bytes in 0..available) { "Memoria di stampa insufficiente" }
    available -= bytes
  }

  fun read(bytes: Long) {
    require(bytes in 0..mediaBytes) { "Troppo materiale da elaborare" }
    mediaBytes -= bytes
  }
}

private const val MIN_PIXELS = 384_000L
internal const val PRINT_EDGE = 2048
