package dev.pampa.pampanotes.quaderno.output

import android.graphics.Rect
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.intersects
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.paperTemplate
import dev.pampa.pampanotes.core.quaderno.model.rulingPitch
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.InkWindow
import dev.pampa.pampanotes.quaderno.ink.TapeCost
import java.util.IdentityHashMap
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
  val foreground: PrintLayer? = null,
  val indexed: Boolean = false,
) {
  val minPixels = minOf(ceil(desiredPixels).toLong(), MIN_PIXELS)
  val savings = vectorCost - if (background) 0L else minPixels * 4
  var rasterInk = false
  val raster get() = background || rasterInk
}

internal class PrintBudget(maxBytes: Long = minOf(96L shl 20, Runtime.getRuntime().maxMemory() / 3)) {
  /** What there is at the beginning, with something left aside for the work on the page of the moment. */
  val room = maxBytes / 5 * 4
  private var available = maxBytes
  private var mediaBytes = READS
  private var imagePages = 0
  private var reservedPixels = 0L
  private var planned = false

  /** Said before its words are laid out, and not after. */
  fun accept(page: NotePage, text: Boolean = true) {
    require(page.images.size <= 1024 && page.strokes.size <= 50_000) { "Troppi elementi sul foglio" }
    if (text) require(page.text.value.length <= 250_000 && page.text.spans.size <= 4096) { "Testo troppo complesso" }
  }

  fun include(page: NotePage, text: Boolean) {
    accept(page, text)
    if (text) reserve(page.text.value.length * 24L)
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

  suspend fun plan(page: NotePage, slices: List<PrintSlice>, text: PrintText? = null): List<PrintLayer> {
    val index = InkIndex()
    // A print job holds an immutable page. Build one spatial index per pass
    // instead of reading every stroke again for every A4 sheet.
    val indexed = slices.size > 1 && page.strokes.size >= InkIndex.MIN_INDEX_SIZE
    // Ordered references, bucket heads and two arrays of stroke indices.
    val perStroke = if (indexed) 288L else 256L
    // A tape is a curved outline and maybe a pattern: its points say nothing about its size.
    val tapes = TapeCost()
    val tapeBytes = IdentityHashMap<PenStroke, Long>()
    val containsText = page.text.value.isNotEmpty() || page.text.paragraphs.isNotEmpty()
    return slices.map { slice ->
      currentCoroutineContext().ensureActive()
      val separateTape = text?.intersects(slice) ?: containsText
      val height = slice.bottom - slice.top
      val clip = Rect(0, slice.top.toInt(), ceil(page.width).toInt(), ceil(slice.bottom).toInt())
      var ink = 0L
      var tape = 0L
      var largest = 0
      fun measure(stroke: PenStroke, window: InkWindow) {
        val bytes = if (stroke.brush == Brush.TAPE) tapeBytes.getOrPut(stroke) { tapes.bytes(stroke) }
          else 256L + window.pointCount * 208L
        if (separateTape && stroke.brush == Brush.TAPE) tape += bytes else ink += bytes
        largest = maxOf(largest, window.pointCount)
      }
      if (indexed) index.visitSnapshot(page.strokes, clip, draw = ::measure)
      else index.visit(page.strokes, clip, draw = ::measure)
      val area = SheetArea(0.0, slice.top.toDouble(), page.width.toDouble(), slice.bottom.toDouble())
      val background = page.pdf != null || page.images.any { it.intersects(area) }
      val grid = if (!background && (page.paper != Paper.PLAIN || page.paperTemplate != PaperTemplate.STANDARD)) {
        val pitch = page.rulingPitch
        val rows = (height / pitch).toLong() + 3
        val columns = (page.width / pitch).toLong() + 3
        val marks = when (page.paperTemplate) {
          PaperTemplate.ISOMETRIC -> columns + 2L * (rows + columns)
          PaperTemplate.STAFF -> 7L * ((height / (pitch * 3.36f)).toLong() + 2L)
          PaperTemplate.CORNELL, PaperTemplate.WIDE_MARGIN -> rows + 4L
          PaperTemplate.STANDARD -> if (page.paper == Paper.DOTS) rows * columns else rows + columns
        }
        marks * 80L
      } else 0L
      val ideal = minOf(2f, PRINT_EDGE / maxOf(page.width, height))
      val pixels = page.width * height * ideal * ideal
      // The text stays selectable even when dense handwriting has to be rasterized.
      // Account for a transparent foreground only on slices with both text and tape.
      val foreground = if (tape > 0) PrintLayer(slice, pixels, false, tape, true, 0, indexed = indexed) else null
      PrintLayer(slice, pixels, background, ink + grid, ink != 0L,
        workingBytes = page.strokes.size * perStroke + largest * 208L, foreground = foreground, indexed = indexed)
    }
  }

  /**
   * What these sheets want, to be read well: the pictures of a handout as large as they are useful, and not only as large as they can be
   * endured. A document which wants more than there is, is written a few pages at a time.
   */
  fun wanted(layers: List<PrintLayer>): Long = layers.sumOf { layer ->
    val foreground = layer.foreground
    layer.vectorCost + (foreground?.vectorCost ?: 0L) + if (layer.background) minOf(layer.desiredPixels.toLong(), GOOD_PIXELS) * 4 else 0L
  }

  /** PdfDocument retains vector operations and images up to writeTo. Plan the entire document first. */
  fun allocate(pages: List<PrintLayer>) {
    val layers = pages.flatMap { listOfNotNull(it, it.foreground) }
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

  companion object {
    /** What can be read from the note for sheets which are in memory together. */
    const val READS = 2L shl 30
  }
}

private const val MIN_PIXELS = 384_000L
/** An A4 sheet at a hundred and thirty points for each inch: small print can be read, and enlarged. */
private const val GOOD_PIXELS = 1_600_000L
internal const val PRINT_EDGE = 2048
