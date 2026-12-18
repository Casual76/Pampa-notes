package dev.pampa.pampanotes.quaderno

import android.graphics.Path
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.ink.TapePlacement
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.ink.ColdTapeCases
import dev.pampa.pampanotes.quaderno.ink.LegacyTapeShape
import dev.pampa.pampanotes.quaderno.ink.TapeShape
import kotlin.system.measureNanoTime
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
      "S07" to tapes.first(), "S07Bottom" to tapes.last(),
      "S07Vertical" to ColdTapeCases.vertical(tapes.first()),
      "S07BottomVertical" to ColdTapeCases.vertical(tapes.last()),
      "S07Erased" to ColdTapeCases.erasedTail(tapes.single { it.id == "s07-5432" }, vertical = false, cut = .9375),
      "nearMinimum" to ColdTapeCases.nearMinimum(),
      "startSensitiveErased" to ColdTapeCases.startSensitive().first(),
      "startSensitiveEven" to ColdTapeCases.startSensitive().last(),
      "hand" to hand.first(), "handBottom" to hand[55], "hand" to hand[4], "hand" to hand[5],
      // Angoli, giri chiusi e fori: qui il contorno del Lotto I sostituisce la UNION di Skia.
      "elbow" to ColdTapeCases.elbow(), "square" to ColdTapeCases.square(), "loop" to ColdTapeCases.loop(),
      "eight" to ColdTapeCases.eight(), "sine" to ColdTapeCases.sine(), "bottom" to ColdTapeCases.bottom(),
    )
    val straight = setOf("S07", "S07Bottom", "S07Vertical", "S07BottomVertical", "S07Erased", "nearMinimum",
      "startSensitiveErased", "startSensitiveEven")
    val legacy = LegacyTapeShape()
    val current = TapeShape()
    for ((run, sample) in shapes.flatMap { (name, tape) -> listOf(false, true).map { Triple(name, tape, it) } }.withIndex()) {
      val (name, tape, reverse) = sample
      val stroke = if (reverse) ColdTapeCases.reversed(tape) else tape
      val label = "run=${run + 1} sample=$name id=${stroke.id} reverse=$reverse"
      val before = mutableListOf<Long>()
      val after = mutableListOf<ColdDrawStats>()
      val path = Path()
      fun old() { before += measureNanoTime { legacy.build(stroke, path) } }
      repeat(if (emulated) 2 else 20) { i ->
        if (i % 2 == 0) old()
        after += ColdDrawStats().also { current.build(stroke, path, stats = it) }
        if (i % 2 != 0) old()
      }
      val stats = after.first()
      report("$label phase=tape inputSegments=${stats.inputSegments} emittedSegments=${stats.emittedSegments} unions=${stats.unions}")
      summary("sample${run + 1}.legacy.geometry", before)
      summary("sample${run + 1}.current.geometry", after.map { it.geometryNs[Brush.TAPE.ordinal] })
      summary("sample${run + 1}.current.union", after.map { it.unionNs })
      assertEquals(label, stroke.points.size - 1L, stats.inputSegments)
      assertTrue(label, stats.emittedSegments in 1..stats.inputSegments)
      if (name in straight) assertEquals(label, 1L, stats.emittedSegments)
      val reference = Path().also { legacy.build(stroke, it) }
      current.build(stroke, path)
      for (zoom in ColdTapeCases.zooms) with(ColdTapeCases.coverage(stroke, reference, path, zoom)) {
        report("$label phase=pixels zoom=$zoom legacyAlpha=$oldArea currentAlpha=$newArea areaDelta=$areaDelta " +
          "sweep=$sweepPixels missedLegacy=$missedLegacy missedSweep=$missedSweep " +
          "legacyShortfall=$legacyShortfall shortfall=$shortfall far=$far")
        val limit = when (name) {
          "hand", "handBottom" -> ColdTapeCases.HAND_AREA
          "square", "loop" -> ColdTapeCases.RING_AREA
          else -> 1.0
        }
        assertCovers("$label zoom=$zoom", ColdTapeCases.areaLimit(zoom, limit))
      }
    }
  }

  @Test fun h02FirstBandByContent() = probe("H02") {
    val variants = linkedMapOf<String, (NotePage) -> NotePage>(
      "full" to { p: NotePage -> p },
      "hand" to ColdTapeCases::handPage,
      "handPlaced" to { page: NotePage ->
        val hand = ColdTapeCases.handPage(page)
        hand.copy(strokes = hand.strokes.map { stroke ->
          if (stroke.brush == Brush.TAPE) stroke.copy(points = TapePlacement.smooth(stroke.points, stroke.width))
          else stroke
        })
      },
      "noTape" to { p: NotePage -> p.copy(strokes = p.strokes.filterNot { it.brush == Brush.TAPE }) },
      "tapeOnly" to { p: NotePage -> p.copy(strokes = p.strokes.filter { it.brush == Brush.TAPE }, images = emptyList()) },
      "noPhotos" to { p: NotePage -> p.copy(images = emptyList()) },
      "noCrossing" to { p: NotePage -> p.copy(strokes = p.strokes.filterNot { it.id.startsWith("cross-") }) },
    )
    // Ogni misura riapre il PN con una cache nuova. Tre giri a mano libera, per una mediana.
    val order = listOf("full", "hand", "hand", "hand", "handPlaced", "noTape", "tapeOnly", "noPhotos", "noCrossing")
    val firstDraws = mutableMapOf<String, MutableList<Long>>()
    for ((i, key) in order.withIndex()) {
      variantLabel = key
      val stats = ColdDrawStats()
      val times = mutableMapOf<String, Long>()
      openNote(times, stats = stats, variant = variants.getValue(key)) {
        times["firstDraw"] = draw()
        times["readyDraw"] = ready(requirePhotos = sheet.page.images.isNotEmpty())
        times["usable"] = readyAtNs - startNs
        assertEquals(sheet.page.strokes.size, stats.indexed)
        assertEquals(if (key == "noTape") 0 else 4, stats.builds[Brush.TAPE.ordinal])
        if (key.startsWith("hand")) {
          // Dopo smooth restano sette punti per ciascuno dei quattro nastri visibili.
          assertEquals(if (key == "handPlaced") 24L else 1256L, stats.inputSegments)
          assertTrue(stats.emittedSegments in 4..stats.inputSegments)
        } else if (key != "noTape") {
          assertEquals(484L, stats.inputSegments)
          assertEquals(4L, stats.emittedSegments)
          assertEquals(0, stats.unions)
        }
        if (sheet.page.images.isEmpty()) assertEquals(0L, media.photoDecodes)
        if (key == "tapeOnly") assertEquals(0, stats.ordinaryBuilds)
        if (key == "noCrossing") assertEquals(0, stats.longBuilds)
      }
      firstDraws.getOrPut(key) { mutableListOf() }.add(times.getValue("firstDraw"))
      phases(i + 1, stats, times.entries.joinToString(" ") { "${it.key}Ms=${it.value / 1e6}" })
    }
    variantLabel = null
    summary("hand.firstDraw", firstDraws.getValue("hand"))
  }

  @Test fun h03OpenToFirstUsableBandByPhase() = openings("H03", observe = true)

  @Test fun h04FiveOffscreenTripsByPhase() = trips("H04", observe = true)
}
