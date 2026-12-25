package dev.pampa.pampanotes.quaderno.output

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withRotation
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.intersects
import dev.pampa.pampanotes.core.quaderno.model.pdfPlace
import dev.pampa.pampanotes.core.quaderno.model.pdfTurns
import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.paperTemplate
import dev.pampa.pampanotes.core.quaderno.model.paperTint
import dev.pampa.pampanotes.quaderno.editor.PaperRenderer
import dev.pampa.pampanotes.quaderno.editor.PrintedWords
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.PdfPages
import kotlin.math.sqrt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class PrintGraphics(
  private val media: NotebookMedia,
  private val noteId: String,
  private val page: NotePage,
  private val budget: PrintBudget,
  private val backgrounds: PdfPages? = null,
  index: InkIndex = InkIndex(),
) {
  private val identity = Matrix()
  private val ink = NotebookInkRenderer(index, cachePaths = false)
  private val paper = PaperRenderer()
  private val sheet = page.copy(images = emptyList())
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

  /** White under a picture on white paper: not even a hair of it is seen along the edge. */
  private val plain = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
  private var printed: List<PrintedRun>? = null

  /** The words printed on this page. Without them, or when they cannot be read, the picture goes out alone. */
  private suspend fun printed(): List<PrintedRun> = printed ?: run {
    val pdf = page.pdf
    val words = if (pdf == null) null else backgrounds?.words(noteId, pdf.asset, pdf.index, budget::read)
    if (pdf == null || words == null) emptyList() else page.printedRuns(PrintedWords(pdf, words, page.width / page.height, page.pdfTurns), ink)
  }.also { printed = it }

  /** [searchable]: for a document, where what is printed can also be looked for. */
  suspend fun drawPdf(canvas: Canvas, layer: PrintLayer, searchable: Boolean = false) {
    val slice = layer.slice
    // Under the picture, which is as large as all of this.
    if (searchable && layer.raster) canvas.drawPrintedRuns(printed().filter { it.box.center.y >= slice.top && it.box.center.y < slice.bottom }, plain)
    val images = visibleImages(slice.top, slice.bottom)
    val kind = if (layer.foreground == null) InkLayer.ALL else InkLayer.BEHIND_TEXT
    if (!layer.raster) {
      drawPaper(canvas, slice.bottom - slice.top, null)
    } else {
      raster(slice.top, slice.bottom, images, includeInk = layer.rasterInk, kind = kind, indexed = layer.indexed) { bitmap ->
        canvas.drawBitmap(bitmap, null, RectF(0f, slice.top, page.width, slice.bottom), paint)
      }
    }
    if (!layer.rasterInk) ink.drawLayer(canvas, page.strokes, identity, false, kind, snapshot = layer.indexed)
  }

  suspend fun drawTape(canvas: Canvas, layer: PrintLayer) {
    if (layer.rasterInk) {
      val slice = layer.slice
      raster(slice.top, slice.bottom, emptyList(), includeInk = true, kind = InkLayer.TAPE, indexed = layer.indexed) { bitmap ->
        canvas.drawBitmap(bitmap, null, RectF(0f, slice.top, page.width, slice.bottom), paint)
      }
    } else ink.drawLayer(canvas, page.strokes, identity, false, InkLayer.TAPE, snapshot = layer.indexed)
  }

  suspend fun graphic(top: Float, bottom: Float, kind: InkLayer, consume: (Bitmap) -> Unit) {
    val images = if (kind == InkLayer.TAPE) emptyList() else visibleImages(top, bottom)
    raster(top, bottom, images, includeInk = true, kind = kind, consume = consume)
  }

  suspend fun selection(area: SheetArea, consume: (Bitmap) -> Unit) {
    val top = area.top.toFloat()
    val bottom = area.bottom.toFloat()
    val left = area.left.toFloat()
    val right = area.right.toFloat()
    require(bottom > top && right > left)
    val images = page.images.filter { it.intersects(area) }
    raster(top, bottom, images, includeInk = true, left = left, right = right, maxScale = 1f,
      selection = area, consume = consume)
  }

  private fun visibleImages(top: Float, bottom: Float): List<PageImage> {
    val area = SheetArea(0.0, top.toDouble(), page.width.toDouble(), bottom.toDouble())
    return page.images.filter { it.intersects(area) }
  }

  private suspend fun raster(
    top: Float,
    bottom: Float,
    images: List<PageImage>,
    includeInk: Boolean,
    left: Float = 0f,
    right: Float = page.width,
    maxScale: Float = 2f,
    selection: SheetArea? = null,
    kind: InkLayer = InkLayer.ALL,
    indexed: Boolean = false,
    consume: (Bitmap) -> Unit,
  ) {
    val height = bottom - top
    val width = right - left
    val ideal = minOf(maxScale, PRINT_EDGE / maxOf(width, height))
    val areaPixels = width * height
    val scale = minOf(ideal, sqrt(budget.rasterPixels(areaPixels * ideal * ideal) / areaPixels))
    val w = (width * scale).toInt().coerceIn(1, PRINT_EDGE)
    val h = (height * scale).toInt().coerceIn(1, PRINT_EDGE)
    budget.reserve(w.toLong() * h * 4)
    val bitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(
        when {
          kind == InkLayer.TAPE -> Color.TRANSPARENT
          page.pdf == null -> page.paperTint.lightArgb
          else -> Color.WHITE
        },
      )
      val canvas = Canvas(bitmap)
      canvas.scale(w / width, h / height)
      canvas.translate(-left, -top)
      if (kind == InkLayer.TAPE) {
        ink.drawLayer(canvas, page.strokes, identity, false, kind, snapshot = indexed)
        consume(bitmap)
        return
      }
      val pdf = page.pdf
      val background = when {
        pdf == null -> null
        backgrounds != null -> backgrounds.render(noteId, pdf.asset, pdf.index, PRINT_EDGE, budget::read)
        else -> {
          budget.read(pdf.asset.bytes)
          media.bitmap(noteId, pdf.asset, PRINT_EDGE, pdf.index)
        }
      }
      try {
        if (background != null) {
          require(background.width * background.height >= minOf(384_000, w * h)) { "Resa PDF insufficiente" }
          if (selection != null) page.pdfPlace.let { SelectedPixels(selection, it.left, it.top, it.width, it.height, it.degrees) }.apply(background)
        }
        drawPaper(canvas, height, background)
      } finally {
        background?.recycle()
      }
      for (image in images) {
        currentCoroutineContext().ensureActive()
        budget.read(image.asset.bytes)
        val mask = selection?.let { SelectedPixels(it, image.left, image.top, image.width, image.height, image.rotation) }
        val source = when {
          mask?.clipped == true -> media.croppedBitmap(noteId, image, fullResolution = true)
          image.crop == Crop() -> media.bitmap(noteId, image.asset, PRINT_EDGE)
          else -> media.croppedBitmap(noteId, image)
        }
        try {
          mask?.apply(source)
          val area = RectF(image.left, image.top, image.left + image.width, image.top + image.height)
          canvas.withRotation(image.rotation % 360f, area.centerX(), area.centerY()) {
            drawBitmap(source, null, area, paint)
          }
        } finally {
          source.recycle()
        }
      }
      currentCoroutineContext().ensureActive()
      if (includeInk) ink.drawLayer(canvas, page.strokes, identity, false, kind, snapshot = indexed)
      // It was painted all over: said so, a PDF keeps one picture of it, and not another one for what can be seen through.
      bitmap.setHasAlpha(false)
      consume(bitmap)
    } finally {
      bitmap.recycle()
    }
  }

  private fun drawPaper(canvas: Canvas, height: Float, background: Bitmap?) {
    if (page.pdf == null && (page.paper != Paper.PLAIN || page.paperTemplate != PaperTemplate.STANDARD)) {
      require(height <= 64 * page.width) { "Rigatura troppo estesa" }
    }
    paper.draw(canvas, sheet, identity, dark = false) { _, _ -> checkNotNull(background) }
  }

}
