package dev.pampa.pampanotes.quaderno.voiceexport

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

private class Pcm(val channels: Int, val rate: Int, val bits: Int) {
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

internal fun projectWave(input: RandomAccessFile, target: File, durationMs: Long) = with(input) {
  fun size() = Integer.reverseBytes(readInt()).toUInt().toLong()
  fun field() = java.lang.Short.reverseBytes(readShort()).toInt()

  val end = 8 + size()
  require(end in 12..length() && fourCC() == "WAVE")
  var pcm: Pcm? = null
  var start = 0L
  var bytes = 0L
  var chunks = 0
  while (filePointer < end) {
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

  seek(start)
  target.outputStream().use { output ->
    output.write(format.header(bytes))
    val buffer = ByteArray(65536)
    var remaining = bytes
    while (remaining > 0) {
      val count = minOf(remaining, buffer.size.toLong()).toInt()
      readFully(buffer, 0, count)
      output.write(buffer, 0, count)
      remaining -= count
    }
    if (bytes % 2 != 0L) output.write(0)
  }
}
