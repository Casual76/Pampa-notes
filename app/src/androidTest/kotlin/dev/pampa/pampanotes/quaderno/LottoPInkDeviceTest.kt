package dev.pampa.pampanotes.quaderno

import android.os.Debug
import android.os.Trace
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.WetStroke
import org.junit.Assert.*
import org.junit.Test

/** P01 measures sample preparation, separately from rendering a real window. */
class LottoPInkDeviceTest : LongNoteDeviceBench() {
  @Volatile private var preview: PenStroke? = null

  @Test fun p01PrepareTheSameStrokeWithAndWithoutCopies() = probe("P01", generate = false) {
    val count = if (emulated) 2048 else 4096
    val pairs = if (emulated) 2 else 5
    val tips = listOf(WetStroke.Tip(880f, 60f, 4, .55f), WetStroke.Tip(881f, 59f, 8, .57f))
    val source = PenStroke(id = "p01", brush = Brush.FOUNTAIN,
      points = InkPoints.Builder(1).apply { add(1f, 1f, 0) }.buildOwned())
    fun draw(samples: Int, copy: Boolean): InkPoints {
      val points = InkPoints.Builder()
      for (i in 0 until samples) {
        points.add(i * .05f, 20f + (i % 40) / 4f, i * 4, .54f, .32f, -.4f)
        if ((i + 1) % 4 != 0) continue
        val live = source.copy(points = if (copy) points.build() else points.snapshot())
        preview = if (copy) {
          // Control: recopy the real samples, then append the same two predicted ones.
          val combined = live.points.copyForTail(tips.size)
          for (tip in tips) combined.add(tip.x, tip.y, i * 4 + tip.afterMs, tip.pressure, .32f, -.4f)
          live.copy(points = combined.buildOwned())
        } else {
          WetStroke.of(live, 1, tips).stroke
        }
      }
      return points.buildOwned()
    }
    fun allocated() = Debug.getRuntimeStat("art.gc.bytes-allocated")?.toLongOrNull()
    val cpu = listOf(PerfSeries(pairs), PerfSeries(pairs))
    try {
      draw(128, true)
      draw(128, false)
      repeat(pairs) { pair ->
        var reference: InkPoints? = null
        var control: PenStroke? = null
        for (i in 0..1) {
          val index = (i + pair) % 2
          val copy = index == 0
          val mode = if (copy) "copies" else "snapshot"
          val before = allocated()
          Trace.beginSection("Quaderno.P01.$mode")
          val start = Debug.threadCpuTimeNanos()
          val p = try { draw(count, copy) } finally { Trace.endSection() }
          val used = Debug.threadCpuTimeNanos() - start
          val after = allocated()
          val bytes = if (before != null && after != null && after >= before) after - before else -1L
          cpu[index].record(used)
          val drawn = checkNotNull(preview)
          assertEquals(count + 2, drawn.points.size)
          assertEquals(count, p.size)
          assertEquals(881f, drawn.points.x(count + 1), 0f)
          assertEquals((count - 1) * .05f, p.x(count - 1), 0f)
          if (i == 0) {
            reference = p
            control = drawn
          } else {
            assertEquals(reference, p)
            assertEquals(control, drawn)
          }
          report("phase=samples pair=$pair mode=$mode samples=$count updates=${count / 4} " +
            "threadCpuMs=${used / 1e6} processAllocatedBytes=$bytes")
        }
      }
      for ((mode, samples) in listOf("copies", "snapshot").zip(cpu)) {
        val summary = samples.summary()
        assertEquals(pairs.toLong(), summary.count)
        report("phase=summary mode=$mode count=${summary.count} threadCpuP50Ms=${summary.p50Ms}")
      }
    } finally { preview = null }
  }
}
