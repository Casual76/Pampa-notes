package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withMatrix
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.paperTint
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.PrintText
import dev.pampa.pampanotes.quaderno.media.PdfPages
import java.io.Closeable
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * N2a · Le miniature della griglia delle pagine. Si disegnano fuori dal thread della UI, al più [PARALLEL] insieme, e
 * stanno in una cache limitata in byte: con un PDF di 60 pagine la memoria resta quella di poche schermate. Una
 * miniatura vale finché la pagina è la stessa istanza (la sessione ne crea una nuova a ogni modifica); il riquadro che
 * esce dallo schermo annulla il suo disegno, perché il disegno vive nella sua composizione.
 */
internal class PageThumbnails(
  private val maxBytes: Int = DEFAULT_BYTES,
  private val render: suspend (NotePage, Int) -> Bitmap,
) {
  private class Entry(val page: NotePage, val bitmap: Bitmap)

  private val cache = object : LruCache<String, Entry>(maxBytes) {
    override fun sizeOf(key: String, value: Entry): Int = value.bitmap.allocationByteCount
  }
  private val slots = Semaphore(PARALLEL)

  /** Quanti byte tiene adesso la cache: mai più di [maxBytes]. */
  val bytes: Int get() = cache.size()

  fun cached(page: NotePage): Bitmap? = cache.get(page.id)?.takeIf { it.page === page }?.bitmap

  /** Chiuso il foglio: i riquadri ancora a schermo tengono la loro immagine, la cache si svuota. */
  fun clear() = cache.evictAll()

  suspend fun load(page: NotePage, edge: Int): Bitmap {
    cached(page)?.let { return it }
    return slots.withPermit {
      cached(page) ?: render(page, edge).also { cache.put(page.id, Entry(page, it)) }
    }
  }

  companion object {
    const val PARALLEL = 2
    /** Una trentina di miniature da 256 pixel: due schermate di un tablet. */
    const val DEFAULT_BYTES = 12 * 1024 * 1024
  }
}

/**
 * Recensione N2a · Da dove le miniature di una griglia leggono gli allegati. Un PDF si copia e si verifica **una volta**
 * per griglia (una sessione [PdfPages] per allegato, al più [MAX_PDFS] aperte), non una per miniatura: con sessanta
 * pagine erano sessanta copie del file intero, una dopo l'altra sotto il lucchetto comune dei media. Le sessioni si
 * chiudono con [release] quando il foglio si chiude e con [close] quando la griglia se ne va.
 */
internal class ThumbnailSources(
  private val noteId: String,
  private val media: NotebookMedia,
  private val openPages: () -> PdfPages = { media.pdfPages() },
) : Closeable {
  private val gate = Mutex()
  private val sessions = LinkedHashMap<Asset, PdfPages>()
  @Volatile private var paused = false
  @Volatile private var closed = false

  suspend fun pdf(asset: Asset, index: Int, edge: Int): Bitmap = gate.withLock {
    if (closed || paused) throw CancellationException("Griglia chiusa")
    val pages = sessions.remove(asset) ?: openPages()
    sessions[asset] = pages
    val evicted = mutableListOf<PdfPages>()
    while (sessions.size > MAX_PDFS) {
      sessions.remove(sessions.keys.first())?.let { evicted += it }
    }
    if (evicted.isNotEmpty()) {
      withContext(NonCancellable + Dispatchers.IO) {
        for (stale in evicted) runCatching { stale.close() }
      }
    }
    var rendered: Bitmap? = null
    try {
      try {
        // Un riquadro uscito dallo schermo finisce la sua pagina: interromperla butterebbe la copia del PDF.
        withContext(NonCancellable) { rendered = pages.render(noteId, asset, index, edge) {} }
      } finally {
        if (closed || paused) withContext(NonCancellable + Dispatchers.IO) { closeAll() }
      }
      // Lotto BH · `NonCancellable` non lo guarda: a chi non aspetta più non si consegna un'immagine da liberare.
      currentCoroutineContext().ensureActive()
      return requireNotNull(rendered)
    } catch (failure: Throwable) {
      rendered?.recycle()
      throw failure
    }
  }

  suspend fun image(asset: Asset, edge: Int): Bitmap = media.bitmap(noteId, asset, edge)

  /** Riapre la lettura quando il foglio torna visibile. */
  fun resume() {
    paused = false
  }

  /** Segna la sorgente come chiusa in modo sincrono senza bloccare il thread chiamante. */
  fun markClosed() {
    closed = true
  }

  /** Chiude le copie aperte; la prossima miniatura ne apre una nuova. */
  suspend fun release() = gate.withLock { closeAll() }

  /** Chiude le copie e impedisce che le miniature ancora in uscita durante l'animazione del foglio ne riaprano una. */
  suspend fun pause() {
    paused = true
    gate.withLock { if (paused || closed) closeAll() }
  }

  override fun close() {
    closed = true
    // Se una pagina è a metà, la chiude chi la sta leggendo.
    if (gate.tryLock()) try { closeAll() } finally { gate.unlock() }
  }

  /** Chiudere una copia temporanea che non si chiude non deve far cadere il foglio: la cache la ripulisce dopo. */
  private fun closeAll() {
    val open = sessions.values.toList()
    sessions.clear()
    for (pages in open) runCatching { pages.close() }
  }

  private companion object {
    const val MAX_PDFS = 2
  }
}

/**
 * Disegna una pagina come la sessione la tiene in memoria: carta, sfondo PDF, foto, inchiostro, testo e nastri coperti,
 * con lo stesso renderer della carta e dell'inchiostro del foglio. In chiaro, come la stampa.
 *
 * Recensione N2a · Tutte le foto, ognuna alla misura in cui si vede nella miniatura (il doppio, per la nitidezza) e
 * tutte insieme entro [IMAGE_BYTES]: se non bastano si rimpiccioliscono tutte, nessuna diventa il riquadro grigio di un
 * allegato mancante.
 */
internal suspend fun renderPageThumbnail(
  context: Context,
  page: NotePage,
  missingMedia: Set<String>,
  sources: ThumbnailSources,
  edge: Int,
): Bitmap = withContext(Dispatchers.Default) {
  val task = currentCoroutineContext()
  val scale = edge / page.width
  val height = (page.height * scale).roundToInt().coerceIn(1, edge * 4)
  val bitmaps = mutableMapOf<Pair<String, Int?>, Bitmap>()
  suspend fun load(asset: Asset, index: Int?, read: suspend () -> Bitmap) {
    task.ensureActive()
    val key = asset.sha256 to index
    if (key in bitmaps || asset.sha256 in missingMedia) return
    try {
      bitmaps[key] = read()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Un allegato che non si legge resta il riquadro grigio di sempre.
    }
  }
  try {
    page.pdf?.let { pdf -> load(pdf.asset, pdf.index) { sources.pdf(pdf.asset, pdf.index, edge * 2) } }
    val wanted = LinkedHashMap<Asset, Int>()
    for (image in page.images) {
      if (image.asset.sha256 in missingMedia) continue
      val shown = ceil(max(image.width, image.height) * scale * 2).toInt().coerceIn(MIN_IMAGE_EDGE, edge * 2)
      wanted[image.asset] = max(wanted[image.asset] ?: 0, shown)
    }
    val total = wanted.values.sumOf { it.toLong() * it * 4 }
    val shrink = if (total <= IMAGE_BYTES) 1.0 else sqrt(IMAGE_BYTES.toDouble() / total)
    for ((asset, want) in wanted) {
      val target = (want * shrink).toInt().coerceAtLeast(MIN_IMAGE_EDGE)
      load(asset, null) { sources.image(asset, target) }
    }
    task.ensureActive()
    val result = createBitmap(edge, height, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(result)
      canvas.drawColor(if (page.pdf == null && page.paperFollowsTheme) page.paperTint.lightArgb else Color.WHITE)
      val matrix = Matrix().apply { setScale(scale, scale) }
      PaperRenderer().draw(canvas, page, matrix, false, { asset, index -> bitmaps[asset.sha256 to index] }, missingMedia)
      val ink = NotebookInkRenderer()
      ink.drawLayer(canvas, page.strokes, matrix, false, InkLayer.BEHIND_TEXT)
      if ((page.text.value.isNotBlank() || page.text.tables.isNotEmpty()) && page.width > 128f) {
        canvas.withMatrix(matrix) { PrintText(context, page.previewText()).draw(this) }
      }
      ink.foreground(canvas, matrix, false)
      task.ensureActive()
      result
    } catch (failure: Throwable) {
      result.recycle()
      throw failure
    }
  } finally {
    bitmaps.values.forEach { it.recycle() }
  }
}

/** Tutte le foto di una miniatura insieme: una manciata di miniature intere. */
private const val IMAGE_BYTES = 8L * 1024 * 1024
private const val MIN_IMAGE_EDGE = 16
