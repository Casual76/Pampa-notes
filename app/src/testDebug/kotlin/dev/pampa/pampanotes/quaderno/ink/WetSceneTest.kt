package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** D40 · Il disegno dello strato bagnato su una bitmap, come lo farebbe il thread di graphics-core. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WetSceneTest {
  private val scene = WetScene(WetLatency())
  private val pixels = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
  private val canvas = Canvas(pixels)
  private val frame = WetFrame(Matrix(), RectF(0f, 0f, 400f, 300f), false, emptyList())
  private var seq = 0L

  private fun line(id: String, y: Float, width: Float, from: Float, to: Float, count: Int = 20) =
    PenStroke(id, Brush.MONOLINE, width = width, points = InkPoints.Builder().apply {
      for (i in 0 until count) add(from + (to - from) * i / (count - 1), y, i * 4, .5f)
    }.build())

  private fun send(kind: Int, stroke: PenStroke, generation: Int = 1) {
    val wet = WetStroke.of(stroke, generation, emptyList())
    // Come SheetWetInk: un disegno legge il tratto in corso dalla scena, solo la fine lo porta nel gettone.
    if (kind == WetToken.DRAW) scene.latest = wet
    val token = WetToken(kind, wet.takeIf { kind == WetToken.FINISH }, frame, 0L, System.nanoTime())
    token.seq = ++seq
    if (kind == WetToken.DRAW) scene.newest = token.seq
    scene.draw(canvas, token)
    scene.presented()
  }

  // Revisione 3: i tratti finiti sullo strato non si ritassellano a ogni punto del tratto nuovo.
  @Test fun heldStrokesKeepTheirGeometryWhileANewStrokeCrossesThem() {
    send(WetToken.FINISH, line("a", 100f, 3f, 20f, 380f))
    send(WetToken.FINISH, line("b", 140f, 3f, 20f, 380f))
    val before = scene.geometryBuilds
    for (n in 4..8) {
      val crossing = PenStroke("c", Brush.MONOLINE, width = 3f, points = InkPoints.Builder().apply {
        for (i in 0 until n) add(200f + i, 60f + i * 25f, i * 4, .5f)
      }.build())
      send(WetToken.DRAW, crossing)
    }
    // Solo il tratto in corso: uno per disegno.
    assertTrue("geometrie costruite: ${scene.geometryBuilds - before}", scene.geometryBuilds - before <= 5)
  }

  // Revisione 7: l'area pulita (allargata di qualche pixel) ridisegna anche un tratto sottile che la sfiora.
  @Test fun aThinHeldStrokeInsideTheClearedMarginIsRedrawn() {
    send(WetToken.FINISH, line("thin", 100f, 1f, 50f, 350f))
    assertTrue(Color.alpha(pixels.getPixel(200, 100)) > 0 || Color.alpha(pixels.getPixel(200, 99)) > 0)
    send(WetToken.DRAW, line("wet", 96f, 2f, 100f, 300f))
    val visible = Color.alpha(pixels.getPixel(200, 100)) > 0 || Color.alpha(pixels.getPixel(200, 99)) > 0
    assertTrue("il tratto sottile è stato cancellato senza ridisegnarlo", visible)
  }

  // Unione con il nastro nuovo: il buco nello strato ha la sagoma e il bordo del nastro coperto che il foglio disegna.
  @Test fun theHoleForACoveringTapeMatchesTheTapeTheSheetDraws() {
    val tape = PenStroke("nastro", Brush.TAPE, TapePalette.colors[0], 40f, InkPoints.Builder().apply {
      add(60f, 150f, 0)
      add(340f, 160f, 40)
    }.build())
    val drawn = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
    val sheetInk = NotebookInkRenderer()
    sheetInk.drawSnapshot(Canvas(drawn), listOf(tape), Matrix(), false, deferTape = true)
    sheetInk.foreground(Canvas(drawn), Matrix(), false)
    pixels.eraseColor(Color.BLACK)
    NotebookInkRenderer().cover(canvas, tape, Matrix())
    var inside = 0
    var outside = 0
    for (y in 0 until 300) for (x in 0 until 400) {
      val tapeAlpha = Color.alpha(drawn.getPixel(x, y))
      val layerAlpha = Color.alpha(pixels.getPixel(x, y))
      if (tapeAlpha >= 250) { inside++; assertTrue("($x, $y) $layerAlpha", layerAlpha <= 8) }
      if (tapeAlpha == 0) { outside++; assertTrue("($x, $y) $layerAlpha", layerAlpha >= 247) }
    }
    assertTrue(inside > 5_000 && outside > 50_000)
  }
}
