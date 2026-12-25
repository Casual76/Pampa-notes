package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.core.graphics.createBitmap
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.intersects
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.paperTint
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.PdfPages
import dev.pampa.pampanotes.core.quaderno.output.JoinedPdf
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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
    /** The page as it is in the note, when it has words: they are laid out again when it is its turn, and not kept for all the others. */
    val typed: NotePage?,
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
    asTheyAre: Boolean = false,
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
      val groupSheets = mutableListOf<PrintPage>()
      var groupPages = 0
      for (note in if (asTheyAre) group else group.map { it.withFlowingText(app) }) for (original in note.pages) {
        currentCoroutineContext().ensureActive()
        if (original.pdf != null) hasPdf = true
        budget.accept(original)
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
        groupSheets += PrintPage(note.info.id, page, whole, original.takeIf { text != null }, budget.plan(page, slices, text))
      }
      // As it will be written: a few sheets at a time, each time with all the memory there is.
      for (sheets in groupSheets.byMemory(budget)) {
        val room = pdfBudget()
        for (sheet in sheets) room.include(sheet.page, text = true)
        room.allocate(sheets.flatMap { it.layers })
      }
      val groupLayers = groupSheets.flatMap { it.layers }
      totalOutputPages += groupLayers.size
      if (groupLayers.any { it.rasterInk || it.foreground?.rasterInk == true }) anyDenseInk = true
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
    /** For a document: what is printed in it can also be looked for. On paper there is nothing to look for. */
    searchable: Boolean = false,
    /** Every text is already on the pages it needs: some of its pages can have been left out, and it does not go looking for them. */
    asTheyAre: Boolean = false,
    /** On which sheet each page begins, from 1, and how many there are. */
    placed: (Map<String, Int>, Int) -> Unit = { _, _ -> },
  ) = write(output, notes.sumOf { note -> note.pages.sumOf { if (note.printsWhole(it)) 1 else ceil(it.height / a4Capacity(it.width)).toInt() } }) { destination ->
    require(notes.size in 1..MAX_PRINT_PAGES && notes.sumOf { it.pages.size.toLong() } <= MAX_PRINT_PAGES)
    for (note in notes) {
      currentCoroutineContext().ensureActive()
      note.validate()
    }
    // A text which is longer than its page would not be printed at all: it goes on the next ones, as in the note.
    val laidOut = if (asTheyAre) notes else notes.map { it.withFlowingText(app) }
    val measure = pdfBudget()
    val planned = mutableListOf<PrintPage>()
    var count = 0
    for (note in laidOut) for (original in note.pages) {
      currentCoroutineContext().ensureActive()
      measure.accept(original)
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
      planned.add(PrintPage(note.info.id, page, whole, original.takeIf { text != null }, measure.plan(page, slices, text)))
    }
    val total = planned.sumOf { it.layers.size }
    var sheet = 1
    placed(planned.associate { page -> (page.page.id to sheet).also { sheet += page.layers.size } }, total)
    var done = 0
    val onPage = { progress.value = ++done to total }
    val groups = planned.byMemory(measure)
    media.pdfPages().use { backgrounds ->
      // Without a picture in it there is nothing to make smaller.
      if (groups.size == 1 && planned.all { sheet -> sheet.layers.none { it.background } }) {
        writeGroup(planned, backgrounds, destination, searchable, onPage)
        return@use
      }
      // What has been written goes to the disk, and does not stay in memory for the pages which come after.
      val joined = JoinedPdf(destination, picture = ::jpeg)
      for (group in groups) {
        currentCoroutineContext().ensureActive()
        val part = File.createTempFile("qn-print-part-", ".pdf", app.cacheDir)
        try {
          part.outputStream().buffered().use { writeGroup(group, backgrounds, it, searchable, onPage) }
          joined.add(part, group.sumOf { it.layers.size })
          // Where there is no more room, or nobody waits any more, the pages after this one are not written for nothing.
          destination.check()
        } finally { part.delete() }
      }
      joined.finish()
    }
  }

  /** Consecutive sheets which can be in memory together, at a size at which they can be read. A sheet alone always is. */
  private fun List<PrintPage>.byMemory(measure: PrintBudget): List<List<PrintPage>> {
    val groups = mutableListOf<MutableList<PrintPage>>()
    var used = 0L
    var read = 0L
    var opened: Pair<String, Asset>? = null
    for (sheet in this) {
      // The page itself is there each time it is drawn, also for a part of it.
      val whole = sheet.page.text.value.length * 24L + sheet.page.strokes.size * 288L
      var layers = mutableListOf<PrintLayer>()
      fun close() {
        if (layers.isNotEmpty()) groups.last() += PrintPage(sheet.noteId, sheet.page, sheet.paginated, sheet.typed, layers)
        layers = mutableListOf()
      }
      for (layer in sheet.layers) {
        val own = measure.wanted(listOf(layer))
        val area = SheetArea(0.0, layer.slice.top.toDouble(), sheet.page.width.toDouble(), layer.slice.bottom.toDouble())
        val photos = sheet.page.images.sumOf { if (it.intersects(area)) it.asset.bytes else 0L }
        val pdf = sheet.page.pdf?.let { sheet.noteId to it.asset }
        val page = if (layers.isEmpty()) whole else 0L
        val source = if (pdf != null && pdf != opened) pdf.second.bytes else 0L
        if (groups.isEmpty() || used > 0L && (used + own + page > measure.room || read + photos + source > PrintBudget.READS)) {
          close()
          groups += mutableListOf<PrintPage>()
          used = own + whole
          read = photos + (pdf?.second?.bytes ?: 0L)
        } else {
          used += own + page
          read += photos + source
        }
        opened = pdf ?: opened
        layers += layer
      }
      close()
    }
    return groups
  }

  /** The picture of a page as the camera would keep it: a scan takes a tenth of the room, and a page of words is left as it is if it is smaller. */
  private fun jpeg(width: Int, height: Int, rgb: ByteArray): ByteArray? {
    val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      val row = IntArray(width)
      var at = 0
      for (y in 0 until height) {
        for (x in 0 until width) {
          row[x] = Color.rgb(rgb[at].toInt() and 255, rgb[at + 1].toInt() and 255, rgb[at + 2].toInt() and 255)
          at += 3
        }
        bitmap.setPixels(row, 0, width, 0, y, width, 1)
      }
      val out = ByteArrayOutputStream(width * height / 8)
      return if (bitmap.compress(Bitmap.CompressFormat.JPEG, 86, out)) out.toByteArray() else null
    } finally {
      bitmap.recycle()
    }
  }

  private suspend fun writeGroup(sheets: List<PrintPage>, backgrounds: PdfPages, destination: OutputStream, searchable: Boolean, onPage: () -> Unit) {
    val budget = pdfBudget()
    for (sheet in sheets) budget.include(sheet.page, text = true)
    budget.allocate(sheets.flatMap { it.layers })
    val document = PdfDocument()
    try {
        var number = 0
        for (sheet in sheets) {
          val page = sheet.page
          val text = sheet.typed?.let { PrintText(app, it) }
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
              graphics.drawPdf(canvas, layer, searchable)
              text?.draw(canvas)
              layer.foreground?.let { graphics.drawTape(canvas, it) }
            } finally {
              document.finishPage(target)
            }
            onPage()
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
   * A sheet which is too tall to be read in one image gives only what is [seen] of it, as it is on the screen.
   */
  suspend fun writePageImage(
    note: NotebookDocument,
    pageIndex: Int,
    output: OutputStream,
    seen: RectF? = null,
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
    val area = RectF(0f, 0f, page.width, page.height)
    if (!note.paginated && page.isTallerThanAnImage) {
      area.bottom = page.width * MAX_IMAGE_ASPECT
      seen?.takeIf { listOf(it.left, it.top, it.right, it.bottom).all(Float::isFinite) && it.right > 0f && it.left < page.width && it.bottom > 0f && it.top < page.height && it.left < it.right && it.top < it.bottom }?.let {
        area.left = it.left.coerceIn(0f, page.width - 1f)
        area.top = it.top.coerceIn(0f, page.height - 1f)
        area.right = it.right.coerceIn(area.left + 1f, page.width)
        area.bottom = it.bottom.coerceIn(area.top + 1f, minOf(page.height, area.top + page.width * MAX_SEEN_ASPECT))
      }
    }
    val scale = minOf(2f, maxEdge / maxOf(area.width(), area.height()))
    val w = (area.width() * scale).toInt().coerceIn(1, maxEdge.toInt())
    val h = (area.height() * scale).toInt().coerceIn(1, maxEdge.toInt())
    val bitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(if (page.pdf == null) page.paperTint.lightArgb else Color.WHITE)
      val canvas = Canvas(bitmap)
      canvas.scale(w / area.width(), h / area.height())
      canvas.translate(-area.left, -area.top)
      canvas.clipRect(area)
      media.pdfPages().use { backgrounds ->
        val graphics = PrintGraphics(media, note.info.id, page, budget, backgrounds)
        val slice = PrintSlice(area.top, area.bottom, (page.width * w / area.width()).roundToInt().coerceAtLeast(1), h)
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

  private suspend fun write(output: OutputStream, pages: Int = 1, render: suspend (PrintOutput) -> Unit) = withContext(Dispatchers.IO) {
    printLock.withLock {
      // Two minutes, and three seconds for each page: a whole handout takes longer than a sheet.
      withTimeoutOrNull(120_000L + minOf(pages, MAX_PRINT_PAGES) * 3_000L) {
        val destination = PrintOutput(output, currentCoroutineContext())
        try {
          render(destination)
        } finally { progress.value = null }
        destination.verify()
      } ?: throw IOException("Tempo di esportazione esaurito")
    }
  }

  companion object {
    private val progress = MutableStateFlow<Pair<Int, Int>?>(null)
    /** Of the PDF which is being written, how many sheets are ready and of how many. One is written at a time. */
    val written: StateFlow<Pair<Int, Int>?> = progress
    private val printLock = Mutex()
  }
}

/** How many times taller than wide an image can be, and its words still be read. */
private const val MAX_IMAGE_ASPECT = 2.5f
/** The tallest phone, with the sheet as small as it can be: what is seen is all there. */
private const val MAX_SEEN_ASPECT = 3.5f

/** An image does not hold all of it: a part is sent. */
internal val NotePage.isTallerThanAnImage get() = height > width * MAX_IMAGE_ASPECT

private class PrintOutput(private val output: OutputStream, private val task: CoroutineContext) : OutputStream() {
  private var failure: Exception? = null
  private var written = 0L

  override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

  override fun write(b: ByteArray, off: Int, len: Int) {
    if (failure != null) return
    try {
      task.ensureActive()
      if (written + len > JoinedPdf.MAX_BYTES) throw IOException("File esportato troppo grande")
      output.write(b, off, len)
      written += len
    } catch (error: Exception) {
      failure = error
    }
  }

  fun check() {
    failure?.let { throw it }
    task.ensureActive()
  }

  fun verify() {
    check()
    if (written == 0L) throw IOException("Esportazione vuota")
  }
}
