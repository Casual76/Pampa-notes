package dev.pampa.pampanotes.quaderno.media

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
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
import java.util.WeakHashMap
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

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

  data class ExportPlan(val targetSize: IntSize, val cropRect: Rect, val scaled: Boolean)

  data class Header(val mime: String, val width: Int, val height: Int) {
    fun target(expected: String?, edge: Int?): IntSize {
      require(mime in formats && (expected == null || mime == expected)) { "Formato immagine non valido" }
      val pixels = width.toLong() * height
      require(width in 1..MAX_SIDE && height in 1..MAX_SIDE && pixels <= MAX_PIXELS) { "Immagine fuori misura" }
      val size = IntSize(width, height)
      if (edge == null) {
        require(pixels <= exportPixelBudget()) {
          "Immagine troppo grande per esportare il ritaglio originale"
        }
        return size
      }
      return if (maxOf(width, height) <= edge) size else size.fit(edge)
    }

    /**
     * H6 / HIGH-4 · Piano sicuro di esportazione per foto fino a 64 MP:
     * - Valida sempre il ritaglio sulle misure originali (mai perdita di pixel su ritagli stretti).
     * - Se il ritaglio stesso sta nel budget (<= 16 MP / heap/16), estrae la regione a risoluzione 1:1 nativa
     *   (zero sottocampionamento, zero bleed dai bordi esclusi).
     * - Se la foto intera (o un ritaglio molto grande) supera il budget, scala nel budget aggiungendo un margine
     *   interno di sicurezza sui soli lati ritagliati così il filtro di ricampionamento non tocca pixel fuori ritaglio.
     */
    fun exportPlan(expected: String, crop: Crop): ExportPlan {
      require(mime in formats && mime == expected) { "Formato immagine non valido" }
      val pixels = width.toLong() * height
      require(width in 1..MAX_SIDE && height in 1..MAX_SIDE && pixels <= MAX_PIXELS) { "Immagine fuori misura" }
      val originalArea = crop.inside(width, height)
      val budget = exportPixelBudget()
      val areaPixels = originalArea.width().toLong() * originalArea.height()
      if (areaPixels <= budget) {
        return ExportPlan(IntSize(width, height), originalArea, scaled = false)
      }
      // MEDIUM-1 · Scala rispetto ai pixel dell'intera immagine così `targetSize` resta sempre <= budget (mai 4× budget su ritagli medi)
      // e applica un margine interno di sicurezza sui soli lati ritagliati contro qualsiasi bleed del filtro di ricampionamento.
      val factor = sqrt(budget.toDouble() / pixels.toDouble())
      val scaledW = floor(width * factor).toInt().coerceIn(1, width)
      val scaledH = floor(height * factor).toInt().coerceIn(1, height)
      val inset = 3
      val left = if (crop.left <= 0f) 0 else (ceil(crop.left.toDouble() * scaledW).toInt() + inset)
      val top = if (crop.top <= 0f) 0 else (ceil(crop.top.toDouble() * scaledH).toInt() + inset)
      val right = if (crop.right >= 1f) scaledW else (floor(crop.right.toDouble() * scaledW).toInt() - inset)
      val bottom = if (crop.bottom >= 1f) scaledH else (floor(crop.bottom.toDouble() * scaledH).toInt() - inset)
      require(left < right && top < bottom) { "Il ritaglio non contiene pixel interi" }
      return ExportPlan(IntSize(scaledW, scaledH), Rect(left, top, right, bottom), scaled = true)
    }
  }

  private fun exportPixelBudget(): Long =
    minOf(MAX_EXPORT_PIXELS, (Runtime.getRuntime().maxMemory() / 16).coerceAtLeast(1_000_000L))

  private data class Decoded(val header: Header, val bitmap: Bitmap)

  fun inspect(source: File): Header {
    val decoded = decode(source, expected = null, edge = 64)
    decoded.bitmap.recycle()
    return decoded.header
  }

  // A single, already oriented preview may serve several crops. Keep only the source dimensions
  // with it, without retaining any bitmap after eviction or changing the AssetBitmap contract.
  private val previews = WeakHashMap<Bitmap, Header>()

  fun previewSource(bitmap: Bitmap): Header? = synchronized(previews) { previews[bitmap] }

  fun bitmap(source: File, mime: String, edge: Int): Bitmap {
    val (header, bitmap) = decode(source, mime, edge)
    if (header.width != bitmap.width || header.height != bitmap.height) {
      synchronized(previews) { previews[bitmap] = header }
    }
    return bitmap
  }

  fun writePng(image: PageImage, source: File, output: OutputStream) {
    val clean = cleanCrop(image, source)
    try {
      if (!clean.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("Scrittura del PNG non riuscita")
    } finally {
      clean.recycle()
    }
  }

  fun cleanCrop(image: PageImage, source: File): Bitmap {
    require(source.isFile && source.length() in 1..MAX_BYTES) { "Dimensioni del file immagine non valide" }
    require(source.length() == image.asset.bytes) { "Dimensioni dell'originale diverse da quelle attese" }
    val (decoded, copyArea) = if (Build.VERSION.SDK_INT >= 28) {
      decodeModernCrop(source, image.asset.mime, image.crop)
    } else {
      decodeLegacyCrop(source, image.asset.mime, image.crop)
    }
    try {
      val clean = createBitmap(copyArea.width(), copyArea.height(), Bitmap.Config.ARGB_8888)
      try {
        val row = IntArray(copyArea.width())
        for (y in 0 until copyArea.height()) {
          decoded.getPixels(row, 0, row.size, copyArea.left, copyArea.top + y, row.size, 1)
          for (x in row.indices) if (row[x] ushr 24 == 0) row[x] = 0
          clean.setPixels(row, 0, row.size, 0, y, row.size, 1)
        }
        return clean
      } catch (failure: Throwable) {
        clean.recycle()
        throw failure
      }
    } finally {
      decoded.recycle()
    }
  }

  @RequiresApi(28)
  private fun decodeModernCrop(source: File, expected: String, crop: Crop): Pair<Bitmap, Rect> {
    lateinit var plan: ExportPlan
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
      require(!info.isAnimated) { "Immagine animata non supportata" }
      val header = Header(info.mimeType, info.size.width, info.size.height)
      plan = header.exportPlan(expected, crop)
      decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
      decoder.setTargetColorSpace(srgb)
      decoder.setTargetSize(plan.targetSize.width, plan.targetSize.height)
      decoder.crop = plan.cropRect
    }
    return when {
      bitmap.width == plan.cropRect.width() && bitmap.height == plan.cropRect.height() ->
        bitmap to Rect(0, 0, bitmap.width, bitmap.height)
      bitmap.width == plan.targetSize.width && bitmap.height == plan.targetSize.height ->
        bitmap to plan.cropRect
      else -> {
        bitmap.recycle()
        throw IOException("Misure dell'immagine ritagliata inattese")
      }
    }
  }

  private fun decodeLegacyCrop(source: File, expected: String, crop: Crop): Pair<Bitmap, Rect> {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    val mime = requireNotNull(bounds.outMimeType) { "Immagine illeggibile" }
    require(mime == "image/jpeg" || mime == "image/png") { "Formato immagine non disponibile su questo dispositivo" }
    val orientation = if (mime == "image/jpeg") {
      ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    } else ExifInterface.ORIENTATION_NORMAL
    require(orientation in ExifInterface.ORIENTATION_UNDEFINED..ExifInterface.ORIENTATION_ROTATE_270) {
      "Orientamento della foto non valido"
    }
    val swap = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
    val header = if (swap) Header(mime, bounds.outHeight, bounds.outWidth)
    else Header(mime, bounds.outWidth, bounds.outHeight)
    val plan = header.exportPlan(expected, crop)
    val fullPixels = header.width.toLong() * header.height
    if (!plan.scaled && fullPixels <= exportPixelBudget()) {
      val decoded = decodeLegacy(source, expected, edge = null)
      return decoded.bitmap to plan.cropRect
    }
    if (!plan.scaled) {
      val rawArea = orientedToRawRect(plan.cropRect, bounds.outWidth, bounds.outHeight, orientation)
      @Suppress("DEPRECATION")
      val regionDecoder = BitmapRegionDecoder.newInstance(source.path, false)
      val raw = try {
        val opts = BitmapFactory.Options().apply {
          inPreferredConfig = Bitmap.Config.ARGB_8888
          inPreferredColorSpace = srgb
        }
        requireNotNull(regionDecoder.decodeRegion(rawArea, opts)) { "Immagine illeggibile" }
      } finally {
        regionDecoder.recycle()
      }
      if (raw.width != rawArea.width() || raw.height != rawArea.height()) {
        raw.recycle()
        throw IOException("Misure della regione originale inattese")
      }
      val oriented = applyExifMatrix(raw, orientation, plan.cropRect.width(), plan.cropRect.height(), filter = false)
      return oriented to Rect(0, 0, oriented.width, oriented.height)
    }
    val options = BitmapFactory.Options().apply {
      inPreferredConfig = Bitmap.Config.ARGB_8888
      inPreferredColorSpace = srgb
      val budget = exportPixelBudget()
      var sample = 1
      while ((bounds.outWidth.toLong() / sample) * (bounds.outHeight.toLong() / sample) > budget) {
        sample *= 2
      }
      inSampleSize = sample
    }
    val raw = requireNotNull(BitmapFactory.decodeFile(source.path, options)) { "Immagine illeggibile" }
    val scaled = applyExifMatrix(raw, orientation, plan.targetSize.width, plan.targetSize.height, filter = true)
    if (scaled.width < plan.cropRect.right || scaled.height < plan.cropRect.bottom) {
      scaled.recycle()
      throw IOException("Misure dell'immagine ritagliata inattese")
    }
    return scaled to plan.cropRect
  }

  private fun orientedToRawRect(area: Rect, rawW: Int, rawH: Int, orientation: Int): Rect {
    val l = area.left
    val t = area.top
    val r = area.right
    val b = area.bottom
    return when (orientation) {
      ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Rect(rawW - r, t, rawW - l, b)
      ExifInterface.ORIENTATION_ROTATE_180 -> Rect(rawW - r, rawH - b, rawW - l, rawH - t)
      ExifInterface.ORIENTATION_FLIP_VERTICAL -> Rect(l, rawH - b, r, rawH - t)
      ExifInterface.ORIENTATION_TRANSPOSE -> Rect(t, l, b, r)
      ExifInterface.ORIENTATION_ROTATE_90 -> Rect(t, rawH - r, b, rawH - l)
      ExifInterface.ORIENTATION_TRANSVERSE -> Rect(rawW - b, rawH - r, rawW - t, rawH - l)
      ExifInterface.ORIENTATION_ROTATE_270 -> Rect(rawW - b, l, rawW - t, r)
      else -> Rect(l, t, r, b)
    }
  }

  private fun applyExifMatrix(raw: Bitmap, orientation: Int, targetW: Int, targetH: Int, filter: Boolean): Bitmap {
    val swap = orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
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
        targetW.toFloat() / (if (swap) raw.height else raw.width),
        targetH.toFloat() / (if (swap) raw.width else raw.height),
      )
    }
    val result = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, transform, filter)
    if (result !== raw) raw.recycle()
    return result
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
    val expectOriginalSize = edge == null && target.width == header.width && target.height == header.height
    if (expectOriginalSize && (raw.width != bounds.outWidth || raw.height != bounds.outHeight)) {
      raw.recycle()
      throw IOException("Misure dell'originale inattese")
    }
    val result = applyExifMatrix(
      raw,
      orientation,
      target.width,
      target.height,
      filter = edge != null || target.width != header.width || target.height != header.height,
    )
    return Decoded(header, result)
  }
}
