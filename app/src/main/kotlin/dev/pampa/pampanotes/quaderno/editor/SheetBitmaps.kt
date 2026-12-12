package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Bitmap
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
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.input.SheetTransform
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import kotlin.math.hypot
import kotlin.math.sqrt
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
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
  private val cache = object : LruCache<BitmapKey, Bitmap>(
    minOf(40L shl 20, Runtime.getRuntime().maxMemory() / 6).toInt(),
  ) {
    override fun sizeOf(key: BitmapKey, value: Bitmap) = value.allocationByteCount
  }
  private val active = mutableMapOf<BitmapKey, Job>()
  private val failed = mutableSetOf<BitmapKey>()
  private var previousTransform: SheetTransform? = null
  private var previousImages: List<PageImage>? = null
  private var maxEdge = 0
  var onFailure: () -> Unit = {}

  fun get(sheet: NotebookSheet, asset: Asset, index: Int?, allowLoad: Boolean): Bitmap? {
    val view = sheet.transform ?: return null
    val page = sheet.page
    if (previousTransform !== view || previousImages !== page.images) {
      val visible = page.images.count { image ->
        val radius = hypot(image.width, image.height) * view.scale / 2
        val centerX = view.origin.x + (image.left + image.width / 2) * view.scale
        val centerY = view.origin.y + (image.top + image.height / 2) * view.scale
        centerX + radius >= 0 && centerX - radius <= view.viewport.widthPx &&
          centerY + radius >= 0 && centerY - radius <= view.viewport.heightPx
      } + if (page.pdf != null) 1 else 0
      maxEdge = visibleEdge(visible, cache.maxSize())
      previousImages = page.images
      previousTransform = view
    }
    val key = BitmapKey(asset, index, minOf(maxEdge, if (index == null) 1280 else 2048))
    cache.get(key)?.let { return it }
    if (!allowLoad || key in active || key in failed) return null
    val job = scope.launch(start = CoroutineStart.LAZY) {
      try {
        val image = media.bitmap(id, asset, key.edge, index)
        cache.put(key, image)
        sheet.invalidate()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        failed.add(key)
        onFailure()
      } finally {
        active.remove(key)
      }
    }
    active[key] = job
    job.start()
    return null
  }

  fun retry() = failed.clear()

  fun dispose() {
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
internal fun NoteThumbnail(info: NoteInfo, store: NotebookStore, media: NotebookMedia) {
  val context = LocalContext.current
  val title = info.title.ifBlank { stringResource(R.string.note_untitled) }
  val thumbnail by produceState<Bitmap?>(null, info) {
    value = try {
      previewSlots.withPermit {
        withContext(Dispatchers.IO) {
          val note = store.load(info.id)
          check(note.info.trashedAt == null)
          val page = note.pages.first().previewText()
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
          page.pdf?.let { pdf ->
            bitmaps[BitmapKey(pdf.asset, pdf.index)] = media.bitmap(info.id, pdf.asset, size * 2, pdf.index)
          }
          for (image in page.images.asSequence()
            .filter { it.top + it.height >= contentTop && it.top < contentTop + page.width }.take(8)) {
            val key = BitmapKey(image.asset, null)
            if (key !in bitmaps) bitmaps[key] = media.bitmap(info.id, image.asset, size)
          }
          val matrix = Matrix().apply { setScale(scale, scale); postTranslate(0f, -contentTop * scale) }
          val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
          val canvas = Canvas(result)
          canvas.drawColor(Color.WHITE)
          PaperRenderer().draw(canvas, page, matrix, false) { asset, index -> bitmaps[BitmapKey(asset, index)] }
          NotebookInkRenderer().draw(canvas, page.strokes, matrix, false)
          if (typed != null) {
            canvas.concat(matrix)
            typed.draw(canvas)
          }
          bitmaps.values.forEach { it.recycle() }
          result
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
  }
  val ready = thumbnail
  if (ready != null) {
    Image(ready.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
  } else {
    FluidIcon(FluidIcons.Description, title, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
