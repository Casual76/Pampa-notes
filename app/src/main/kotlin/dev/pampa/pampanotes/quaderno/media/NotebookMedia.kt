package dev.pampa.pampanotes.quaderno.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import androidx.annotation.WorkerThread
import androidx.core.graphics.scale
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.IntSize
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageLinks
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageOutline
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageRead
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageSource
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.antigravity.fluidengine.viewer.FluidViewerException
import dev.antigravity.fluidengine.viewer.FluidViewerFailure
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfDocument
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfIsolation
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.output.RasterPdf
import dev.pampa.pampanotes.core.quaderno.storage.ImageProjection
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.migration.LegacyInkImport
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class NotebookMedia internal constructor(
  context: Context,
  private val store: NotebookStore,
  private val openPdf: suspend (Context, File) -> NotebookPdf,
) : ImageProjection {
  constructor(context: Context, store: NotebookStore) : this(context, store, ::openIsolatedPdf)

  private val app = context.applicationContext ?: context

  /** Files are private render inputs. Never walk other cache directories or remove an active copy. */
  internal suspend fun cleanAbandonedCopies(force: Boolean = false) = withContext(Dispatchers.IO) {
    // MEDIUM-6 · Lo sweep ampio dei temporanei di stampa/export/import corre solo una volta all'avvio del processo
    // (o esplicitamente nei test con force=true), così non cancella mai file temporanei vivi di altri flussi.
    val broadSweep = force || sweptAbandoned.compareAndSet(false, true)
    mediaLock.withLock {
      for (file in app.cacheDir.listFiles().orEmpty()) {
        if (file in openCopies || Files.isSymbolicLink(file.toPath())) continue
        if (file.isFile && (file.name == "quaderno-media.tmp" || OWNED_MEDIA_TEMP.matches(file.name) ||
            (broadSweep && OWNED_STARTUP_TEMP.matches(file.name)))) {
          file.delete()
        } else if (broadSweep && file.isDirectory && OWNED_TEMP_DIR.matches(file.name)) {
          deleteDirectorySafe(file)
        }
      }
      LegacyInkImport.cleanAbandonedSurfaces(app.cacheDir)
    }
  }

  private fun deleteDirectorySafe(dir: File, maxDepth: Int = 8) {
    if (maxDepth <= 0 || Files.isSymbolicLink(dir.toPath())) return
    for (child in dir.listFiles().orEmpty()) {
      if (Files.isSymbolicLink(child.toPath())) {
        // MEDIUM-6 · Rimuove il link simbolico senza mai seguirlo, così la directory padre può essere eliminata.
        Files.deleteIfExists(child.toPath())
        continue
      }
      if (child.isDirectory) deleteDirectorySafe(child, maxDepth - 1) else child.delete()
    }
    dir.delete()
  }

  /** N1 · Il file di una foto copiata coi tratti, verificato, in [file]: per incollarla in un'altra nota. */
  internal suspend fun copyAsset(noteId: String, asset: Asset, file: File) = withContext(Dispatchers.IO) {
    copyVerified(noteId, asset, file)
  }

  private suspend fun copyVerified(noteId: String, asset: Asset, file: File) {
    val task = currentCoroutineContext()
    file.outputStream().use { output ->
      store.copyAsset(noteId, asset, object : OutputStream() {
        override fun write(b: Int) { task.ensureActive(); output.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { task.ensureActive(); output.write(b, off, len) }
      })
    }
    task.ensureActive()
  }

  suspend fun imageNote(source: File, title: String, folderId: String): NotebookDocument {
    val page = NotePage()
    val image = placeImage(source, page, SheetPoint(page.width / 2.0, page.height / 2.0))
    return NotebookDocument(
      info = NoteInfo(title = title, folderId = folderId),
      pages = listOf(page.copy(images = listOf(image))),
    ).also { it.validate() }
  }

  suspend fun placeImage(source: File, page: NotePage, center: SheetPoint): PageImage = withContext(Dispatchers.IO) {
    require(page.width in 1f..100_000f && page.height in 1f..10_000_000f) { "Misure del foglio non valide" }
    val image = NotebookImages.inspect(source)
    val availableHeight = minOf(page.height, page.width * 1.5f, 100_000f)
    val scale = 0.8f * minOf(page.width / image.width, availableHeight / image.height)
    val width = image.width * scale
    val height = image.height * scale
    require(width >= 0.01f && height >= 0.01f) { "Immagine troppo sottile per questo foglio" }
    PageImage(
      asset = source.asset(image.mime),
      left = (center.x - width / 2).coerceIn(0.0, (page.width - width).toDouble()).toFloat(),
      top = (center.y - height / 2).coerceIn(0.0, (page.height - height).toDouble()).toFloat(),
      width = width,
      height = height,
    )
  }

  suspend fun pdfNote(source: File, title: String, folderId: String): NotebookDocument =
    pdfNote(source, title, folderId, known = null, checkpoint = {})

  /**
   * [known] is the digest the caller already computed while making [source] its own private copy, so a large PDF is
   * not hashed twice. [checkpoint] runs before opening and before every page, so revoked access stops the visit.
   */
  internal suspend fun pdfNote(
    source: File, title: String, folderId: String, known: Asset?, checkpoint: () -> Unit,
  ): NotebookDocument = withContext(Dispatchers.IO) {
    checkpoint()
    withPdf(source) { pdf ->
      checkpoint()
      val asset = known?.also { require(it.mime == PDF && it.bytes == source.length()) } ?: source.asset(PDF)
      val pages = List(pdf.count) { index ->
        currentCoroutineContext().ensureActive()
        checkpoint()
        val size = pdf.checkedSize(index)
        NotePage(width = size.width.toFloat(), height = size.height.toFloat(), pdf = PdfBackground(asset, index))
      }
      checkpoint()
      NotebookDocument(
        info = NoteInfo(title = title, folderId = folderId),
        pages = pages,
        paginated = true,
      ).also { it.validate() }
    }
  }

  // Incrementato sotto mediaLock anche se la richiesta viene annullata prima del ritorno sul thread grafico.
  @Volatile internal var photoDecodes = 0L
    private set

  suspend fun bitmap(noteId: String, asset: Asset, maxEdge: Int, pdfIndex: Int? = null): Bitmap =
    if (pdfIndex == null) photoBitmap(noteId, asset, maxEdge, onLocked = {})
    else withContext(Dispatchers.IO) { pdfPages().use { it.render(noteId, asset, pdfIndex, maxEdge) {} } }

  internal suspend fun photoBitmap(
    noteId: String, asset: Asset, maxEdge: Int, onLocked: () -> Unit,
    decode: (File, String, Int) -> Bitmap = NotebookImages::bitmap,
  ): Bitmap {
    var result: Bitmap? = null
    try {
      return withContext(Dispatchers.IO) {
        require(maxEdge > 0) { "Dimensione di resa non valida" }
        require(asset.mime.startsWith("image/") && asset.bytes in 1..NotebookImages.MAX_BYTES) { "Immagine non valida" }
        mediaLock.withLock {
          onLocked()
          val temp = File(app.cacheDir, "quaderno-media.tmp")
          Files.deleteIfExists(temp.toPath())
          try {
            copyVerified(noteId, asset, temp)
            decode(temp, asset.mime, minOf(maxEdge, MAX_EDGE)).also {
              result = it
              photoDecodes++
            }
          } finally {
            Files.deleteIfExists(temp.toPath())
          }
        }
      }
    } catch (failure: Throwable) {
      // withContext può scartare il risultato fra il completamento su IO e la ripresa sul main.
      result?.recycle()
      throw failure
    }
  }

  internal fun pdfPages(): PdfPages = object : PdfPages {
    private var current: PdfCopy? = null
    private var closed = false

    override suspend fun render(
      noteId: String, asset: Asset, index: Int, maxEdge: Int, onRead: (Long) -> Unit,
    ): Bitmap {
      var result: Bitmap? = null
      try {
        require(maxEdge > 0) { "Dimensione di resa non valida" }
        return read(noteId, asset, index, onRead) { pdf ->
          val target = pdf.checkedSize(index).fit(minOf(maxEdge, MAX_EDGE))
          pdf.whileRead(index, target) { rendered ->
            currentCoroutineContext().ensureActive()
            checkNotNull(rendered.copy(Bitmap.Config.ARGB_8888, true)) {
              "Impossibile copiare la pagina PDF"
            }.also { result = it }
          }
        }
      } catch (failure: Throwable) {
        result?.recycle()
        if (maxEdge <= 0) withContext(NonCancellable + Dispatchers.IO) { closeAfterFailure(failure) }
        throw failure
      }
    }

    override suspend fun <T> read(
      noteId: String, asset: Asset, index: Int, onRead: (Long) -> Unit, block: suspend (NotebookPdf) -> T,
    ): T = withContext(Dispatchers.IO) {
      var enteredBlock = false
      try {
        check(!closed) { "Sessione PDF chiusa" }
        require(asset.mime == PDF && asset.bytes in 1..MAX_PDF_BYTES && index in 0 until NotebookDocument.MAX_PAGES) {
          "Pagina PDF non valida"
        }
        val previous = current
        if (previous?.noteId != noteId || previous.asset != asset) {
          release()
          if (paid != noteId to asset) onRead(asset.bytes)
          paid = null
        }
        mediaLock.withLock {
          currentCoroutineContext().ensureActive()
          val pdf = current?.document ?: openCopy(noteId, asset)
          require(index in 0 until pdf.count)
          enteredBlock = true
          block(pdf)
        }
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        // N2b (H1) / Lotto BH: la chiusura su fallimento/cancellazione resta su `Dispatchers.IO`, mai sul main thread;
        // una cancellazione pulita prima di entrare nella chiamata IPC con documento sano non richiude la sessione.
        if (enteredBlock || current?.document == null) closeAfterFailure(cancelled)
        throw cancelled
      } catch (failure: Throwable) {
        closeAfterFailure(failure)
        throw failure
      }
    }

    /** A PDF which has been charged and is opened again, because its reader has stopped on the words. */
    private var paid: Pair<String, Asset>? = null
    private val silent = HashMap<Pair<String, Asset>, Int>()

    override suspend fun words(noteId: String, asset: Asset, index: Int, onRead: (Long) -> Unit): FluidPageTextLayout? {
      val source = noteId to asset
      if ((silent[source] ?: 0) >= MAX_SILENT) return null
      var asked = false
      return try {
        read(noteId, asset, index, onRead) { pdf ->
          // Whoever made it did not want its words to be copied: they stay in the picture.
          if (pdf.encrypted) null else { asked = true; (pdf as? FluidPageText)?.pageText(index) }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (failure: Exception) {
        // The PDF itself cannot be read, and its picture could not either.
        if (!asked) throw failure
        silent[source] = (silent[source] ?: 0) + 1
        paid = source
        null
      }
    }

    private fun closeAfterFailure(failure: Throwable) {
      try {
        release()
      } catch (closing: Throwable) {
        failure.addSuppressed(closing)
      }
    }

    private suspend fun openCopy(noteId: String, asset: Asset): NotebookPdf {
      val copy = PdfCopy(noteId, asset, File.createTempFile("qn-pages-", ".pdf", app.cacheDir))
      current = copy
      openCopies.add(copy.file)
      copyVerified(noteId, asset, copy.file)
      val pdf = openDocument(copy.file)
      copy.document = pdf
      // FluidPdfDocument now owns its own descriptor. A killed process leaves no named original behind.
      if (pdf.ownsDescriptor) Files.deleteIfExists(copy.file.toPath())
      pdf.checkDocument()
      return pdf
    }

    private fun release() {
      val copy = current ?: return
      current = null
      try {
        copy.document?.close()
      } finally {
        try { Files.deleteIfExists(copy.file.toPath()) } finally { openCopies.remove(copy.file) }
      }
    }

    override fun close() {
      closed = true
      release()
    }
  }

  private class PdfCopy(val noteId: String, val asset: Asset, val file: File) {
    var document: NotebookPdf? = null
  }

  @WorkerThread
  override fun writePng(image: PageImage, source: File, output: OutputStream) {
    check(Looper.myLooper() != Looper.getMainLooper()) { "Esportare il quaderno fuori dal thread principale" }
    NotebookImages.writePng(image, source, output)
  }

  internal suspend fun croppedBitmap(noteId: String, image: PageImage, fullResolution: Boolean = false): Bitmap =
    withContext(Dispatchers.IO) {
    require(image.asset.bytes in 1..NotebookImages.MAX_BYTES)
    mediaLock.withLock {
      val temp = File.createTempFile("qn-crop-", ".image", app.cacheDir)
      try {
        copyVerified(noteId, image.asset, temp)
        val crop = NotebookImages.cleanCrop(image, temp)
        if (fullResolution) return@withLock crop
        val size = IntSize(crop.width, crop.height).fit(minOf(MAX_EDGE, maxOf(crop.width, crop.height)))
        if (size.width == crop.width && size.height == crop.height) crop else {
          try {
            crop.scale(size.width, size.height, true)
          } finally {
            crop.recycle()
          }
        }
      } finally {
        temp.delete()
      }
    }
  }

  internal suspend fun writeBackgrounds(source: File, indices: List<Int>, writer: RasterPdf) =
    withContext(Dispatchers.IO) {
      require(indices.size in 1..RasterPdf.MAX_PAGES && indices.distinct().size == indices.size)
      val task = currentCoroutineContext()
      mediaLock.withLock {
        withPdf(source) { pdf ->
          for (index in indices) {
            task.ensureActive()
            val size = pdf.checkedSize(index)
            val target = size.fit(MAX_EDGE)
            pdf.whileRead(index, target) { bitmap ->
              require(bitmap.width * bitmap.height >= minOf(384_000, target.width * target.height)) {
                "Resa del fondale insufficiente"
              }
              writer.page(size.width, size.height, bitmap.width, bitmap.height) { row, pixels ->
                if (row % 64 == 0) task.ensureActive()
                bitmap.getPixels(pixels, 0, pixels.size, 0, row, pixels.size, 1)
              }
            }
          }
        }
      }
    }

  /**
   * A page of the PDF, only for as long as [use] looks at it. Without saying when it is over, the engine counts its memory
   * until the collector passes: after a few pages the next ones come smaller and smaller, and a long handout is not printed.
   */
  @SuppressLint("RestrictedApi")
  private suspend fun <T> NotebookPdf.whileRead(index: Int, target: IntSize, use: suspend (Bitmap) -> T): T =
    FluidPageRead().use { reader ->
      withContext(reader) {
        val rendered = render(index, target).asAndroidBitmap()
        rendered.checkSize(target)
        use(rendered)
      }
    }

  private fun Bitmap.checkSize(target: IntSize) {
    // Fluid may reduce the requested resolution to fit its current memory budget.
    require(width in 1..target.width && height in 1..target.height) { "Resa PDF fuori misura" }
    val error = kotlin.math.abs(width.toLong() * target.height - height.toLong() * target.width)
    require(error <= target.width + target.height) { "Proporzioni della resa PDF non valide" }
  }

  private suspend fun <T> withPdf(source: File, block: suspend (NotebookPdf) -> T): T =
    openDocument(source).use { pdf ->
      pdf.checkDocument()
      block(pdf)
    }

  private suspend fun openDocument(source: File): NotebookPdf {
    require(source.isFile && source.length() in 5..MAX_PDF_BYTES) { "Dimensioni del PDF non valide" }
    val signature = ByteArray(5)
    DataInputStream(source.inputStream()).use { it.readFully(signature) }
    require(signature.contentEquals("%PDF-".toByteArray())) { "Il file non è un PDF" }
    return try {
      openPdf(app, source)
    } catch (failure: FluidViewerException) {
      // On R36 an unsupported bind without a codec cause precedes any document read.
      if (failure.failure != FluidViewerFailure.Unsupported || failure.cause != null || failure.notice != null) {
        throw failure
      }
      currentCoroutineContext().ensureActive()
      openPdf(app, source)
    }
  }

  private fun NotebookPdf.checkDocument() {
    if (locked) throw LockedPdf()
    require(count in 1..NotebookDocument.MAX_PAGES) { "Numero di pagine PDF non valido" }
  }

  private suspend fun NotebookPdf.checkedSize(index: Int): IntSize {
    require(index in 0 until count) { "Indice PDF fuori intervallo" }
    val size = this.size(index)
    require(size.width in 1..100_000 && size.height in 1..10_000_000) { "Misure della pagina PDF non valide" }
    return size
  }

  private fun File.asset(mime: String) = Asset(NotebookArchive.sha256(this), length(), mime)

  private companion object {
    const val PDF = "application/pdf"
    const val MAX_PDF_BYTES = 512L * 1024 * 1024
    const val MAX_EDGE = 2048
    const val MAX_SILENT = 2
    val mediaLock = Mutex()
    val openCopies: MutableSet<File> = ConcurrentHashMap.newKeySet()
    val sweptAbandoned = AtomicBoolean(false)
    val OWNED_MEDIA_TEMP = Regex("qn-(pages-[0-9]+[.]pdf|crop-[0-9]+[.]image)")
    // M8 · Temporanei di stampa, export SAF e import interrotti da crash o OOM (puliti solo all'avvio processo).
    val OWNED_STARTUP_TEMP = Regex(
      "qn-(print-(part-)?[0-9]+[.]pdf|pdf-import-[0-9]+[.]tmp|image-[0-9]+[.]tmp)|quaderno-[0-9]+[.](pn|pdf|docx|md)",
    )
    val OWNED_TEMP_DIR = Regex("quaderno-import-[0-9]+")
  }
}

internal fun IntSize.fit(edge: Int): IntSize {
  val factor = edge.toDouble() / maxOf(width, height)
  return IntSize((width * factor).roundToInt().coerceAtLeast(1), (height * factor).roundToInt().coerceAtLeast(1))
}

/** Use serially for one delivery. The caller owns each returned bitmap. */
internal interface PdfPages : Closeable {
  /** Charges [onRead] before copying a new note/asset pair, once even if the isolated service needs a second start. */
  suspend fun render(noteId: String, asset: Asset, index: Int, maxEdge: Int, onRead: (Long) -> Unit): Bitmap
  /** One verified attachment. Do not retain the document outside the block. */
  suspend fun <T> read(
    noteId: String, asset: Asset, index: Int, onRead: (Long) -> Unit = {}, block: suspend (NotebookPdf) -> T,
  ): T
  /** The words of a page, or null when it has none or they cannot be read. The pictures come all the same, and after a few pages like that
   * nobody asks any more. */
  suspend fun words(noteId: String, asset: Asset, index: Int, onRead: (Long) -> Unit = {}): FluidPageTextLayout? = null
}

/** It opens only with its password: whoever has it can hand over a copy without one. */
internal class LockedPdf : IllegalArgumentException("PDF protetto da password")

internal interface NotebookPdf : FluidPageSource, Closeable {
  val locked: Boolean
  /** Also when it opens without a password: whoever made it has said what cannot be done with it. */
  val encrypted: Boolean get() = locked
  val ownsDescriptor: Boolean get() = false
}

private suspend fun openIsolatedPdf(context: Context, source: File): NotebookPdf {
  check(FluidPdfIsolation.enabled) { "Lettore PDF isolato non disponibile" }
  val document = FluidPdfDocument.open(context, source)
  return object : NotebookPdf, FluidPageSource by document, FluidPageText,
    FluidPageLinks by document, FluidPageOutline by document, Closeable by document {
    override val locked get() = document.locked
    override val encrypted get() = document.encrypted
    override val ownsDescriptor = true
    override suspend fun pageText(index: Int) = document.pageText(index).printedWords { document.size(index) }
  }
}
