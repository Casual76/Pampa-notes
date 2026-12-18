package dev.pampa.pampanotes.core.quaderno.model

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutput
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

class InkPoints private constructor(private val data: FloatArray) {
  val size: Int get() = data.size / STRIDE
  fun x(index: Int): Float = data[index * STRIDE]
  fun y(index: Int): Float = data[index * STRIDE + 1]
  fun timeMs(index: Int): Int = data[index * STRIDE + 2].toInt()
  fun pressure(index: Int): Float? = data[index * STRIDE + 3].takeUnless(Float::isNaN)
  fun tilt(index: Int): Float? = data[index * STRIDE + 4].takeUnless(Float::isNaN)
  fun orientation(index: Int): Float? = data[index * STRIDE + 5].takeUnless(Float::isNaN)

  override fun equals(other: Any?) = this === other || other is InkPoints && data.contentEquals(other.data)
  override fun hashCode() = data.contentHashCode()

  fun translated(dx: Float, dy: Float): InkPoints {
    val result = data.copyOf()
    for (offset in data.indices step STRIDE) {
      result[offset] += dx
      result[offset + 1] += dy
      require(validPosition(result[offset]) && validPosition(result[offset + 1]))
    }
    return InkPoints(result)
  }

  /**
   * H4 · Prepara un builder con i campioni già validati copiati in blocco (`System.arraycopy`) e spazio esatto per
   * [extra] punti finali (coda predetta dello strato bagnato), evitando il ciclo di copia e convalida O(N).
   */
  fun copyForTail(extra: Int): Builder {
    require(extra in 0..(MAX_POINTS - size))
    return Builder(size + extra).also { it.copyValidated(data, size) }
  }

  internal fun write(output: DataOutput) {
    output.writeInt(size)
    for (value in data) output.writeFloat(value)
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

    internal fun copyValidated(source: FloatArray, count: Int) {
      require(size == 0 && count > 0 && source.size == count * STRIDE && data.size >= source.size)
      System.arraycopy(source, 0, data, 0, source.size)
      size = count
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
