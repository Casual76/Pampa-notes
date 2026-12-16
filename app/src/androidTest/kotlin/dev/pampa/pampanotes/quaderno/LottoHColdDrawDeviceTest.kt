package dev.pampa.pampanotes.quaderno

import android.graphics.Path
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.ink.ColdTapeCases
import dev.pampa.pampanotes.quaderno.ink.LegacyTapeShape
import dev.pampa.pampanotes.quaderno.ink.TapeShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LottoHColdDrawDeviceTest : LongNoteDeviceBench() {
  @Test fun h01TapeUnionAndPixels() = probe("H01", generate = false) {
    val page = S07.page()
    val tapes = page.strokes.filter { it.brush == Brush.TAPE }
    val hand = ColdTapeCases.handPage(page).strokes.filter { it.brush == Brush.TAPE }
    val shapes = listOf(
      "S07" to tapes.first(), "S07Bottom" to tapes.last(), "handBottom" to hand[55],
      "elbow" to ColdTapeCases.elbow(), "square" to ColdTapeCases.square(), "loop" to ColdTapeCases.loop(),
      "eight" to ColdTapeCases.eight(), "almost" to ColdTapeCases.almostWidth(),
      "almostDense" to ColdTapeCases.almostWidth(8), "sine" to ColdTapeCases.sine(), "bottom" to ColdTapeCases.bottom(),
    ) + listOf(2f, 4f, 6f, 8f, 10f, 16f, 24f).map { "hand" to ColdTapeCases.freehand(it) }
    val straight = mutableListOf<Long>()
    val full = TapeShape(optimize = false)
    val current = TapeShape()
    var run = 0
    for ((sample, tape) in shapes) for (reverse in listOf(false, true)) {
      val stroke = if (reverse) ColdTapeCases.reversed(tape) else tape
      val label = "run=${++run} sample=$sample width=${stroke.width} reverse=$reverse"
      val before = ColdDrawStats()
      val reference = ColdTapeCases.Outline().also { full.build(stroke, it, stats = before) }
      val path = Path()
      val samples = List(if (emulated) 2 else 20) {
        ColdDrawStats().also { current.build(stroke, path, stats = it) }
      }
      val times = samples.map { it.unionNs }
      if (sample.startsWith("S07")) straight.addAll(times)
      val stats = samples.first()
      val compact = sample.startsWith("S07") || sample == "almostDense"
      val historical = sample == "almost" || stroke.width < TapeShape.MIN_WIDTH
      val unions = when {
        compact -> 0
        historical -> 1
        sample == "handBottom" -> 127
        sample == "hand" -> 31
        else -> 3
      }
      report("$label phase=tape inputSegments=${before.inputSegments} emittedSegments=${stats.emittedSegments} " +
        "normalized=${current.normalized} unions=${stats.unions} beforeUnionMs=${before.unionNs / 1e6} " +
        "unionMs=${stats.unionNs / 1e6}")
      summary("sample$run.union", times)
      if (sample == "hand") {
        val fullTimes = List(samples.size) {
          ColdDrawStats().also { full.build(stroke, path, stats = it) }.unionNs
        }
        summary("sample$run.fullUnion", fullTimes)
      }
      assertEquals(stroke.points.size - 1L, before.inputSegments)
      assertEquals(before.inputSegments, stats.inputSegments)
      assertEquals(if (compact) 1L else before.inputSegments, stats.emittedSegments)
      assertEquals(label, unions, stats.unions)
      assertEquals(label, !historical, current.normalized)
      val commands = ColdTapeCases.Outline().also { current.build(stroke, it) }
      val legacy = ColdTapeCases.Outline().also { LegacyTapeShape().build(stroke, it) }
      if (historical) ColdTapeCases.assertSamePath(label, legacy, commands)
      if (compact) ColdTapeCases.assertSamePath(label, reference, commands)
      assertEquals(label, full.contours, current.contours)
      report("$label phase=path equal=${ColdTapeCases.sameCommands(reference, commands)} " +
        "contours=${current.contours} segments=${current.segments} bytes=${commands.bytes.size()}")
      for (zoom in ColdTapeCases.zooms) {
        val diff = ColdTapeCases.compare(reference, commands, zoom)
        report("$label phase=pixels zoom=$zoom changed=${diff.changed} covered=${diff.covered}")
        diff.assertSamePixels("$label zoom=$zoom")
        if (!historical || sample == "almost") ColdTapeCases.assertCoverage(stroke, legacy, commands, zoom)
      }
    }
    val p95 = summary("S07.union", straight)
    if (enforceThresholds) assertTrue("Unione S07 p95 $p95 ms", p95 <= 5.0)
  }

  @Test fun h02FirstBandByContent() = probe("H02") {
    val variants = linkedMapOf<String, (NotePage) -> NotePage>(
      "full" to { p: NotePage -> p },
      "hand" to ColdTapeCases::handPage,
      "handFull" to ColdTapeCases::handPage,
      "noTape" to { p: NotePage -> p.copy(strokes = p.strokes.filterNot { it.brush == Brush.TAPE }) },
      "tapeOnly" to { p: NotePage -> p.copy(strokes = p.strokes.filter { it.brush == Brush.TAPE }, images = emptyList()) },
      "noPhotos" to { p: NotePage -> p.copy(images = emptyList()) },
      "noCrossing" to { p: NotePage -> p.copy(strokes = p.strokes.filterNot { it.id.startsWith("cross-") }) },
    )
    // Tre coppie, invertendo la seconda. Ogni misura riapre il PN con una cache nuova.
    val order = listOf("full", "hand", "handFull", "handFull", "hand", "hand", "handFull",
      "noTape", "tapeOnly", "noPhotos", "noCrossing")
    val firstDraws = mutableMapOf<String, MutableList<Long>>()
    for ((i, key) in order.withIndex()) {
      variantLabel = key
      val stats = ColdDrawStats()
      val times = mutableMapOf<String, Long>()
      openNote(times, stats = stats, variant = variants.getValue(key), optimizeTapes = key != "handFull") {
        times["firstDraw"] = draw()
        times["readyDraw"] = ready(requirePhotos = sheet.page.images.isNotEmpty())
        times["usable"] = readyAtNs - startNs
        assertEquals(sheet.page.strokes.size, stats.indexed)
        assertEquals(if (key == "noTape") 0 else 4, stats.builds[Brush.TAPE.ordinal])
        if (key.startsWith("hand")) {
          assertEquals(1256L, stats.inputSegments)
          assertEquals(stats.inputSegments, stats.emittedSegments)
          assertEquals(if (key == "hand") 236 else 4, stats.unions)
        }
        if (sheet.page.images.isEmpty()) assertEquals(0L, media.photoDecodes)
        if (key == "tapeOnly") assertEquals(0, stats.ordinaryBuilds)
        if (key == "noCrossing") assertEquals(0, stats.longBuilds)
      }
      firstDraws.getOrPut(key) { mutableListOf() }.add(times.getValue("firstDraw"))
      phases(i + 1, stats, times.entries.joinToString(" ") { "${it.key}Ms=${it.value / 1e6}" })
    }
    variantLabel = null
    fun median(key: String): Double {
      val runs = firstDraws.getValue(key)
      assertEquals(3, runs.size)
      summary("$key.firstDraw", runs)
      return runs.sorted()[1] / 1e6
    }
    gain("firstDraw.p50", median("handFull"), median("hand"))
  }

  @Test fun h03OpenToFirstUsableBandByPhase() = openings("H03", observe = true)

  @Test fun h04FiveOffscreenTripsByPhase() = trips("H04", observe = true)
}
