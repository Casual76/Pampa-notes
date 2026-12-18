package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withMatrix
import androidx.core.graphics.withRotation
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException

/**
 * Una sola resa su IO tra appunti e condivisione. Il ritaglio pulito precede scala e rotazione, anche per più
 * occorrenze della stessa foto. Una sola foto decodificata alla volta, nessun accesso alla LRU del foglio.
 */
internal object SelectionPicture {
  private const val EDGE = 2048f
  private const val MARGIN = 8f

  @Synchronized fun render(
    page: NotePage, content: InkClip.Content, valid: () -> Boolean, original: (Asset) -> File,
  ): Bitmap? {
    if (!valid() || content.width <= 0f || content.height <= 0f) return null
    var output: Bitmap? = null
    try {
      val scale = minOf(2f, EDGE / (maxOf(content.width, content.height) + 2 * MARGIN))
      val width = ((content.width + 2 * MARGIN) * scale).roundToInt().coerceAtLeast(1)
      val height = ((content.height + 2 * MARGIN) * scale).roundToInt().coerceAtLeast(1)
      val bitmap = createBitmap(width, height)
      output = bitmap
      val canvas = Canvas(bitmap)
      canvas.drawColor(Color.WHITE)
      val matrix = Matrix().apply {
        setTranslate(MARGIN - content.left, MARGIN - content.top)
        postScale(scale, scale)
      }
      val pageClip = RectF(0f, 0f, page.width, page.height)
      matrix.mapRect(pageClip)
      if (!canvas.clipRect(pageClip)) return null
      canvas.withMatrix(matrix) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        var budget = InkClipboard.MAX_TOTAL_BYTES
        for (image in content.images) {
          val asset = image.asset
          if (!valid() || asset.bytes !in 1..minOf(NotebookImages.MAX_BYTES, budget)) return null
          budget -= asset.bytes
          val file = original(asset)
          if (!valid()) return null
          val crop = NotebookImages.cleanCrop(image, file)
          try {
            val bounds = RectF(image.left, image.top, image.left + image.width, image.top + image.height)
            canvas.withRotation(image.rotation, bounds.centerX(), bounds.centerY()) {
              if (bounds.isEmpty) return null
              drawBitmap(crop, null, bounds, paint)
            }
          } finally { crop.recycle() }
        }
      }
      if (!valid()) return null
      NotebookInkRenderer().draw(canvas, content.strokes, matrix, dark = false)
      if (!valid()) return null
      output = null
      return bitmap
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return null
    } catch (_: OutOfMemoryError) {
      return null
    } finally { output?.recycle() }
  }
}
