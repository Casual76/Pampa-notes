package dev.pampa.pampanotes.core.quaderno.samsung

import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun expect(ok: Boolean, reason: SdocxFailure = SdocxFailure.FORMAT) {
  if (!ok) throw SdocxReadException(reason)
}

internal fun budget(ok: Boolean) = expect(ok, SdocxFailure.LIMIT)
internal fun integrity(ok: Boolean) = expect(ok, SdocxFailure.INTEGRITY)
internal fun supported(ok: Boolean) = expect(ok, SdocxFailure.UNSUPPORTED_LAYOUT)

internal fun version(number: Int): Int {
  expect(number == 4000 || number == 5500, SdocxFailure.UNSUPPORTED_VERSION)
  return number
}

/** Ogni blocco ha un limite proprio, compresi quelli annidati. I figli condividono solo i byte. */
internal class Binary private constructor(private val data: ByteBuffer) {
  constructor(bytes: ByteArray) : this(ByteBuffer.wrap(bytes))

  init { data.order(ByteOrder.LITTLE_ENDIAN) }

  val remaining: Int get() = data.remaining()
  val position: Int get() = data.position()
  val size: Int get() = data.limit()

  private fun requireBytes(count: Int) = expect(count in 0..remaining)
  fun byte(): Int { requireBytes(1); return data.get().toInt() and 255 }
  fun short(): Int { requireBytes(2); return data.short.toInt() and 65535 }
  fun int(): Int { requireBytes(4); return data.int }
  fun count(): Int = int().also { expect(it >= 0) }
  fun uint(): Long = int().toLong() and 0xffffffffL
  fun long(): Long { requireBytes(8); return data.long }
  fun double(): Double = Double.fromBits(long()).also { expect(it.isFinite()) }
  fun float(): Float = Float.fromBits(int()).also { expect(it.isFinite()) }
  fun skip(count: Int) { requireBytes(count); data.position(position + count) }
  fun end() = expect(remaining == 0)

  fun block(count: Int = int()): Binary {
    requireBytes(count)
    val part = data.slice()
    part.limit(count)
    skip(count)
    return Binary(part)
  }

  fun bytes(count: Int = remaining): ByteArray {
    requireBytes(count)
    return ByteArray(count).also { data.get(it) }
  }

  fun string(count: Int = short()): String {
    expect(count in 0..remaining / 2)
    // Non normalizzare o sostituire unità surrogate: cambierebbero gli indici degli stili.
    return String(CharArray(count) { data.char })
  }

  private fun mask(): Long {
    val n = byte()
    supported(n <= 8)
    var result = 0L
    repeat(n) { result = result or (byte().toLong() shl (it * 8)) }
    return result
  }

  fun frame(kind: Int): SamsungFrame {
    val length = int()
    expect(length >= 12)
    val frame = block(length - 4)
    supported(frame.short() == kind)
    val flexAt = frame.count()
    val properties = frame.mask()
    val fields = frame.mask()
    val split = if (flexAt == 0) length else flexAt
    expect(split in (frame.position + 4)..length)
    val fixed = frame.block(split - frame.position - 4)
    return SamsungFrame(properties, fields, fixed, frame.block(frame.remaining))
  }
}

internal class SamsungFrame(
  val properties: Long,
  val fields: Long,
  val fixed: Binary,
  val flex: Binary,
) {
  fun has(bit: Int): Boolean = (fields and (1L shl bit)) != 0L
}
