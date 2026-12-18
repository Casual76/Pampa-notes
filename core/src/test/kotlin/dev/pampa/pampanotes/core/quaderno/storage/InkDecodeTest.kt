package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.nio.ByteBuffer
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class InkDecodeTest {
  private fun budget() = InkBlocks.Budget(Int.MAX_VALUE, Int.MAX_VALUE)

  // Independent v1 layout, including float payloads that writeFloat would canonicalize.
  private fun raw(vararg samples: FloatArray, declared: Int = samples.size): ByteArray {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { out ->
      out.writeInt(1)
      out.writeInt(1)
      out.writeUTF("s")
      out.writeUTF("PENCIL")
      out.writeInt(0)
      out.writeFloat(2f)
      out.writeBoolean(false)
      out.writeInt(declared)
      for (sample in samples) {
        require(sample.size == 6)
        for (value in sample) out.writeInt(value.toRawBits())
      }
    }
    return bytes.toByteArray()
  }

  @Test fun onlyTimeLosesNegativeZeroAndOnlyOptionalChannelsAcceptNaNs() {
    val first = floatArrayOf(-0f, -0f, -0f, -0f, -0f, -0f)
    val second = floatArrayOf(-10_000_000f, 10_000_000f, 0f,
      Float.fromBits(0x7fc01234), Float.fromBits(0xffc00001.toInt()), Float.fromBits(0x7fa00003))
    val last = floatArrayOf(1f, 2f, 16_777_215f, 1f, 1.571f, -6.284f)
    val decoded = InkBlocks.decode(raw(first, second, last), budget())
    val expected = InkPoints.Builder().apply {
      add(-0f, -0f, 0, -0f, -0f, -0f)
      add(-10_000_000f, 10_000_000f, 0)
      add(1f, 2f, 16_777_215, 1f, 1.571f, -6.284f)
    }.build()
    assertEquals(expected, decoded.single().points)
    first[2] = 0f
    second.fill(Float.NaN, 3)
    assertArrayEquals(raw(first, second, last), InkBlocks.encode(decoded))
  }

  @Test fun mixedBrushesAnchorsAndOrderedFutureAttributesSurviveBothVersions() {
    val random = Random(4707)
    repeat(20) { run ->
      val described = run % 2 == 1
      val strokes = List(if (run < 2) 128 else random.nextInt(6, 40)) { i ->
        val brush = Brush.entries[i % Brush.entries.size]
        val points = InkPoints.Builder().apply {
          var time = 0
          repeat(random.nextInt(1, 260)) {
            time += random.nextInt(5)
            add(random.nextFloat() * 500, -random.nextFloat() * 500, time,
              if (random.nextBoolean()) random.nextFloat() else null,
              if (random.nextBoolean()) random.nextFloat() * 1.571f else null,
              if (random.nextBoolean()) random.nextFloat() * 12f - 6f else null)
          }
        }.build()
        val anchor = if (i % 3 == 0) AudioAnchor("part-$i", 5, 6_000_000_000L) else null
        val styled = described && brush == Brush.TAPE
        val attrs = if (styled) listOf("future" to "a\u0000è", "tape.pattern" to "V9",
          "future" to "🖊", "tape.pattern" to "WAVES") else emptyList()
        PenStroke("s-$i", brush, random.nextInt(), 3.5f, points, anchor,
          if (styled) TapeStyle(TapePattern.WAVES) else null, attrs)
      }
      val encoded = InkBlocks.encode(strokes)
      assertEquals(if (described) 2 else 1, ByteBuffer.wrap(encoded).int)
      val limit = InkBlocks.Budget(strokes.size, strokes.sumOf { it.points.size })
      val decoded = InkBlocks.decode(encoded, limit)
      assertEquals(strokes, decoded)
      assertEquals(0, limit.strokes)
      assertEquals(0, limit.points)
      assertArrayEquals(encoded, InkBlocks.encode(decoded))
      encoded.fill(0)
      assertEquals(strokes, decoded)
    }
  }

  @Test fun invalidSamplesAreRejectedIncludingDecreasingAndFractionalTimes() {
    val good = floatArrayOf(1f, 2f, 4f, 0f, 0f, 6.284f)
    val invalid = listOf(
      listOf(-10_000_001f, 10_000_001f, Float.NaN),
      listOf(-10_000_001f, 10_000_001f, Float.NaN),
      listOf(-1f, 3f, 4.5f, 16_777_216f, Float.NaN),
      listOf(-Float.MIN_VALUE, 1.0001f),
      listOf(-Float.MIN_VALUE, 1.572f),
      listOf(-6.285f, 6.285f),
    )
    for ((channel, values) in invalid.withIndex()) {
      for (bad in values + listOf(Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY)) {
        val bytes = raw(good, good.copyOf().apply { this[channel] = bad })
        assertThrows("channel $channel, $bad", IllegalArgumentException::class.java) {
          InkBlocks.decode(bytes, budget())
        }
      }
    }
    assertThrows(IllegalArgumentException::class.java) {
      InkBlocks.decode(raw(good.apply { this[2] = -1f }), budget())
    }
  }

  @Test fun theStrokeLimitIsIndependentOfTheWritersBlockTarget() {
    val count = 200_000
    val points = InkPoints.Builder(count).apply {
      repeat(count) { add(it.toFloat(), -1f, it) }
    }.buildOwned()
    val stroke = PenStroke(id = "long", points = points)
    val bytes = InkBlocks.encode(listOf(stroke))
    assertEquals(stroke, InkBlocks.decode(bytes, InkBlocks.Budget(1, count)).single())
    assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(bytes, InkBlocks.Budget(1, count - 1)) }
    for (n in listOf(Int.MIN_VALUE, -1, 0, count + 1, Int.MAX_VALUE)) {
      assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(raw(declared = n), budget()) }
    }
    for (length in listOf(bytes.size - count * 24, bytes.size / 2, bytes.size - 1)) {
      val limit = InkBlocks.Budget(1, count)
      assertThrows(EOFException::class.java) { InkBlocks.decode(bytes.copyOf(length), limit) }
      assertEquals(count, limit.points)
    }
  }

  @Test fun aTruncatedStrokeStillReportsTheFirstInvalidSample() {
    val bad = floatArrayOf(Float.NaN, 0f, 0f, 0f, 0f, 0f)
    val bytes = raw(bad, declared = 200_000)
    assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(bytes, budget()) }
    // The old reader checked integer time immediately, but position only after all six fields.
    assertThrows(EOFException::class.java) { InkBlocks.decode(bytes.copyOf(bytes.size - 12), budget()) }
    bad[2] = .5f
    val partial = raw(bad, declared = 200_000).copyOf(bytes.size - 12)
    assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(partial, budget()) }
  }

  @Test fun truncatedStrokeDoesNotAllocateTheDeclaredArrayOrAccumulateItsPrefix() {
    // JVM unit test only. Account for the decoding thread, excluding preparation of the input.
    val meter = runCatching {
      val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
      val api = Class.forName("com.sun.management.ThreadMXBean")
      check(api.isInstance(bean) && api.getMethod("isThreadAllocatedMemoryEnabled").invoke(bean) == true)
      val read = api.getMethod("getCurrentThreadAllocatedBytes")
      fun currentBytes() = read.invoke(bean) as Long
      check(currentBytes() >= 0)
      ::currentBytes
    }.getOrNull()
    assumeTrue("Optional JVM allocation counter", meter != null)
    val bytes = requireNotNull(meter)
    val half = raw(declared = 200_000) + ByteArray(100_000 * 24)
    fun reject() = assertThrows(EOFException::class.java) { InkBlocks.decode(half, budget()) }
    repeat(3) { reject() }
    val before = bytes()
    reject()
    val allocated = bytes() - before
    // Generous allowance for metadata and the exception, far below even the 2.4 MB prefix.
    assertTrue("allocated $allocated bytes", allocated in 0L..128 * 1024L)
  }

  @Test fun budgetsAreCumulativeAcrossBlocksAndChargeOnlyCompletePointArrays() {
    val points = InkPoints.Builder().apply {
      add(1f, 2f, 0)
      add(3f, 4f, 1)
    }.build()
    val stroke = PenStroke(id = "s", points = points)
    val one = InkBlocks.encode(listOf(stroke))
    val two = InkBlocks.encode(listOf(stroke, stroke.copy(id = "t")))
    val strokes = InkBlocks.Budget(2, 6)
    InkBlocks.decode(one, strokes)
    assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(two, strokes) }
    assertEquals(1, strokes.strokes)
    assertEquals(4, strokes.points)
    val samples = InkBlocks.Budget(3, 5)
    InkBlocks.decode(one, samples)
    assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(two, samples) }
    assertEquals(0, samples.strokes)
    assertEquals(1, samples.points)
  }

  @Test fun truncatedFieldsUnknownVersionsExcessCountsAndTrailingBytesAreRejected() {
    val points = InkPoints.Builder().apply { add(1f, 2f, 0) }.build()
    val stroke = PenStroke("s", Brush.TAPE, points = points, audio = AudioAnchor("part", 0, 7),
      storedAttributes = List(32) { "future" to "$it" })
    val block = InkBlocks.encode(listOf(stroke, stroke.copy(id = "t", storedAttributes = emptyList())))
    assertEquals(stroke, InkBlocks.decode(block, budget()).first())
    for (end in block.indices) {
      assertThrows("prefix $end", EOFException::class.java) { InkBlocks.decode(block.copyOf(end), budget()) }
    }
    val tooMany = InkBlocks.encode(listOf(stroke.copy(storedAttributes = List(33) { "key" to "$it" })))
    for (bad in listOf(block + 1.toByte(), tooMany, block.copyOf().apply { this[3] = 3 },
        block.copyOf().apply { this[7] = 0 }, block.copyOf().apply { this[7] = 129.toByte() })) {
      assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(bad, budget()) }
    }
  }
}
