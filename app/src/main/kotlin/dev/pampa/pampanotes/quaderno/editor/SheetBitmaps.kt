package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import kotlinx.coroutines.flow.first
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import kotlin.math.hypot
import kotlin.math.sqrt
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.quaderno.output.PrintText
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private data class BitmapKey(val asset: Asset, val index: Int?, val edge: Int = 0)

internal class SheetBitmaps(
  private val id: String,
  private val media: NotebookMedia,
  private val scope: CoroutineScope,
) {
  val pdf = NotebookPdfReader(id, media)
  private val cache = object : LruCache<BitmapKey, Bitmap>(
    minOf(40L shl 20, Runtime.getRuntime().maxMemory() / 6).toInt(),
  ) {
    override fun sizeOf(key: BitmapKey, value: Bitmap) = value.allocationByteCount
  }
  private val active = mutableMapOf<BitmapKey, Job>()
  private val failed = mutableSetOf<BitmapKey>()
  private var previousTransform: SheetTransform? = null
  private var previousImages: List<PageImage>? = null
  private var currentPdf: PdfBackground? = null
  private var missingMedia: Set<String> = emptySet()
  private var paused = false
  private var maxEdge = 0
  var onFailure: () -> Unit = {}

  @JvmOverloads
  fun bind(page: NotePage, missingMedia: Set<String> = emptySet()) {
    val old = currentPdf
    val current = page.pdf?.takeUnless { it.asset.sha256 in missingMedia }
    val changed = this.missingMedia != missingMedia
    if (old == current && !changed) return
    this.missingMedia = missingMedia
    currentPdf = current
    previousTransform = null
    // A job cancelled before its first dispatch never runs its finally block.
    active.keys.filterNot { it.canLoad() }.forEach { active.remove(it)?.cancel() }
    val releasePdf = old != null && current?.asset != old.asset
    if (releasePdf || changed && missingMedia.isNotEmpty()) {
      fun obsolete(key: BitmapKey) = key.asset.sha256 in missingMedia || releasePdf && key.index != null
      cache.snapshot().keys.filter(::obsolete).forEach { cache.remove(it) }
      failed.removeAll(::obsolete)
    }
    if (releasePdf) scope.launch { pdf.release() }
  }

  fun pause() {
    paused = true
    pdf.pause()
    val pending = active.values.toList()
    active.clear()
    pending.forEach { it.cancel() }
    scope.launch { pdf.release() }
  }

  fun resume() {
    paused = false
    pdf.resume()
  }

  private fun BitmapKey.isCurrentPdf() = currentPdf?.let { it.asset == asset && it.index == index } == true

  private fun BitmapKey.canLoad() = asset.sha256 !in missingMedia && (index == null || isCurrentPdf())

  fun get(sheet: NotebookSheet, asset: Asset, index: Int?, allowLoad: Boolean): Bitmap? {
    if (paused || asset.sha256 in missingMedia) return null
    val view = sheet.transform ?: return null
    val page = sheet.page
    if (previousTransform !== view || previousImages !== page.images) {
      val visible = page.images.count { image ->
        if (image.asset.sha256 in missingMedia) return@count false
        val radius = hypot(image.width, image.height) * view.scale / 2
        val centerX = view.origin.x + (image.left + image.width / 2) * view.scale
        val centerY = view.origin.y + (image.top + image.height / 2) * view.scale
        centerX + radius >= 0 && centerX - radius <= view.viewport.widthPx &&
          centerY + radius >= 0 && centerY - radius <= view.viewport.heightPx
      } + if (currentPdf != null) 1 else 0
      maxEdge = visibleEdge(visible, cache.maxSize())
      previousImages = page.images
      previousTransform = view
    }
    val key = BitmapKey(asset, index, minOf(maxEdge, if (index == null) 1280 else 2048))
    if (index != null && !key.isCurrentPdf()) return null
    cache.get(key)?.let { return it }
    if (!allowLoad || key in active || key in failed) return null
    val job = scope.launch(start = CoroutineStart.LAZY) {
      try {
        val image = if (index == null) media.bitmap(id, asset, key.edge)
        else pdf.bitmap(PdfBackground(asset, index), key.edge)
        if (!isActive || paused || !key.canLoad()) {
          image.recycle()
          return@launch
        }
        cache.put(key, image)
        sheet.invalidate()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        if (!isActive || paused || !key.canLoad()) return@launch
        failed.add(key)
        onFailure()
      } finally {
        if (active[key] === coroutineContext[Job]) active.remove(key)
        if (!paused && index != null && key.isCurrentPdf() && !isActive) sheet.invalidate()
      }
    }
    active[key] = job
    job.start()
    return null
  }

  fun retry() = failed.clear()

  fun dispose() {
    paused = true
    pdf.pause()
    active.values.toList().forEach { it.cancel() }
    previousImages = null
    cache.evictAll()
  }
}

internal fun visibleEdge(count: Int, bytes: Int): Int =
  Integer.highestOneBit(sqrt(bytes.toDouble() / (5.0 * count.coerceAtLeast(1))).toInt().coerceAtLeast(1))

internal fun NotePage.previewText(): NotePage {
  val value = text.value
  val start = if (pdf == null && images.isEmpty() && strokes.isEmpty() && text.paragraphs.isEmpty()) {
    value.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
  } else 0
  var end = minOf(value.length, start + 4096)
  if (value.getOrNull(end)?.isLowSurrogate() == true) end--
  return copy(text = text.slice(start, end))
}

private val previewSlots = Semaphore(1)


@Composable
internal fun NoteThumbnail(info: NoteInfo, revision: Long, store: NotebookStore, media: NotebookMedia) {
  val context = LocalContext.current
  val title = info.title.ifBlank { stringResource(R.string.note_untitled) }
  val thumbnail by key(info, revision) {
    produceState<Bitmap?>(null) {
      try {
        renderThumbnail(context, info, revision, store, media, allowed = {
          info.folderId == NoteInfo.ROOT || context.libraryPreferences.data.first().classified(info.folderId)
        }) { value = it }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        value = null
      }
    }
  }
  val ready = thumbnail
  if (ready != null) {
    Image(ready.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
  } else {
    FluidIcon(FluidIcons.Description, title, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Publication runs under the final revision check. The callback must only assign the new bitmap. */
internal suspend fun renderThumbnail(
  context: Context, info: NoteInfo, revision: Long, store: NotebookStore, media: NotebookMedia,
  allowed: suspend () -> Boolean,
  maxReadBytes: Long = 64L shl 20,
  publish: (Bitmap) -> Unit,
) = previewSlots.withPermit {
  withContext(Dispatchers.IO) {
    val task = currentCoroutineContext()
    if (info.trashedAt != null || !allowed()) throw SecurityException()
    val expected = mapOf(info.id to revision)
    if (store.revisions(expected.keys.toList()) != expected) throw StaleRevision()
    val preview = store.previewWithMedia(info) { task.ensureActive() }
    val page = preview.page.previewText()
    val size = 384
    val scale = size / page.width
    val typed = if (page.text.value.isNotBlank() && page.width > 128f) PrintText(context, page) else null
    val contentTop = if (page.pdf != null) 0f else {
      val firstMark = page.strokes.minOfOrNull { it.points.y(0) } ?: Float.MAX_VALUE
      val firstImage = page.images.minOfOrNull { it.top } ?: Float.MAX_VALUE
      val firstWord = page.text.value.lineSequence().indexOfFirst { it.isNotBlank() }
      val firstLine = typed?.lines?.getOrNull(firstWord)?.top ?: Float.MAX_VALUE
      val top = minOf(firstMark, firstImage, firstLine)
      if (top == Float.MAX_VALUE) 0f else (top - page.width / 16).coerceAtLeast(0f)
    }
    val bitmaps = mutableMapOf<BitmapKey, Bitmap>()
    var remaining = maxReadBytes
    suspend fun load(key: BitmapKey, edge: Int) {
      task.ensureActive()
      if (key in bitmaps || key.asset.sha256 in preview.missingMedia) return
      require(key.asset.bytes in 1..remaining)
      remaining -= key.asset.bytes
      bitmaps[key] = media.bitmap(info.id, key.asset, edge, key.index)
    }
    var result: Bitmap? = null
    try {
      page.pdf?.let { pdf -> load(BitmapKey(pdf.asset, pdf.index), size * 2) }
      for (image in page.images) {
        if (image.asset.sha256 in preview.missingMedia) continue
        val radius = hypot(image.width, image.height) / 2
        val x = image.left + image.width / 2
        val y = image.top + image.height / 2
        if (x + radius < 0 || x - radius > page.width || y + radius < contentTop || y - radius > contentTop + page.width) continue
        val key = BitmapKey(image.asset, null)
        if (key !in bitmaps) require(bitmaps.size < 9)
        load(key, size)
      }
      task.ensureActive()
      val matrix = Matrix().apply { setScale(scale, scale); postTranslate(0f, -contentTop * scale) }
      val rendered = createBitmap(size, size, Bitmap.Config.ARGB_8888)
      result = rendered
      val canvas = Canvas(rendered)
      canvas.drawColor(Color.WHITE)
      canvas.clipRect(0f, -contentTop * scale, size.toFloat(), (page.height - contentTop) * scale)
      PaperRenderer().draw(canvas, page, matrix, false,
        { asset, index -> bitmaps[BitmapKey(asset, index)] }, preview.missingMedia)
      val ink = NotebookInkRenderer()
      ink.drawLayer(canvas, page.strokes, matrix, false, InkLayer.BEHIND_TEXT)
      if (typed != null) {
        val saved = canvas.save()
        canvas.concat(matrix)
        typed.draw(canvas)
        canvas.restoreToCount(saved)
      }
      ink.foreground(canvas, matrix, false)
      if (!allowed()) throw SecurityException()
      store.deliver(expected) {
        task.ensureActive()
        publish(rendered)
        result = null
      }
    } finally {
      bitmaps.values.forEach { it.recycle() }
      result?.recycle()
    }
  }
}
