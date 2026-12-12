package dev.pampa.pampanotes.core.quaderno.replica

import java.nio.ByteBuffer
import java.util.zip.Deflater
import java.util.zip.Inflater

/** A packet never grows. Plain bytes are used when zlib would be larger. */
internal object ReplicaCompression {
  const val LIMIT = 256 * 1024

  /** Byte boundaries can lie inside a code point. Decode UTF-8 only after reassembly and verification. */
  fun difference(base: ByteArray, updated: ByteArray): ByteArray? {
    val shorter = minOf(base.size, updated.size)
    var left = 0
    while (left < shorter && base[left] == updated[left]) left++
    var right = 0
    while (right < shorter - left && base[base.lastIndex - right] == updated[updated.lastIndex - right]) right++
    if (left + right <= 8) return null
    val count = updated.size - left - right
    return ByteBuffer.allocate(count + 8).putInt(left).putInt(right).put(updated, left, count).array()
  }

  fun reconstruct(base: ByteArray, patch: ByteArray, limit: Int): ByteArray {
    require(patch.size in 8..limit)
    val input = ByteBuffer.wrap(patch)
    val left = input.int
    val right = input.int
    require(left in 0..base.size && right in 0..base.size - left)
    val kept = left + right
    require(kept > 8 && input.remaining() <= limit - kept)
    val result = ByteArray(kept + input.remaining())
    base.copyInto(result, 0, 0, left)
    input.get(result, left, input.remaining())
    base.copyInto(result, result.size - right, base.size - right)
    return result
  }

  fun smaller(bytes: ByteArray, offset: Int, count: Int): ByteArray? {
    require(count in 1..LIMIT && offset in 0..bytes.size - count)
    if (count < 64) return null
    val coder = Deflater(Deflater.BEST_SPEED)
    try {
      val packed = ByteArray(count - 1)
      coder.setInput(bytes, offset, count)
      coder.finish()
      val used = coder.deflate(packed)
      return if (used > 0 && coder.finished()) packed.copyOf(used) else null
    } finally {
      coder.end()
    }
  }

  fun inflate(bytes: ByteArray, target: ByteArray, offset: Int, count: Int) {
    require(count in 1..LIMIT && bytes.size in 1 until count && offset in 0..target.size - count)
    val decoder = Inflater()
    try {
      decoder.setInput(bytes)
      var written = 0
      while (written < count) {
        val n = decoder.inflate(target, offset + written, count - written)
        require(n > 0)
        written += n
      }
      if (!decoder.finished()) require(decoder.inflate(ByteArray(1)) == 0)
      require(decoder.finished() && decoder.remaining == 0)
    } finally {
      decoder.end()
    }
  }
}
