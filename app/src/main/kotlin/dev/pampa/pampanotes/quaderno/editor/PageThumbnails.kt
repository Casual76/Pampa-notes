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
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.PrintText
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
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
 * Disegna una pagina come la sessione la tiene in memoria: carta, sfondo PDF, foto, inchiostro, testo e nastri coperti,
 * con lo stesso renderer della carta e dell'inchiostro del foglio. In chiaro, come la stampa.
 */
internal suspend fun renderPageThumbnail(
  context: Context,
  noteId: String,
  page: NotePage,
  missingMedia: Set<String>,
  media: NotebookMedia,
  edge: Int,
): Bitmap = withContext(Dispatchers.Default) {
  val task = currentCoroutineContext()
  val scale = edge / page.width
  val height = (page.height * scale).roundToInt().coerceIn(1, edge * 4)
  val bitmaps = mutableMapOf<Pair<String, Int?>, Bitmap>()
  suspend fun load(asset: Asset, index: Int?) {
    task.ensureActive()
    val key = asset.sha256 to index
    if (key in bitmaps || asset.sha256 in missingMedia) return
    try {
      bitmaps[key] = media.bitmap(noteId, asset, edge * 2, index)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // Un allegato che non si legge resta il riquadro grigio di sempre.
    }
  }
  try {
    page.pdf?.let { load(it.asset, it.index) }
    for (image in page.images.take(MAX_IMAGES)) load(image.asset, null)
    task.ensureActive()
    val result = createBitmap(edge, height, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(result)
      canvas.drawColor(Color.WHITE)
      val matrix = Matrix().apply { setScale(scale, scale) }
      PaperRenderer().draw(canvas, page, matrix, false, { asset, index -> bitmaps[asset.sha256 to index] }, missingMedia)
      val ink = NotebookInkRenderer()
      ink.drawLayer(canvas, page.strokes, matrix, false, InkLayer.BEHIND_TEXT)
      if (page.text.value.isNotBlank() && page.width > 128f) {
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

private const val MAX_IMAGES = 9
