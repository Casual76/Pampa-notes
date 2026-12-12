package dev.pampa.pampanotes.quaderno.migration

import androidx.compose.ui.graphics.toArgb
import dev.antigravity.fluidengine.ink.FluidInkCodec
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import java.io.DataInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * The caller owns a stable, private snapshot. Only an unchanged R36 drawing can become editable. [heap] sets the
 * allocation budget, the JVM's own limit outside tests.
 */
internal fun readLegacyInk(
  file: File,
  heap: Long = Runtime.getRuntime().maxMemory(),
  checkCancelled: () -> Unit = {},
): List<FluidInkStroke>? {
  checkCancelled()
  if (!file.isFile || file.length() !in 1L..32L * 1024 * 1024) return null
  return try {
    // Bound allocations before R36 builds any strokes. Then compare the original records directly
    // with its result, trading one more streaming read for a second copy of the drawing in memory.
    if (!file.checkRecords(checkCancelled) { withinBudget(heap, checkCancelled) }) return null
    val strokes = file.inkInput(checkCancelled).use(FluidInkCodec::read)
    val exact = file.checkRecords(checkCancelled) {
      readInt() == strokes.size && strokes.all { matches(it, checkCancelled) }
    }
    checkCancelled()
    if (exact) strokes else null
  } catch (_: IOException) {
    null
  }
}

// Also check during R36's own inflation and while consuming compressed blocks with no output.
private fun File.inkInput(checkCancelled: () -> Unit) = object : FilterInputStream(inputStream().buffered()) {
  override fun read(bytes: ByteArray, off: Int, len: Int): Int {
    checkCancelled()
    return super.read(bytes, off, len)
  }
}

private fun File.checkRecords(checkCancelled: () -> Unit, check: DataInputStream.() -> Boolean): Boolean =
  inkInput(checkCancelled).use { raw ->
    val header = DataInputStream(raw)
    if (header.readInt() != 0x46494e4b || header.readUnsignedShort() != 1) return false
    val inflater = Inflater()
    try {
      val records = DataInputStream(InflaterInputStream(raw, inflater, 8192).buffered())
      // Read through Adler-32. Trailing bytes may already be in the inflater or still in the file.
      records.check() && records.read() == -1 && inflater.finished() && inflater.remaining == 0 && raw.read() == -1
    } finally {
      inflater.end()
    }
  }

private fun DataInputStream.withinBudget(heap: Long, checkCancelled: () -> Unit): Boolean {
  // Same heap allowance as legacyInkPages, including room for the PN copy.
  val count = readInt()
  if (count < 1 || count > minOf(100_000L, heap / 2048)) return false
  var remaining = minOf(1_000_000L, heap / 128)
  val scratch = ByteArray(8192)
  repeat(count) {
    checkCancelled()
    readFully(scratch, 0, 20) // id, tool, ARGB, size, input, shape
    val flags = readUnsignedByte()
    val points = readInt()
    if (flags > 7 || points !in 1..InkPoints.MAX_POINTS || points > remaining) return false
    remaining -= points
    var bytes = points * (3 + flags.countOneBits()) * Float.SIZE_BYTES
    while (bytes > 0) {
      checkCancelled()
      val n = minOf(bytes, scratch.size)
      readFully(scratch, 0, n)
      bytes -= n
    }
  }
  return true
}

private fun DataInputStream.matches(stroke: FluidInkStroke, checkCancelled: () -> Unit): Boolean {
  checkCancelled()
  if (readLong() != stroke.id || readUnsignedShort() != stroke.tool.id || readInt() != stroke.color.toArgb() ||
    !matchesFloat(stroke.size) || readUnsignedByte() != stroke.input.id || readUnsignedByte() != (stroke.shape?.id ?: 0)
  ) return false
  val p = stroke.points
  val flags = readUnsignedByte()
  if ((flags and 1 != 0) != p.hasPressure || (flags and 2 != 0) != p.hasTilt ||
    (flags and 4 != 0) != p.hasOrientation || readInt() != p.size
  ) return false
  for (i in 0 until p.size) {
    if (i % 1024 == 0) checkCancelled()
    if (!matchesFloat(p.x(i)) || !matchesFloat(p.y(i)) || !matchesFloat(p.time(i))) return false
    if (p.hasPressure && !matchesFloat(p.pressure(i))) return false
    if (p.hasTilt && !matchesFloat(p.tilt(i))) return false
    if (p.hasOrientation && !matchesFloat(p.orientation(i))) return false
  }
  return true
}

// A canonical NaN may survive the codec bit-for-bit, especially after the first sensor reading.
private fun DataInputStream.matchesFloat(value: Float): Boolean = value.isFinite() && readInt() == value.toRawBits()
