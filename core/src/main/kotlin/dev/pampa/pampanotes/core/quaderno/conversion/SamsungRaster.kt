package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.Crop
import dev.pampa.pampanotes.core.quaderno.samsung.Binary
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungImage
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungMediaKind
import java.io.EOFException
import java.io.RandomAccessFile
import kotlin.math.abs

internal data class SamsungRaster(val width: Int, val height: Int, val orientationKnown: Boolean) {
  fun crop(image: SamsungImage): Crop? {
    val crop = image.candidateCrop ?: return Crop()
    if (!orientationKnown || image.candidateOriginalId != null) return null
    if (crop.left !in 0 until crop.right || crop.top !in 0 until crop.bottom ||
      crop.right > width || crop.bottom > height) return null
    val frames = Binary(image.frames)
    frames.frame(0)
    frames.frame(6)
    frames.frame(7)
    val raw = frames.frame(3)
    if (raw.fields != 0x20002L || raw.properties != 0L || raw.flex.size != 48) return null
    val data = raw.flex
    data.skip(16)
    val left = Double.fromBits(data.long())
    val top = Double.fromBits(data.long())
    val right = Double.fromBits(data.long())
    val bottom = Double.fromBits(data.long())
    if (left >= right || top >= bottom) return null
    val scaleX = (right - left) / width
    val scaleY = (bottom - top) / height
    val bounds = image.bounds
    fun near(value: Double, expected: Double) = abs(value - expected) <= 3.0
    if (!near(left + crop.left * scaleX, bounds.left) || !near(left + crop.right * scaleX, bounds.right) ||
      !near(top + crop.top * scaleY, bounds.top) || !near(top + crop.bottom * scaleY, bounds.bottom)) return null
    return Crop(crop.left.toFloat() / width, crop.top.toFloat() / height,
      crop.right.toFloat() / width, crop.bottom.toFloat() / height)
  }
}

internal fun RandomAccessFile.rasterInfo(kind: SamsungMediaKind): SamsungRaster? {
  if (length() !in 16..(96L shl 20)) return null
  return try {
    val raster = when (kind) {
      SamsungMediaKind.PNG -> pngGeometry()
      SamsungMediaKind.JPEG -> jpegGeometry()
      else -> null
    }
    raster?.takeIf { it.width in 1..32_768 && it.height in 1..32_768 &&
      it.width.toLong() * it.height <= 64_000_000 }
  } catch (_: EOFException) {
    null
  }
}

private fun RandomAccessFile.pngGeometry(): SamsungRaster? {
  if (readLong() != 0x89504e470d0a1a0aUL.toLong()) return null
  if (readInt() != 13 || readInt() != 0x49484452) return null
  val width = readInt()
  val height = readInt()
  seek(33)
  var standard = true
  var data = false
  repeat(16_384) {
    val size = readInt()
    val type = readInt()
    if (size < 0 || size > length() - filePointer - 4) return null
    when (type) {
      0x49444154 -> if (size > 0) data = true
      0x49454e44 -> return if (data && size == 0) SamsungRaster(width, height, standard) else null
      0x65584966 -> standard = false
      0x6163544c, 0x49484452 -> return null
    }
    seek(filePointer + size + 4)
  }
  return null
}

private fun RandomAccessFile.jpegGeometry(): SamsungRaster? {
  if (readUnsignedShort() != 0xffd8) return null
  var width = 0
  var height = 0
  var standard = true
  repeat(4096) {
    if (readUnsignedByte() != 0xff) return null
    val type = readUnsignedByte()
    val size = readUnsignedShort()
    val next = filePointer + size - 2
    if (size < 2 || next > length()) return null
    when (type) {
      0xe1 -> standard = false
      0xc0, 0xc1, 0xc2 -> {
        if (size < 8 || width != 0) return null
        readUnsignedByte()
        height = readUnsignedShort()
        width = readUnsignedShort()
      }
      0xda -> {
        if (width <= 0 || height <= 0 || next >= length() - 2) return null
        seek(length() - 2)
        return if (readUnsignedShort() == 0xffd9) SamsungRaster(width, height, standard) else null
      }
    }
    seek(next)
  }
  return null
}
