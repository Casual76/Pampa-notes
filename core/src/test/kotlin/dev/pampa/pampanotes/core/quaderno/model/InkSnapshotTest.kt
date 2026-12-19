package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.storage.InkBlocks
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class InkSnapshotTest {
  private fun bytes(points: InkPoints): ByteArray = ByteArrayOutputStream().also {
    DataOutputStream(it).use(points::write)
  }.toByteArray()

  private fun sample(b: InkPoints.Builder, i: Int) {
    b.add(if (i == 0) -0f else i.toFloat(), -i.toFloat(), i * 5,
      if (i % 3 == 0) null else .62f, if (i % 4 == 0) 0f else .3f, if (i % 5 == 0) null else -.4f)
  }

  private fun same(expected: InkPoints, view: InkPoints) {
    assertEquals(expected.size, view.size)
    assertEquals(expected, view)
    assertEquals(view, expected)
    assertEquals(expected.hashCode(), view.hashCode())
    assertArrayEquals(bytes(expected), bytes(view))
    for (i in 0 until expected.size) {
      assertEquals(expected.x(i).toBits(), view.x(i).toBits())
      assertEquals(expected.y(i).toBits(), view.y(i).toBits())
      assertEquals(expected.timeMs(i), view.timeMs(i))
      assertEquals(expected.pressure(i), view.pressure(i))
      assertEquals(expected.tilt(i), view.tilt(i))
      assertEquals(expected.orientation(i), view.orientation(i))
    }
    for (i in listOf(-1, view.size, view.size + 1, Int.MIN_VALUE, Int.MAX_VALUE)) {
      assertThrows(IndexOutOfBoundsException::class.java) { view.x(i) }
      assertThrows(IndexOutOfBoundsException::class.java) { view.y(i) }
      assertThrows(IndexOutOfBoundsException::class.java) { view.timeMs(i) }
      assertThrows(IndexOutOfBoundsException::class.java) { view.pressure(i) }
      assertThrows(IndexOutOfBoundsException::class.java) { view.tilt(i) }
      assertThrows(IndexOutOfBoundsException::class.java) { view.orientation(i) }
    }
    assertEquals(expected, view.compacted())
    assertEquals(expected.translated(.5f, -1.5f), view.translated(.5f, -1.5f))
    assertEquals(expected, view.copyForTail(0).buildOwned())
  }

  @Test fun anEarlierMovingPrefixStaysExactWhileThePenIsStillDown() {
    val builder = InkPoints.Builder(16)
    repeat(8) { sample(builder, it) }
    val expected = builder.build()
    repeat(4) { sample(builder, it + 8) }
    val moving = builder.snapshot(8)
    assertThrows(IllegalArgumentException::class.java) { builder.snapshot(0) }
    assertThrows(IllegalArgumentException::class.java) { builder.snapshot(13) }
    assertThrows(IndexOutOfBoundsException::class.java) { moving.x(8) }
    same(expected, moving)
    repeat(64) { sample(builder, it + 12) }
    same(expected, moving)
    assertEquals(76, builder.snapshot().size)
  }

  @Test fun appendingGrowingAndReusingTheBuilderNeverChangeAPublishedFrame() {
    val builder = InkPoints.Builder(8)
    assertThrows(IllegalArgumentException::class.java) { builder.snapshot() }
    val expected = InkPoints.Builder()
    val frames = mutableListOf<Pair<InkPoints, InkPoints>>()
    repeat(1024) { i ->
      sample(expected, i)
      sample(builder, i)
      if (i in listOf(0, 3, 7, 8, 24, 30, 32, 63, 128, 512, 1000, 1023)) {
        frames += expected.build() to builder.snapshot()
      }
    }
    val last = builder.buildOwned()
    assertSame(last, last.compacted())
    repeat(100) { builder.add(0f, 0f, 0) }
    for ((reference, frame) in frames) same(reference, frame)
    same(expected.build(), last)
    assertNotEquals(frames.first().second, InkPoints.Builder(1).apply { add(0f, -0f, 0, tilt = 0f) }.build())
  }

  @Test fun onlyTheRequestedTailAppearsInTheOverlayEvenAfterTheBuilderGrows() {
    val random = Random(395L)
    repeat(40) {
      val n = random.nextInt(1, 200)
      val m = random.nextInt(1, 8)
      val builder = InkPoints.Builder(n + 50)
      repeat(n) { i -> sample(builder, i) }
      val base = builder.snapshot()
      val tail = InkPoints.Builder()
      repeat(m) { i -> sample(tail, n + i) }
      val composite = base.withTail(tail.snapshot())
      tail.add(0f, 0f, 9999)
      repeat(70) { builder.add(0f, 0f, 9999) }
      val expected = InkPoints.Builder()
      repeat(n) { i -> sample(expected, i) }
      same(expected.build(), base)
      repeat(m) { i -> sample(expected, n + i) }
      same(expected.build(), composite)
      val last = InkPoints.Builder().apply { sample(this, n + m) }.snapshot()
      sample(expected, n + m)
      same(expected.build(), composite.withTail(last))
    }
  }

  @Test fun timestampsAndCapacityApplyToTheCombinedSamples() {
    val b = InkPoints.Builder(InkPoints.MAX_POINTS)
    repeat(InkPoints.MAX_POINTS - 1) { b.add(1f, 2f, 9) }
    val frame = b.snapshot()
    val last = InkPoints.Builder().apply { add(3f, 4f, 9) }.build()
    val final = frame.withTail(last)
    b.add(6f, 7f, 10)
    assertEquals(InkPoints.MAX_POINTS, final.size)
    assertEquals(3f, final.x(final.size - 1), 0f)
    assertThrows(IllegalArgumentException::class.java) { final.withTail(last) }
    assertThrows(IllegalArgumentException::class.java) {
      frame.withTail(InkPoints.Builder().apply { add(1f, 2f, 8) }.build())
    }
    val original = PenStroke(id = "s", points = frame)
    val raw = InkBlocks.encode(listOf(original))
    val reopened = InkBlocks.decode(raw, InkBlocks.Budget(1, frame.size)).single()
    assertEquals(original, reopened)
    assertEquals(1f, reopened.points.x(frame.size - 1), 0f)
  }

  @Test fun aReaderCanKeepAnOlderFrameDuringTheNextAppend() {
    val b = InkPoints.Builder(4096)
    repeat(20) { sample(b, it) }
    val frame = b.snapshot()
    val stable = bytes(b.build())
    val ready = CountDownLatch(1)
    val check = FutureTask {
      ready.countDown()
      repeat(200) { assertArrayEquals(stable, bytes(frame)) }
      true
    }
    Thread(check, "ink-frame-test").run { isDaemon = true; start() }
    assertTrue(ready.await(5, TimeUnit.SECONDS))
    for (i in 20..20_000) sample(b, i)
    assertTrue(check.get(10, TimeUnit.SECONDS))
    assertArrayEquals(stable, bytes(frame))
  }

  @Test fun recognitionCanSkipSeveralRestsWithoutChangingAnyPublishedSamples() {
    val b = InkPoints.Builder()
    repeat(200) { sample(b, it) }
    val complete = b.snapshot()
    val fixed = bytes(complete)
    val pauses = mutableListOf(4..8, 11..15, 16..18, 42..61, 93..100)
    val partial = b.snapshot(120, pauses)
    val reference = InkPoints.Builder()
    for (i in 0 until 120) if (pauses.none { i in it }) sample(reference, i)
    pauses.clear()
    for (i in 200 until 1000) sample(b, i)
    same(reference.build(), partial)
    assertArrayEquals(fixed, bytes(complete))
    same(b.snapshot(3).compacted(), b.snapshot(18, listOf(3..17)))
    for (bad in listOf(listOf(0..8), listOf(8..20), listOf(7..6), listOf(4..8, 8..9), listOf(8..9, 2..4))) {
      assertThrows(IllegalArgumentException::class.java) { b.snapshot(20, bad) }
    }
  }
}
