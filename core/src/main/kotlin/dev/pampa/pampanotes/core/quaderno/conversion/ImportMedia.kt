package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.samsung.*
import java.io.File
import java.io.RandomAccessFile

internal class ImportMedia(
  private val reader: SdocxReader,
  private val scratch: File,
  private val report: ImportReport,
  private val checkCancelled: () -> Unit,
) {
  private class Stored(val asset: Asset, val durationMs: Long? = null, val raster: SamsungRaster? = null)
  private val used = hashSetOf<String>()
  private val checked = mutableMapOf<Int, Stored?>()
  private val files = mutableMapOf<String, File>()

  fun image(source: SamsungImage, grouped: Boolean): PageImage? {
    val crop = source.status == ImageStatus.UNVERIFIED_CROP
    if (crop) {
      val kind = reader.media[source.fillId]?.kind
      if (source.candidateOriginalId != null || grouped ||
        (kind != SamsungMediaKind.PNG && kind != SamsungMediaKind.JPEG) || !source.isPlainRectangle()) {
        report.warn(SamsungWarning.CROP_SKIPPED)
        return null
      }
    } else if (report.imageProblem(source)) return null
    val bounds = source.bounds
    val left = bounds.left.toFloat()
    val top = bounds.top.toFloat()
    val width = (bounds.right - bounds.left).toFloat()
    val height = (bounds.bottom - bounds.top).toFloat()
    if (grouped || left !in -100_000f..100_000f || top !in -100_000f..10_000_000f ||
      width !in .01f..100_000f || height !in .01f..100_000f || !source.isPlainRectangle()) {
      report.warn(SamsungWarning.IMAGE_TRANSFORM_SKIPPED)
      return null
    }
    val picture = source.fillId?.let(::read)
    if (picture?.raster == null) {
      report.warn(SamsungWarning.IMAGE_UNAVAILABLE)
      return null
    }
    val rectangle = picture.raster.crop(source)
    if (rectangle == null) {
      report.warn(SamsungWarning.CROP_SKIPPED)
      return null
    }
    used.add(picture.asset.sha256)
    report.warn(SamsungWarning.IMAGE_PLACEMENT_UNVERIFIED)
    return PageImage(asset = picture.asset, left = left, top = top, width = width, height = height, crop = rectangle)
  }

  fun pdf(source: SamsungPdf): PdfBackground? {
    val asset = if (source.indexedPdf) read(source.mediaId)?.asset else null
    if (asset == null) {
      report.warn(SamsungWarning.PDF_UNAVAILABLE)
      return null
    }
    used.add(asset.sha256)
    report.warn(SamsungWarning.PDF_UNVERIFIED)
    return PdfBackground(asset, source.pageIndex)
  }

  fun recording(voice: SamsungVoice): Recording? {
    val media = reader.media[voice.mediaId]
    val audio = if (media?.kind == SamsungMediaKind.AUDIO && media.entryName.endsWith(".m4a", true)) {
      read(media.id)
    } else null
    if (audio?.durationMs == null) {
      report.warn(SamsungWarning.AUDIO_SKIPPED)
      return null
    }
    used.add(audio.asset.sha256)
    report.warn(SamsungWarning.AUDIO_UNVERIFIED)
    return Recording(title = voice.label, parts = listOf(RecordingPart(asset = audio.asset, durationMs = audio.durationMs)))
  }

  private fun read(id: Int): Stored? {
    if (id in checked) return checked[id]
    val media = reader.media.getValue(id)
    val digest = media.sha256.toHexString()
    val previous = files[digest]
    val file = previous ?: File.createTempFile("asset-", null, scratch)
    if (previous == null) file.outputStream().use { reader.copyMedia(id, it) } else reader.copyMedia(id)
    val stored = RandomAccessFile(file, "r").use { input ->
      fun asset(mime: String) = Asset(digest, media.byteCount, mime)
      when (media.kind) {
        SamsungMediaKind.PNG, SamsungMediaKind.JPEG -> input.rasterInfo(media.kind)?.let {
          val mime = if (media.kind == SamsungMediaKind.PNG) "image/png" else "image/jpeg"
          Stored(asset(mime), raster = it)
        }
        SamsungMediaKind.PDF -> if (input.length() >= 5 && input.readInt() == 0x25504446 &&
          input.readUnsignedByte() == '-'.code) Stored(asset("application/pdf")) else null
        SamsungMediaKind.AUDIO -> movieDuration(input, checkCancelled)?.let { Stored(asset("audio/mp4"), it) }
        else -> null
      }
    }
    checked[id] = stored
    if (stored != null) files[digest] = file else if (previous == null) file.delete()
    return stored
  }

  fun finish(): Map<String, File> {
    for (id in reader.media.keys) {
      checkCancelled()
      if (id !in checked) reader.copyMedia(id)
      if (checked[id]?.asset?.sha256 !in used) report.warn(SamsungWarning.MEDIA_SOURCE_ONLY)
    }
    for ((digest, file) in files) if (digest !in used) file.delete()
    return files.filterKeys { it in used }
  }
}

internal fun ImportReport.imageProblem(image: SamsungImage): Boolean {
  val problem = when (image.status) {
    ImageStatus.INDEXED_FILL -> return false
    ImageStatus.UNVERIFIED_CROP -> SamsungWarning.CROP_SKIPPED
    ImageStatus.UNRESOLVED_SPI -> SamsungWarning.SPI_IMAGE_SKIPPED
    ImageStatus.MISSING_FILL, ImageStatus.UNSUPPORTED_FILL -> SamsungWarning.IMAGE_UNAVAILABLE
  }
  warn(problem)
  return true
}

private fun movieDuration(input: RandomAccessFile, checkCancelled: () -> Unit): Long? {
  var remaining = 4096
  fun fourCC(value: String) = value.fold(0) { tag, char -> (tag shl 8) or char.code }
  fun box(type: String, end: Long): Long? {
    val expected = fourCC(type)
    while (end - input.filePointer >= 8 && remaining-- > 0) {
      checkCancelled()
      val start = input.filePointer
      val size = input.readInt().toUInt().toLong()
      val name = input.readInt()
      val length = when (size) {
        0L -> end - start
        1L -> if (end - start >= 16) input.readLong() else return null
        else -> size
      }
      if (length !in (input.filePointer - start)..(end - start)) return null
      if (name == expected) return start + length
      input.seek(start + length)
    }
    return null
  }
  val end = input.length()
  val ftyp = box("ftyp", end) ?: return null
  if (ftyp - input.filePointer < 8) return null
  input.seek(ftyp)
  val moov = box("moov", end) ?: return null
  val start = input.filePointer
  val trak = box("trak", moov) ?: return null
  val mdia = box("mdia", trak) ?: return null
  val hdlr = box("hdlr", mdia) ?: return null
  if (hdlr - input.filePointer < 12) return null
  input.seek(input.filePointer + 8)
  if (input.readInt() != fourCC("soun")) return null
  input.seek(start)
  val mvhd = box("mvhd", moov) ?: return null
  val available = mvhd - input.filePointer
  if (available < 20) return null
  val version = input.readInt() ushr 24
  if (version !in 0..1 || version == 1 && available < 32) return null
  input.seek(input.filePointer + if (version == 0) 8 else 16)
  val scale = input.readInt().toUInt().toLong()
  val ticks = if (version == 0) input.readInt().toUInt().toLong() else input.readLong()
  if (scale == 0L || ticks <= 0 || version == 0 && ticks == 0xffffffffL ||
    ticks > (Long.MAX_VALUE - scale / 2) / 1000) return null
  return ((ticks * 1000 + scale / 2) / scale).takeIf { it > 0 }
}
