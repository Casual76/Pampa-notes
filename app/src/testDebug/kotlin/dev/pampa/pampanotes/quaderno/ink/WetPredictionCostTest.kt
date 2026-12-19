package dev.pampa.pampanotes.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class WetPredictionCostTest {
  @Volatile private var preview: WetStroke? = null

  @Test fun changingTheTwoPredictedSamplesDoesNotRecopyThousandsOfRealOnes() {
    // The host counter is optional. The Android SDK stubs do not contain the JDK management packages.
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
    val p = InkPoints.Builder(8192).apply {
      repeat(8192) { add(100f + it / 16f, 20f, it * 4, .5f) }
    }.buildOwned()
    val stroke = PenStroke(id = "s", points = p)
    val tips = listOf(WetStroke.Tip(613f, 21f, 4, .5f), WetStroke.Tip(614f, 22f, 8, .6f))
    repeat(12) { preview = WetStroke.of(stroke, 0, tips) }
    val start = bytes()
    repeat(64) { preview = WetStroke.of(stroke, 0, tips) }
    val allocated = bytes() - start
    assertEquals(8194, preview!!.stroke.points.size)
    assertSame(stroke, preview!!.committed())
    // Two full copies already exceed the allowance for all 64 frames.
    assertTrue("allocated=$allocated", allocated in 0L..300_000L)
  }
}
