package dev.pampa.pampanotes.quaderno.migration

import androidx.compose.ui.graphics.Color
import dev.antigravity.fluidengine.ink.FluidInkCodec
import dev.antigravity.fluidengine.ink.FluidInkInput
import dev.antigravity.fluidengine.ink.FluidInkPointsBuilder
import dev.antigravity.fluidengine.ink.FluidInkShapeKind
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.antigravity.fluidengine.ink.FluidInkTool
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

class LegacyInkCodecTest {
  @get:Rule val folder = TemporaryFolder()
  private val file get() = File(folder.root, "snapshot.ink")

  // Handwritten v1 records let these tests supply values that the R36 builder would already have changed.
  private fun drawing(count: Int = 1, version: Int = 1, body: DataOutputStream.() -> Unit = { record() }) {
    file.outputStream().buffered().use { output ->
      val header = DataOutputStream(output)
      header.writeInt(0x46494e4b)
      header.writeShort(version)
      val deflater = Deflater(Deflater.BEST_SPEED)
      try {
        DataOutputStream(DeflaterOutputStream(output, deflater).buffered()).use {
          it.writeInt(count)
          it.body()
        }
      } finally {
        deflater.end()
      }
    }
  }

  private fun DataOutputStream.record(
    id: Long = 1L, tool: Int = 1, size: Float = 2f, input: Int = 3, shape: Int = 0, flags: Int = 0,
    count: Int = 1, samples: DataOutputStream.() -> Unit = {
      repeat(count) { point(18.5f, 60f, it.toFloat()) }
    },
  ) {
    writeLong(id)
    writeShort(tool)
    writeInt(0x8f4164aa.toInt())
    writeFloat(size)
    writeByte(input)
    writeByte(shape)
    writeByte(flags)
    writeInt(count)
    samples()
  }

  private fun DataOutputStream.point(x: Float, y: Float, time: Float) {
    writeFloat(x)
    writeFloat(y)
    writeFloat(time)
  }

  @Test fun realCodecKeepsOrderStylesFractionsAndEveryCombinationOfSensors() {
    val strokes = List(8) { flags ->
      val points = FluidInkPointsBuilder().apply {
        for (i in 0..2) add(31.5f + i, 20.25f, if (i == 0) 0f else 3.125f,
          if (flags and 1 != 0) i / 2f else -1f,
          if (flags and 2 != 0) i * 0.5f else -1f,
          if (flags and 4 != 0) i * 3f else -1f)
      }.build()
      FluidInkStroke(99L - flags, FluidInkTool.inking[flags % 4], Color(0x91426371), 2.25f, points,
        FluidInkInput.fromId(flags % 5), FluidInkShapeKind.fromId(flags))
    }
    val original = FluidInkCodec.encode(strokes)
    file.writeBytes(original)
    val back = checkNotNull(readLegacyInk(file))
    assertArrayEquals(original, FluidInkCodec.encode(back))
    assertArrayEquals(original, file.readBytes())
  }

  @Test fun missingEmptyOrNonV1SnapshotsNeverYieldStrokes() {
    assertNull(readLegacyInk(file))
    file.writeBytes(byteArrayOf())
    assertNull(readLegacyInk(file))
    drawing(count = 0) {}
    assertNull(readLegacyInk(file))
    for (version in listOf(0, 2, 0xffff)) {
      drawing(version = version)
      assertNull(readLegacyInk(file))
    }
    drawing()
    val badMagic = file.readBytes().apply { this[0] = 0 }
    file.writeBytes(badMagic)
    assertNull(readLegacyInk(file))
  }

  @Test fun requiresExactlyOneCompleteZlibStreamAndAnExactRecordBoundary() {
    drawing()
    val bytes = file.readBytes()
    assertEquals(1, checkNotNull(readLegacyInk(file)).size)
    for (length in listOf(1, 5, 6, 8, bytes.size / 2, bytes.size - 4, bytes.size - 1)) {
      file.writeBytes(bytes.copyOf(length))
      assertNull("length $length", readLegacyInk(file))
    }
    file.writeBytes(bytes.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
    assertNull(readLegacyInk(file))
    file.writeBytes(bytes + 0.toByte())
    assertNull(readLegacyInk(file))
    file.writeBytes(bytes + bytes.copyOfRange(6, bytes.size))
    assertNull(readLegacyInk(file))
    drawing { record(); writeByte(0) }
    assertNull(readLegacyInk(file))
    drawing { record(count = 2) { point(20f, 40f, 0f) } }
    assertNull(readLegacyInk(file))
    drawing(count = 2) { record() }
    assertNull(readLegacyInk(file))
  }

  private fun rejectAfterValidRecord(bad: DataOutputStream.() -> Unit) {
    drawing(count = 2) {
      record(id = 12L)
      bad()
    }
    assertNull(readLegacyInk(file))
  }

  @Test fun rejectsFallbacksReservedBitsAndSkippedStrokesEvenAfterValidInk() {
    for (tool in listOf(0, 5, 99, 101, 102, 0xffff)) rejectAfterValidRecord { record(tool = tool) }
    for (input in listOf(5, 255)) rejectAfterValidRecord { record(input = input) }
    for (shape in listOf(8, 255)) rejectAfterValidRecord { record(shape = shape) }
    for (flags in listOf(8, 128)) rejectAfterValidRecord { record(flags = flags) }
    for (size in listOf(-1f, 0f, Float.NaN, Float.POSITIVE_INFINITY)) rejectAfterValidRecord { record(size = size) }
    rejectAfterValidRecord { record(count = 0) }
  }

  @Test fun rejectsDroppedSamplesAndAdjustedTimes() {
    for (lastTime in listOf(1f, 2f)) rejectAfterValidRecord {
      record(count = 2) {
        point(20f, 40f, 2f)
        point(if (lastTime == 2f) 20f else 25f, 40f, lastTime)
      }
    }
    rejectAfterValidRecord { record { point(20f, 40f, -1f) } }
    for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
      rejectAfterValidRecord { record(count = 2) { point(20f, 40f, 0f); point(bad, 40f, 1f) } }
      rejectAfterValidRecord { record { point(20f, bad, 0f) } }
      rejectAfterValidRecord { record { point(20f, 40f, bad) } }
    }
  }

  @Test fun rejectsMissingClampedAndNonFiniteSensorsIncludingCanonicalNaN() {
    for (flag in listOf(1, 2, 4)) {
      for (invalid in listOf(-1f, 7f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN)) {
        rejectAfterValidRecord {
          record(flags = flag, count = 2) {
            point(20f, 40f, 0f)
            writeFloat(0.5f)
            point(21f, 41f, 1f)
            writeFloat(invalid)
          }
        }
      }
      rejectAfterValidRecord { record(flags = flag) { point(20f, 40f, 0f); writeFloat(-1f) } }
    }
  }

  @Test fun boundsDiskAndDeclaredCountsBeforeBuildingPoints() {
    drawing()
    RandomAccessFile(file, "rw").use { it.setLength(32L * 1024 * 1024 + 1) }
    assertNull(readLegacyInk(file))
    for (count in listOf(-1, 100_001, Int.MAX_VALUE)) {
      drawing(count) {}
      assertNull(readLegacyInk(file))
    }
    for (count in listOf(-1, 1_000_001, Int.MAX_VALUE)) rejectAfterValidRecord { record(count = count) {} }
    drawing { record(count = 200_001) }
    assertNull(readLegacyInk(file))
  }

  // A small heap makes the budget the only thing that can reject these drawings: R36's own caps and a short file
  // would never trip here, and the default heap accepts the same bytes.
  private val smallHeap = 2048L * 40

  @Test fun allowsTheStrokeBudgetButNeverOneMoreDot() {
    val limit = (smallHeap / 2048).toInt()
    fun dots(count: Int) = drawing(count) { repeat(count) { record(id = it + 1L) } }
    dots(limit)
    assertEquals(limit, checkNotNull(readLegacyInk(file, smallHeap)).size)
    dots(limit + 1)
    assertNull(readLegacyInk(file, smallHeap))
    assertEquals(limit + 1, checkNotNull(readLegacyInk(file)).size)
  }

  @Test fun allowsThePointBudgetButNeverAnExtraPointAcrossStrokes() {
    val limit = (smallHeap / 128).toInt()
    fun writePoints(total: Int) = drawing(2) {
      record(id = 1L, count = limit / 2)
      record(id = 2L, count = total - limit / 2)
    }
    writePoints(limit)
    assertEquals(limit, checkNotNull(readLegacyInk(file, smallHeap)).sumOf { it.points.size })
    writePoints(limit + 1)
    assertNull(readLegacyInk(file, smallHeap))
    assertEquals(limit + 1, checkNotNull(readLegacyInk(file)).sumOf { it.points.size })
  }

  @Test fun cancellationDuringALongStrokeAndRevocationPropagateUnchanged() {
    drawing { record(count = 32_000) }
    for (stop in listOf(CancellationException("stop"), SecurityException("revoked"))) {
      var checks = 0
      val thrown = assertThrows(stop.javaClass) {
        readLegacyInk(file) { if (++checks == 10) throw stop }
      }
      assertSame(stop, thrown)
    }
  }
}
