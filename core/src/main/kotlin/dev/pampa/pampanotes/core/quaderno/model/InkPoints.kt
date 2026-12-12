package dev.pampa.pampanotes.core.quaderno.model

import java.io.DataInput
import java.io.DataOutput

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
      require(pressure == null || pressure in 0f..1f)
      require(tilt == null || tilt in 0f..1.571f)
      require(orientation == null || orientation in -6.284f..6.284f)
      val offset = size * STRIDE
      if (offset >= data.size) data = data.copyOf(minOf(data.size * 2, MAX_POINTS * STRIDE))
      data[offset] = x
      data[offset + 1] = y
      data[offset + 2] = timeMs.toFloat()
      data[offset + 3] = pressure ?: Float.NaN
      data[offset + 4] = tilt ?: Float.NaN
      data[offset + 5] = orientation ?: Float.NaN
      size++
    }

    fun build(): InkPoints {
      require(size > 0)
      return InkPoints(data.copyOf(size * STRIDE))
    }
  }

  companion object {
    const val MAX_POINTS = 200_000
    private const val STRIDE = 6
    private const val MAX_TIME = 16_777_215
    private fun validPosition(value: Float) = value in -10_000_000f..10_000_000f

    internal fun read(input: DataInput, remaining: Int): InkPoints {
      val count = input.readInt()
      require(count in 1..minOf(MAX_POINTS, remaining))
      val builder = Builder(minOf(count, 128))
      repeat(count) {
        val x = input.readFloat()
        val y = input.readFloat()
        val time = input.readFloat()
        require(time == time.toInt().toFloat())
        builder.add(x, y, time.toInt(), input.readFloat().takeUnless(Float::isNaN),
          input.readFloat().takeUnless(Float::isNaN), input.readFloat().takeUnless(Float::isNaN))
      }
      return builder.build()
    }
  }
}
