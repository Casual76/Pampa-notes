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
import org.junit.Assert.assertEquals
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
      // Senza deroga: contro la G vera di questo dispositivo vale il limite fisso dell'1%.
      "startSensitiveErased" to ColdTapeCases.startSensitive().first(),
      "startSensitiveEven" to ColdTapeCases.startSensitive().last(),
      "hand" to hand.first(), "handBottom" to hand[55], "hand" to hand[4], "hand" to hand[5],
    )
    val full = TapeShape(optimize = false)
    val current = TapeShape()
    var run = 0
    for ((sample, tape) in shapes) for (reverse in listOf(false, true)) {
      val stroke = if (reverse) ColdTapeCases.reversed(tape) else tape
      val label = "run=${++run} sample=$sample id=${stroke.id} reverse=$reverse"
      val rectangle = !sample.startsWith("hand")
      val before = mutableListOf<ColdDrawStats>()
      val after = mutableListOf<ColdDrawStats>()
      val path = Path()
      fun measure(shape: TapeShape) = ColdDrawStats().also { shape.build(stroke, path, stats = it) }
      repeat(if (emulated) 2 else 20) { i ->
        if (i % 2 == 0) before += measure(full)
        after += measure(current)
        if (i % 2 != 0) before += measure(full)
      }
      val stats = after.first()
      report("$label phase=tape inputSegments=${stats.inputSegments} emittedSegments=${stats.emittedSegments} " +
        "beforeUnions=${before.first().unions} unions=${stats.unions}")
      for ((key, series) in listOf("legacy" to before, "current" to after)) {
        summary("sample$run.$key.geometry", series.map { it.geometryNs[Brush.TAPE.ordinal] })
        summary("sample$run.$key.union", series.map { it.unionNs })
      }
      assertEquals(label, stroke.points.size - 1L, stats.inputSegments)
      assertEquals(label, if (rectangle) 1L else stats.inputSegments, stats.emittedSegments)
      assertEquals(label, 1, before.first().unions)
      assertEquals(label, if (rectangle) 0 else 1, stats.unions)
      val legacy = ColdTapeCases.Outline().also { LegacyTapeShape().build(stroke, it) }
      val baseline = ColdTapeCases.Outline().also { full.build(stroke, it) }
      ColdTapeCases.assertSamePath(label, legacy, baseline)
      val commands = ColdTapeCases.Outline().also { current.build(stroke, it) }
      if (!rectangle) ColdTapeCases.assertSamePath(label, legacy, commands)
      // La partenza del contorno imita la UNION di Skia misurata su Robolectric (SDK 34):
      // sul dispositivo si registra se coincide anche qui, i criteri sotto restano quelli che contano.
      val identical = legacy.identicalTo(commands)
      report("$label phase=commands identicalToLegacy=$identical")
      for (zoom in ColdTapeCases.zooms) {
        val coverage = ColdTapeCases.coverage(stroke, legacy, commands, zoom)
        with(coverage) {
          report("$label phase=pixels zoom=$zoom legacyAlpha=$oldArea currentAlpha=$newArea " +
            "sweep=$sweepPixels missedLegacy=$missedLegacy missedSweep=$missedSweep " +
            "uncovered=$uncovered missedAlpha=$missedAlpha far=$far lostOpaque=$lostOpaque")
          if (rectangle) assertRectangle("$label zoom=$zoom", identicalToLegacy = identical)
        }
      }
    }
  }

  @Test fun h02FirstBandByContent() = probe("H02") {
    val variants = linkedMapOf<String, (NotePage) -> NotePage>(
      "full" to { p: NotePage -> p },
      "hand" to ColdTapeCases::handPage,
      "handFull" to ColdTapeCases::handPage,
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
    // Tre coppie, invertendo la seconda. Ogni misura riapre il PN con una cache nuova.
    val order = listOf("full", "hand", "handFull", "handFull", "hand", "hand", "handFull",
      "handPlaced", "noTape", "tapeOnly", "noPhotos", "noCrossing")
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
          // Dopo smooth restano sette punti per ciascuno dei quattro nastri visibili.
          assertEquals(if (key == "handPlaced") 24L else 1256L, stats.inputSegments)
          assertEquals(stats.inputSegments, stats.emittedSegments)
          assertEquals(4, stats.unions)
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
