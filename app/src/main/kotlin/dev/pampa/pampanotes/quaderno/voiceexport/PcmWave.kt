package dev.pampa.pampanotes.quaderno.voiceexport

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class Pcm(val channels: Int, val rate: Int, val bits: Int) {
  val frameSize = channels * bits / 8

  init {
    require(channels in 1..2 && rate in 8_000..192_000 && bits in listOf(8, 16, 24, 32))
  }

  fun header(bytes: Long): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".toByteArray()).putInt((36 + bytes + bytes % 2).toInt())
    .put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
    .putInt(rate).putInt(rate * frameSize).putShort(frameSize.toShort()).putShort(bits.toShort())
    .put("data".toByteArray()).putInt(bytes.toInt()).array()
}

internal fun projectWave(
  input: RandomAccessFile,
  target: File,
  durationMs: Long,
  trimStartMs: Long = 0L,
  trimEndMs: Long? = null,
) {
  val wave = inspectWave(input, durationMs)
  val isTrimmed = trimStartMs > 0L || (trimEndMs != null && trimEndMs < durationMs)
  target.outputStream().use { out ->
    if (isTrimmed) wave.writeSlice(input, out, trimStartMs, trimEndMs ?: durationMs)
    else wave.write(input, out)
  }
}

internal fun inspectWave(
  input: RandomAccessFile,
  durationMs: Long = 0,
  checkCancelled: () -> Unit = {},
): PcmWave = with(input) {
  fun size() = Integer.reverseBytes(readInt()).toUInt().toLong()
  fun field() = java.lang.Short.reverseBytes(readShort()).toInt()

  val end = 8 + size()
  require(end in 12..length() && fourCC() == "WAVE")
  var pcm: Pcm? = null
  var start = 0L
  var bytes = 0L
  var chunks = 0
  while (filePointer < end) {
    checkCancelled()
    require(end - filePointer >= 8 && ++chunks <= 4096)
    val type = fourCC()
    val length = size()
    val next = filePointer + length + length % 2
    require(next <= end)
    when (type) {
      "fmt " -> {
        require(pcm == null && (length == 16L || length == 18L) && field() == 1)
        val channels = field()
        val rate = size().toInt()
        val byteRate = size()
        val frameSize = field()
        val format = Pcm(channels, rate, field())
        require(frameSize == format.frameSize && byteRate == rate.toLong() * frameSize)
        require(length == 16L || field() == 0)
        pcm = format
      }
      "data" -> {
        require(bytes == 0L && length > 0)
        start = filePointer
        bytes = length
      }
      "LIST" -> require(length >= 4 && fourCC() != "wavl")
      "plst" -> throw IllegalArgumentException("WAVE playlist")
    }
    seek(next)
  }
  val format = requireNotNull(pcm)
  require(bytes > 0 && bytes % format.frameSize == 0L)
  val frames = bytes / format.frameSize
  val floorMs = frames * 1000 / format.rate
  val ceilMs = (frames * 1000 + format.rate - 1) / format.rate
  require(durationMs == 0L || durationMs in floorMs..ceilMs)
  PcmWave(format, format.header(bytes), start, bytes, floorMs.coerceAtLeast(1), ceilMs)
}

internal class PcmWave(
  internal val format: Pcm,
  private val header: ByteArray,
  private val start: Long,
  internal val bytes: Long,
  val durationMs: Long,
  val maxDurationMs: Long,
) {
  fun isClean(input: RandomAccessFile): Boolean {
    // At offset 44 only the validated 16-byte fmt chunk can precede data.
    if (start != header.size.toLong() || input.length() != start + bytes + bytes % 2) return false
    if (bytes % 2 == 0L) return true
    input.seek(start + bytes)
    return input.read() == 0
  }

  fun write(input: RandomAccessFile, output: OutputStream, checkCancelled: () -> Unit = {}) {
    input.seek(start)
    output.write(header)
    val buffer = ByteArray(65536)
    var remaining = bytes
    while (remaining > 0) {
      checkCancelled()
      val count = minOf(remaining, buffer.size.toLong()).toInt()
      input.readFully(buffer, 0, count)
      output.write(buffer, 0, count)
      remaining -= count
    }
    if (bytes % 2 != 0L) output.write(0)
  }

  /** Lotto F (T24) · Scrive solo i campioni PCM compresi tra [startMs] e [endMs], emettendo un header RIFF/WAVE pulito. */
  fun writeSlice(
    input: RandomAccessFile,
    output: OutputStream,
    startMs: Long,
    endMs: Long,
    checkCancelled: () -> Unit = {},
  ) {
    val totalFrames = bytes / format.frameSize
    require(totalFrames > 0L)
    var startFrame = (startMs.coerceAtLeast(0L) * format.rate / 1000L).coerceIn(0L, totalFrames - 1L)
    var endFrame = ((endMs.coerceAtLeast(startMs) * format.rate + 999L) / 1000L).coerceIn(startFrame + 1L, totalFrames)
    if (endFrame <= startFrame) {
      startFrame = (totalFrames - 1L).coerceAtLeast(0L)
      endFrame = totalFrames
    }
    val sliceBytes = (endFrame - startFrame) * format.frameSize
    require(sliceBytes > 0L && sliceBytes <= bytes)
    input.seek(start + startFrame * format.frameSize)
    output.write(format.header(sliceBytes))
    val buffer = ByteArray(65536)
    var remaining = sliceBytes
    while (remaining > 0L) {
      checkCancelled()
      val count = minOf(remaining, buffer.size.toLong()).toInt()
      input.readFully(buffer, 0, count)
      output.write(buffer, 0, count)
      remaining -= count
    }
    if (sliceBytes % 2 != 0L) output.write(0)
  }
}
