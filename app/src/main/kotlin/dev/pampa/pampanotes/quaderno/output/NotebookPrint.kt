package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import androidx.core.graphics.createBitmap
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.paperTint
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.PdfPages
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class NotebookPrint internal constructor(
  context: Context,
  private val media: NotebookMedia,
  private val pdfBudget: () -> PrintBudget,
) {
  constructor(context: Context, media: NotebookMedia) : this(context, media, { PrintBudget() })

  private val app = context.applicationContext ?: context

  private class PrintPage(
    val noteId: String,
    val page: NotePage,
    val paginated: Boolean,
    val text: PrintText?,
    val layers: List<PrintLayer>,
  )

  internal data class PdfDryRun(
    val outputPages: Int,
    val willRasterizePdf: Boolean,
    val willRasterizeDenseInk: Boolean,
    val oversizedElements: List<OversizedElement>,
    val continuousSheets: List<ContinuousSheetInfo>,
  )

  /** Q8 · Stima leggera in memoria del budget PDF (senza allocare bitmap) per il riepilogo pre-esportazione. */
  internal suspend fun dryRunPdf(
    notes: List<NotebookDocument>,
    pageBreaks: Map<String, List<Float>> = emptyMap(),
    oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
    separate: Boolean = false,
  ): PdfDryRun {
    val oversized = mutableListOf<OversizedElement>()
    val continuous = mutableListOf<ContinuousSheetInfo>()
    var hasPdf = false
    var totalOutputPages = 0
    var anyDenseInk = false
    val groups = if (separate && notes.size > 1) notes.map { listOf(it) } else listOf(notes)
    for (group in groups) {
      currentCoroutineContext().ensureActive()
      val budget = pdfBudget()
      for (note in group) {
        note.pages.forEach { budget.include(it, text = true) }
      }
      val groupLayers = mutableListOf<PrintLayer>()
      var groupPages = 0
      for (note in group) for (original in note.pages) {
        currentCoroutineContext().ensureActive()
        if (original.pdf != null) hasPdf = true
        val whole = note.printsWhole(original)
        val text = if (original.text.value.isEmpty() && original.text.paragraphs.isEmpty() && original.text.tables.isEmpty()) null
          else PrintText(app, original)
        val page = text?.forPrint(original, whole) ?: original
        val lines = text?.lines.orEmpty()
        val manual = pageBreaks[breakKey(note.info.id, page.id)] ?: pageBreaks[page.id]
        val plan = paginate(note.info.id, page, whole, lines, manual.orEmpty(), oversizedPolicy)
        val slices = plan.slices
        oversized += plan.oversized
        groupPages += slices.size
        if (groupPages > MAX_PRINT_PAGES) throw PrintPageLimit()
        if (!whole && (page.height > a4Capacity(page.width) || slices.size > 1)) {
          continuous += ContinuousSheetInfo(
            note.info.id, note.info.title, page.id, page.width, page.height, a4Capacity(page.width),
            slices.dropLast(1).map { it.bottom }, slices, manual,
            number = if (note.pages.size > 1) note.pages.indexOf(original) + 1 else null,
          )
        }
        groupLayers += budget.plan(page, slices, text)
      }
      if (groupLayers.isNotEmpty()) budget.allocate(groupLayers)
      totalOutputPages += groupLayers.size
      if (groupLayers.any { it.rasterInk }) anyDenseInk = true
    }
    return PdfDryRun(
      outputPages = totalOutputPages,
      willRasterizePdf = hasPdf,
      willRasterizeDenseInk = anyDenseInk,
      oversizedElements = oversized,
      continuousSheets = continuous,
    )
  }

  suspend fun writePdf(
    notes: List<NotebookDocument>,
    output: OutputStream,
    pageBreaks: Map<String, List<Float>> = emptyMap(),
    oversizedPolicy: OversizedPolicy = OversizedPolicy.SPLIT,
  ) = write(output) { destination ->
    require(notes.size in 1..MAX_PRINT_PAGES && notes.sumOf { it.pages.size.toLong() } <= MAX_PRINT_PAGES)
    val budget = pdfBudget()
    for (note in notes) {
      currentCoroutineContext().ensureActive()
      note.pages.forEach { budget.include(it, text = true) }
      note.validate()
    }
    val planned = mutableListOf<PrintPage>()
    var count = 0
    for (note in notes) for (original in note.pages) {
      currentCoroutineContext().ensureActive()
      val whole = note.printsWhole(original)
      val text = if (original.text.value.isEmpty() && original.text.paragraphs.isEmpty() && original.text.tables.isEmpty()) null
        else PrintText(app, original)
      val page = text?.forPrint(original, whole) ?: original
      val slices = printSlices(
        page,
        whole,
        text?.lines.orEmpty(),
        manualBreaks = pageBreaks[breakKey(note.info.id, page.id)] ?: pageBreaks[page.id].orEmpty(),
        oversizedPolicy = oversizedPolicy,
      )
      count += slices.size
      if (count > MAX_PRINT_PAGES) throw PrintPageLimit()
      planned.add(PrintPage(note.info.id, page, whole, text, budget.plan(page, slices, text)))
    }
    budget.allocate(planned.flatMap { it.layers })
    val document = PdfDocument()
    try {
      media.pdfPages().use { backgrounds ->
        var number = 0
        for (sheet in planned) {
          val page = sheet.page
          val graphics = PrintGraphics(media, sheet.noteId, page, budget, backgrounds)
          for (layer in sheet.layers) {
            currentCoroutineContext().ensureActive()
            val slice = layer.slice
            val info = PdfDocument.PageInfo.Builder(slice.width, slice.height, ++number).create()
            val target = document.startPage(info)
            try {
              val canvas = target.canvas
              canvas.drawColor(if (page.pdf == null) page.paperTint.lightArgb else Color.WHITE)
              if (slice.fitToPage && slice.bottom > slice.top) {
                val sliceH = slice.bottom - slice.top
                val scale = minOf(slice.width / page.width, slice.height / sliceH)
                val dx = ((slice.width - page.width * scale) / 2f).coerceAtLeast(0f)
                val dy = ((slice.height - sliceH * scale) / 2f).coerceAtLeast(0f)
                canvas.translate(dx, dy)
                canvas.scale(scale, scale)
                canvas.translate(0f, -slice.top)
                check(canvas.clipRect(0f, slice.top, page.width, slice.bottom))
              } else {
                val scale = slice.width / page.width
                canvas.scale(scale, if (sheet.paginated) slice.height / page.height else scale)
                canvas.translate(0f, -slice.top)
                check(canvas.clipRect(0f, slice.top, page.width, slice.bottom))
              }
              graphics.drawPdf(canvas, layer)
              sheet.text?.draw(canvas)
              layer.foreground?.let { graphics.drawTape(canvas, it) }
            } finally {
              document.finishPage(target)
            }
          }
        }
      }
      currentCoroutineContext().ensureActive()
      document.writeTo(destination)
    } finally {
      document.close()
    }
  }

  /**
   * N6 / M9 · Esporta una singola pagina come PNG in chiaro (carta bianca, sfondo PDF, foto, tratti, testo/tabelle e
   * nastri) pronta per la condivisione verso altre app, anche se l'editor è in vista scura.
   * Su note continue molto lunghe limita la fascia verticale (max `2.5×` la larghezza, partendo da [viewportTop])
   * evitando di generare strisce verticali illeggibili da ~70 px di larghezza.
   */
  suspend fun writePageImage(
    note: NotebookDocument,
    pageIndex: Int,
    output: OutputStream,
    viewportTop: Float = 0f,
    viewportHeight: Float? = null,
  ) = write(output) { destination ->
    require(pageIndex in note.pages.indices) { "Pagina non disponibile" }
    note.validate()
    val original = note.pages[pageIndex]
    val text = if (original.text.value.isEmpty() && original.text.paragraphs.isEmpty() && original.text.tables.isEmpty()) null
      else PrintText(app, original, dark = false)
    val page = text?.forPrint(original, note.paginated) ?: original
    val budget = pdfBudget()
    budget.include(page, text = text != null)
    val maxEdge = 2048f
    val maxContinuousHeight = page.width * MAX_CONTINUOUS_PNG_ASPECT
    val sliceTop: Float
    val sliceHeight: Float
    if (!note.paginated && page.height > maxContinuousHeight) {
      val safeTop = if (viewportTop.isFinite()) viewportTop else 0f
      val safeHeight = viewportHeight?.takeIf { it.isFinite() && it > 0f }
      val desiredH = safeHeight?.coerceIn(page.width * 0.5f, maxContinuousHeight) ?: maxContinuousHeight
      sliceTop = safeTop.coerceIn(0f, (page.height - desiredH).coerceAtLeast(0f))
      sliceHeight = minOf(desiredH, page.height - sliceTop).coerceAtLeast(1f)
    } else {
      sliceTop = 0f
      sliceHeight = page.height
    }
    val scale = minOf(2f, maxEdge / maxOf(page.width, sliceHeight))
    val w = (page.width * scale).toInt().coerceIn(1, maxEdge.toInt())
    val h = (sliceHeight * scale).toInt().coerceIn(1, maxEdge.toInt())
    val bitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(if (page.pdf == null) page.paperTint.lightArgb else Color.WHITE)
      val canvas = Canvas(bitmap)
      canvas.scale(w / page.width, h / sliceHeight)
      canvas.translate(0f, -sliceTop)
      canvas.clipRect(0f, sliceTop, page.width, sliceTop + sliceHeight)
      media.pdfPages().use { backgrounds ->
        val graphics = PrintGraphics(media, note.info.id, page, budget, backgrounds)
        val slice = PrintSlice(sliceTop, sliceTop + sliceHeight, w, h)
        val layers = budget.plan(page, listOf(slice), text)
        budget.allocate(layers)
        val layer = layers.single()
        graphics.drawPdf(canvas, layer)
        text?.draw(canvas)
        layer.foreground?.let { graphics.drawTape(canvas, it) }
      }
      currentCoroutineContext().ensureActive()
      if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, destination)) throw IOException("Scrittura PNG non riuscita")
    } finally {
      bitmap.recycle()
    }
  }

  suspend fun writeGraphic(
    note: NotebookDocument,
    pageIndex: Int,
    top: Float,
    height: Float,
    output: OutputStream,
  ) = WordGraphics(note, null).render(pageIndex, top, height, output)

  internal inner class WordGraphics(
    private val note: NotebookDocument,
    private val backgrounds: PdfPages?,
    private val indexed: (() -> Unit)? = null,
  ) {
    private var previousPage = -1
    private val index = InkIndex(indexed)

    suspend fun render(
      pageIndex: Int, top: Float, height: Float, output: OutputStream, layer: InkLayer = InkLayer.ALL,
    ) = write(output) { destination ->
      require(pageIndex in note.pages.indices) { "Pagina non disponibile" }
      val page = note.pages[pageIndex]
      val bottom = top + height
      require(top >= 0f && height > 0f && (1f / height).isFinite() && bottom > top && bottom <= page.height) {
        "Zona del foglio non valida"
      }
      if (previousPage < 0) note.validate()
      if (previousPage != pageIndex) index.clear()
      previousPage = pageIndex
      val budget = PrintBudget()
      budget.includeRegion(page, Rect(0, top.toInt(), ceil(page.width).toInt(), ceil(bottom).toInt()), index)
      PrintGraphics(media, note.info.id, page, budget, backgrounds, index).graphic(top, bottom, layer) { bitmap ->
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, destination)) throw IOException("Scrittura PNG non riuscita")
      }
    }
  }

  private suspend fun write(output: OutputStream, render: suspend (OutputStream) -> Unit) = withContext(Dispatchers.IO) {
    printLock.withLock {
      withTimeoutOrNull(120_000L) {
        val destination = PrintOutput(output, currentCoroutineContext())
        render(destination)
        destination.verify()
      } ?: throw IOException("Tempo di esportazione esaurito")
    }
  }

  private companion object {
    val printLock = Mutex()
    const val MAX_CONTINUOUS_PNG_ASPECT = 2.5f
  }
}

private class PrintOutput(private val output: OutputStream, private val task: CoroutineContext) : OutputStream() {
  private var failure: Exception? = null
  private var written = 0L

  override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

  override fun write(b: ByteArray, off: Int, len: Int) {
    if (failure != null) return
    try {
      task.ensureActive()
      if (written + len > (128L shl 20)) throw IOException("File esportato troppo grande")
      output.write(b, off, len)
      written += len
    } catch (error: Exception) {
      failure = error
    }
  }

  fun verify() {
    failure?.let { throw it }
    task.ensureActive()
    if (written == 0L) throw IOException("Esportazione vuota")
  }
}
