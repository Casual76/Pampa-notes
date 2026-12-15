package dev.pampa.pampanotes.quaderno

import android.graphics.Path
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.ink.ColdTapeCases
import dev.pampa.pampanotes.quaderno.ink.TapeShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LottoHColdDrawDeviceTest : LongNoteDeviceBench() {
  @Test fun h01TapeUnionAndPixels() = probe("H01", generate = false) {
    val first = S07.page().strokes.first { it.brush == Brush.TAPE }
    val shapes = listOf(first, ColdTapeCases.freehand(16f), ColdTapeCases.freehand(24f))
    val straight = mutableListOf<Long>()
    val old = TapeShape(optimize = false)
    val current = TapeShape()
    var run = 0
    for (tape in shapes) for (reverse in listOf(false, true)) {
      val stroke = if (reverse) ColdTapeCases.reversed(tape) else tape
      val exact = tape === first
      val label = "run=${++run} sample=${if (exact) "S07" else "hand"} width=${stroke.width} reverse=$reverse"
      val before = ColdDrawStats()
      val reference = Path().also { old.build(stroke, it, stats = before) }
      val path = Path()
      val samples = List(if (emulated) 2 else 20) {
        ColdDrawStats().also { current.build(stroke, path, stats = it) }
      }
      val times = samples.map { it.unionNs }
      if (exact) straight.addAll(times)
      val stats = samples.first()
      report("$label phase=tape inputSegments=${before.inputSegments} emittedSegments=${stats.emittedSegments} " +
        "unions=${stats.unions} beforeUnionMs=${before.unionNs / 1e6} unionMs=${stats.unionNs / 1e6}")
      summary("sample$run.union", times)
      assertEquals(if (exact) 121L else 239L, before.inputSegments)
      assertEquals(before.inputSegments, stats.inputSegments)
      assertEquals(if (exact) 3L else 239L, stats.emittedSegments)
      assertEquals(if (exact) 1 else 31, stats.unions)
      for (zoom in ColdTapeCases.zooms) {
        val diff = ColdTapeCases.compare(reference, path, zoom)
        report("$label phase=pixels zoom=$zoom changed=${diff.changed} covered=${diff.covered} far=${diff.far}")
        diff.check("$label zoom=$zoom", exact)
      }
    }
    val p95 = summary("S07.union", straight)
    if (enforceThresholds) assertTrue("Unione S07 p95 $p95 ms", p95 <= 5.0)
  }

  @Test fun h02FirstBandByContent() = probe("H02") {
    val variants = linkedMapOf<String, (NotePage) -> NotePage>(
      "full" to { p: NotePage -> p },
      "noTape" to { p: NotePage -> p.copy(strokes = p.strokes.filterNot { it.brush == Brush.TAPE }) },
      "tapeOnly" to { p: NotePage -> p.copy(strokes = p.strokes.filter { it.brush == Brush.TAPE }, images = emptyList()) },
      "noPhotos" to { p: NotePage -> p.copy(images = emptyList()) },
      "noCrossing" to { p: NotePage -> p.copy(strokes = p.strokes.filterNot { it.id.startsWith("cross-") }) },
    )
    for ((i, entry) in variants.entries.withIndex()) {
      val stats = ColdDrawStats()
      val times = mutableMapOf<String, Long>()
      openNote(times, stats = stats, variant = entry.value) {
        times["firstDraw"] = draw()
        times["readyDraw"] = ready(requirePhotos = sheet.page.images.isNotEmpty())
        times["usable"] = readyAtNs - startNs
        assertEquals(sheet.page.strokes.size, stats.indexed)
        assertEquals(if (entry.key == "noTape") 0 else 4, stats.builds[Brush.TAPE.ordinal])
        if (sheet.page.images.isEmpty()) assertEquals(0L, media.photoDecodes)
        if (entry.key == "tapeOnly") assertEquals(0, stats.ordinaryBuilds)
        if (entry.key == "noCrossing") assertEquals(0, stats.longBuilds)
      }
      phases(i + 1, stats, "variant=${entry.key} " + times.entries.joinToString(" ") { "${it.key}Ms=${it.value / 1e6}" })
    }
  }

  @Test fun h03OpenToFirstUsableBandByPhase() = openings("H03", observe = true)

  @Test fun h04FiveOffscreenTripsByPhase() = trips("H04", observe = true)
}
