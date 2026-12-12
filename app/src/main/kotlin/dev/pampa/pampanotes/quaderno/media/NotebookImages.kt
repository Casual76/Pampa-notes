package dev.pampa.pampanotes.quaderno.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import androidx.exifinterface.media.ExifInterface
import androidx.core.graphics.createBitmap
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.unit.IntSize
import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal fun Rect.setCrop(crop: Crop, width: Int, height: Int) {
  fun edge(value: Float, size: Int, low: Boolean): Int {
    val position = value.toDouble() * size
    val nearest = position.roundToInt()
    if (nearest.toFloat() / size == value) return nearest
    return if (low) ceil(position).toInt() else floor(position).toInt()
  }
  set(edge(crop.left, width, true), edge(crop.top, height, true),
    edge(crop.right, width, false), edge(crop.bottom, height, false))
}

internal object NotebookImages {
  const val MAX_BYTES = 96L * 1024 * 1024
  private const val MAX_SIDE = 32_768
  private const val MAX_PIXELS = 64_000_000L
  private const val MAX_EXPORT_PIXELS = 16_000_000L
  private val formats = setOf("image/jpeg", "image/png", "image/webp", "image/heif", "image/avif")
  private val srgb = ColorSpace.get(ColorSpace.Named.SRGB)

  data class Header(val mime: String, val width: Int, val height: Int) {
    fun target(expected: String?, edge: Int?): IntSize {
      require(mime in formats && (expected == null || mime == expected)) { "Formato immagine non valido" }
      val pixels = width.toLong() * height
      require(width in 1..MAX_SIDE && height in 1..MAX_SIDE && pixels <= MAX_PIXELS) { "Immagine fuori misura" }
      if (edge == null) {
        require(pixels <= minOf(MAX_EXPORT_PIXELS, Runtime.getRuntime().maxMemory() / 16)) {
          "Immagine troppo grande per esportare il ritaglio originale"
        }
      }
      val size = IntSize(width, height)
      return if (edge == null || maxOf(width, height) <= edge) size else size.fit(edge)
    }
  }

  private data class Decoded(val header: Header, val bitmap: Bitmap)

  fun inspect(source: File): Header {
    val decoded = decode(source, expected = null, edge = 64)
    decoded.bitmap.recycle()
    return decoded.header
  }

  fun bitmap(source: File, mime: String, edge: Int): Bitmap = decode(source, mime, edge).bitmap

  fun writePng(image: PageImage, source: File, output: OutputStream) {
    val clean = cleanCrop(image, source)
    try {
      if (!clean.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Scrittura del PNG non riuscita")
    } finally {
      clean.recycle()
    }
  }

  fun cleanCrop(image: PageImage, source: File): Bitmap {
    require(source.length() == image.asset.bytes) { "Dimensioni dell'originale diverse da quelle attese" }
    val original = decode(source, image.asset.mime, edge = null).bitmap
    try {
      val area = image.crop.inside(original.width, original.height)
      val clean = createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
      try {
        val row = IntArray(area.width())
        for (y in 0 until area.height()) {
          original.getPixels(row, 0, row.size, area.left, area.top + y, row.size, 1)
          for (x in row.indices) if (row[x] ushr 24 == 0) row[x] = 0
          clean.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        return clean
      } catch (failure: Throwable) {
        clean.recycle()
        throw failure
      }
    } finally {
      original.recycle()
    }
  }

  private fun Crop.inside(width: Int, height: Int): Rect {
    require(left >= 0f && right <= 1f && left < right && top >= 0f && bottom <= 1f && top < bottom) {
      "Ritaglio non valido"
    }
    val area = Rect()
    area.setCrop(this, width, height)
    require(!area.isEmpty) { "Il ritaglio non contiene pixel interi" }
    return area
  }

  private fun decode(source: File, expected: String?, edge: Int?): Decoded {
    require(source.isFile && source.length() in 1..MAX_BYTES) { "Dimensioni del file immagine non valide" }
    val result = if (Build.VERSION.SDK_INT >= 28) decodeModern(source, expected, edge)
    else decodeLegacy(source, expected, edge)
    val size = result.header.target(expected, edge)
    if (result.bitmap.width != size.width || result.bitmap.height != size.height) {
      result.bitmap.recycle()
      throw IOException("Misure dell'immagine decodificata inattese")
    }
    return result
  }

  @RequiresApi(28)
  private fun decodeModern(source: File, expected: String?, edge: Int?): Decoded {
    lateinit var header: Header
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
      require(!info.isAnimated) { "Immagine animata non supportata" }
      header = Header(info.mimeType, info.size.width, info.size.height)
      val target = header.target(expected, edge)
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      decoder.setTargetColorSpace(srgb)
      decoder.setTargetSize(target.width, target.height)
    }
    return Decoded(header, bitmap)
  }

  private fun decodeLegacy(source: File, expected: String?, edge: Int?): Decoded {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    val mime = requireNotNull(bounds.outMimeType) { "Immagine illeggibile" }
    require(mime == "image/jpeg" || mime == "image/png") { "Formato immagine non disponibile su questo dispositivo" }
    val orientation = if (mime == "image/jpeg") {
      ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } else ExifInterface.ORIENTATION_NORMAL
    val swap = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
    val header = if (swap) Header(mime, bounds.outHeight, bounds.outWidth)
    else Header(mime, bounds.outWidth, bounds.outHeight)
    val target = header.target(expected, edge)
    require(orientation in ExifInterface.ORIENTATION_UNDEFINED..ExifInterface.ORIENTATION_ROTATE_270) {
      "Orientamento della foto non valido"
    }
    val options = BitmapFactory.Options().apply {
      inPreferredConfig = Bitmap.Config.ARGB_8888
      inPreferredColorSpace = srgb
      val longSide = maxOf(header.width, header.height)
      inSampleSize = Integer.highestOneBit(longSide / maxOf(target.width, target.height))
    }
    val raw = requireNotNull(BitmapFactory.decodeFile(source.path, options)) { "Immagine illeggibile" }
    if (edge == null && (raw.width != bounds.outWidth || raw.height != bounds.outHeight)) {
      raw.recycle()
      throw IOException("Misure dell'originale inattese")
    }
    val transform = Matrix().apply {
      when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
          setRotate(90f)
          postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
          setRotate(90f)
          postScale(1f, -1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
      }
      postScale(
        target.width.toFloat() / (if (swap) raw.height else raw.width),
        target.height.toFloat() / (if (swap) raw.width else raw.height),
      )
    }
    val result = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, transform, edge != null)
    if (result !== raw) raw.recycle()
    return Decoded(header, result)
  }
}
