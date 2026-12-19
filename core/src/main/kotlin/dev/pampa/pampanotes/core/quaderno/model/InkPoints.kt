package dev.pampa.pampanotes.core.quaderno.model

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutput
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * A fixed range of fully validated samples. A builder can append after [prefixSize], never
 * overwrite that prefix. An optional short tail has separate storage, even if predictions
 * overlap the positions where the builder is adding the next real samples.
 */
class InkPoints private constructor(
  private val data: FloatArray,
  private val prefixSize: Int = data.size / STRIDE,
  private val tail: FloatArray? = null,
) {
  val size = prefixSize + (tail?.size ?: 0) / STRIDE

  private fun channel(index: Int, axis: Int): Float {
    if (index in 0 until prefixSize) return data[index * STRIDE + axis]
    if (index !in prefixSize until size) throw ArrayIndexOutOfBoundsException(index)
    return tail!![(index - prefixSize) * STRIDE + axis]
  }

  fun x(index: Int) = channel(index, 0)
  fun y(index: Int) = channel(index, 1)
  fun timeMs(index: Int) = channel(index, 2).toInt()
  fun pressure(index: Int): Float? = channel(index, 3).takeUnless(Float::isNaN)
  fun tilt(index: Int): Float? = channel(index, 4).takeUnless(Float::isNaN)
  fun orientation(index: Int): Float? = channel(index, 5).takeUnless(Float::isNaN)

  private val compact get() = tail == null && prefixSize * STRIDE == data.size

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is InkPoints || size != other.size) return false
    if (compact && other.compact) return data.contentEquals(other.data)
    for (i in 0 until size) for (a in 0 until STRIDE) {
      if (channel(i, a).toBits() != other.channel(i, a).toBits()) return false
    }
    return true
  }

  override fun hashCode(): Int {
    if (compact) return data.contentHashCode()
    var result = 1
    for (i in 0 until size) for (a in 0 until STRIDE) result = 31 * result + channel(i, a).toBits()
    return result
  }

  private fun copyInto(target: FloatArray) {
    val end = prefixSize * STRIDE
    data.copyInto(target, endIndex = end)
    tail?.copyInto(target, destinationOffset = end)
  }

  /** Trim any spare builder capacity once, before retaining this stroke in a document. */
  fun compacted(): InkPoints = if (compact) this else InkPoints(FloatArray(size * STRIDE).also(::copyInto))

  /** A non-recursive view. Its small tail is immutable and cannot extend the original's size. */
  fun withTail(extra: InkPoints): InkPoints {
    require(size + extra.size <= MAX_POINTS && timeMs(size - 1) <= extra.timeMs(0))
    val prefix = if (tail == null) data else compacted().data
    return InkPoints(prefix, size, extra.compacted().data)
  }

  fun translated(dx: Float, dy: Float): InkPoints {
    val result = FloatArray(size * STRIDE).also(::copyInto)
    for (offset in result.indices step STRIDE) {
      result[offset] += dx
      result[offset + 1] += dy
      require(validPosition(result[offset]) && validPosition(result[offset + 1]))
    }
    return InkPoints(result)
  }

  /** Project the positions in sampling order onto the segment between the
   * endpoints. Keep every time and sensor channel, including absent axes. */
  internal fun projectedOntoSegment(): InkPoints {
    val x0 = x(0).toDouble()
    val y0 = y(0).toDouble()
    val dx = x(size - 1) - x0
    val dy = y(size - 1) - y0
    val lengthSquared = dx * dx + dy * dy
    if (lengthSquared == 0.0) return this
    val result = FloatArray(size * STRIDE).also(::copyInto)
    var fraction = 0.0
    for (offset in result.indices step STRIDE) {
      val dot = dx * (result[offset] - x0) + dy * (result[offset + 1] - y0)
      fraction = (dot / lengthSquared).coerceIn(fraction, 1.0)
      result[offset] = (x0 + dx * fraction).toFloat()
      result[offset + 1] = (y0 + dy * fraction).toFloat()
    }
    return InkPoints(result)
  }

  /** Allocate a writable copy with room for [extra] final samples. */
  fun copyForTail(extra: Int): Builder {
    require(extra in 0..(MAX_POINTS - size))
    return Builder(size + extra).also { it.copyValidated(this) }
  }

  internal fun write(output: DataOutput) {
    output.writeInt(size)
    for (i in 0 until prefixSize * STRIDE) output.writeFloat(data[i])
    tail?.let { values -> for (value in values) output.writeFloat(value) }
  }

  class Builder(initialCapacity: Int = 32) {
    private var data = FloatArray(initialCapacity.coerceIn(1, MAX_POINTS) * STRIDE)
    var size = 0
      private set

    fun add(
      x: Float,
      y: Float,
      timeMs: Int,
      pressure: Float? = null,
      tilt: Float? = null,
      orientation: Float? = null,
    ) {
      require(size < MAX_POINTS && validPosition(x) && validPosition(y))
      require(timeMs in 0..MAX_TIME && (size == 0 || data[(size - 1) * STRIDE + 2] <= timeMs))
      require(pressure == null || validPressure(pressure))
      require(tilt == null || validTilt(tilt))
      require(orientation == null || validOrientation(orientation))
      val offset = size * STRIDE
      if (offset >= data.size) data = data.copyOf(maxOf(32 * STRIDE, minOf(data.size * 2, MAX_POINTS * STRIDE)))
      data[offset] = x
      data[offset + 1] = y
      data[offset + 2] = timeMs.toFloat()
      data[offset + 3] = pressure ?: Float.NaN
      data[offset + 4] = tilt ?: Float.NaN
      data[offset + 5] = orientation ?: Float.NaN
      size++
    }

    internal fun copyValidated(source: InkPoints) {
      require(size == 0 && data.size >= source.size * STRIDE)
      source.copyInto(data)
      size = source.size
    }

    /** Freeze only the published prefix. Further appends and buffer growth leave it intact. */
    fun snapshot(): InkPoints = snapshot(size)

    /** The moving part of a trace can be shorter than its final stationary samples. */
    fun snapshot(count: Int): InkPoints {
      require(count in 1..size)
      return InkPoints(data, count)
    }

    /** Ignore previously held samples only in the recognition view. Share
     * the uninterrupted prefix and copy the later runs in whole blocks. */
    fun snapshot(count: Int, pauses: List<IntRange>): InkPoints {
      if (pauses.isEmpty()) return snapshot(count)
      require(count in 1..size)
      val prefix = pauses.first().first
      require(prefix in 1 until count)
      var kept = count - prefix
      var start = prefix
      for (pause in pauses) {
        require(pause.first >= start && pause.last in pause.first until count)
        start = pause.last + 1
        kept -= start - pause.first
      }
      if (kept == 0) return snapshot(prefix)
      val tail = FloatArray(kept * STRIDE)
      start = prefix
      var written = 0
      for (pause in pauses) {
        data.copyInto(tail, written, start * STRIDE, pause.first * STRIDE)
        written += (pause.first - start) * STRIDE
        start = pause.last + 1
      }
      data.copyInto(tail, written, start * STRIDE, count * STRIDE)
      return InkPoints(data, prefix, tail)
    }

    fun build(): InkPoints {
      require(size > 0)
      return InkPoints(data.copyOf(size * STRIDE))
    }

    /** Trasferisce direttamente il buffer quando è esattamente pieno, azzerando la copia finale su `copyForTail`. */
    fun buildOwned(): InkPoints {
      require(size > 0)
      val exact = size * STRIDE
      val result = if (data.size == exact) data else data.copyOf(exact)
      data = FloatArray(0)
      size = 0
      return InkPoints(result)
    }
  }

  /** Metadati e campioni condividono il cursore del blocco, senza letture anticipate. */
  internal class BlockInput(bytes: ByteArray) : ByteArrayInputStream(bytes) {
    val fields = DataInputStream(this)

    fun readPoints(remaining: Int): InkPoints {
      val size = fields.readInt()
      require(size in 1..minOf(MAX_POINTS, remaining))
      val length = size * STRIDE * Float.SIZE_BYTES
      val available = count - pos
      val source = ByteBuffer.wrap(buf, pos, minOf(length, available)).order(ByteOrder.BIG_ENDIAN).asFloatBuffer()
      if (length > available) rejectTruncated(source)
      val values = FloatArray(size * STRIDE)
      source.get(values)
      pos += length

      var previous = 0
      for (i in values.indices step STRIDE) previous = validate(values, i, previous)
      return InkPoints(values)
    }

    // Il lettore scalare segnalava un campione invalido prima dell'eventuale EOF.
    // Per riprodurre il primo errore basta un solo campione, anche se ne dichiara 200.000.
    private fun rejectTruncated(source: FloatBuffer): Nothing {
      val sample = FloatArray(STRIDE)
      var previous = 0
      while (source.remaining() >= STRIDE) {
        source.get(sample)
        previous = validate(sample, 0, previous)
      }
      // L'integralità del tempo era verificata prima di leggere i tre canali facoltativi.
      if (source.remaining() >= 3) integralTime(source.get(source.position() + 2))
      throw EOFException()
    }

    private fun integralTime(value: Float): Int {
      val time = value.toInt()
      require(value == time.toFloat())
      return time
    }

    private fun validate(values: FloatArray, i: Int, previous: Int): Int {
      val time = integralTime(values[i + 2])
      require(validPosition(values[i]) && validPosition(values[i + 1]))
      require(time in previous..MAX_TIME)
      values[i + 2] = time.toFloat() // Come Builder.add, converte anche -0f in +0f.
      val pressure = values[i + 3]
      val tilt = values[i + 4]
      val orientation = values[i + 5]
      if (pressure.isNaN()) values[i + 3] = Float.NaN else require(validPressure(pressure))
      if (tilt.isNaN()) values[i + 4] = Float.NaN else require(validTilt(tilt))
      if (orientation.isNaN()) values[i + 5] = Float.NaN else require(validOrientation(orientation))
      return time
    }
  }

  companion object {
    const val MAX_POINTS = 200_000
    private const val STRIDE = 6
    private const val MAX_TIME = 16_777_215
    private fun validPosition(value: Float) = value in -10_000_000f..10_000_000f
    private fun validPressure(value: Float) = value in 0f..1f
    private fun validTilt(value: Float) = value in 0f..1.571f
    private fun validOrientation(value: Float) = value in -6.284f..6.284f
  }
}
