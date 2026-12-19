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
@Config(sdk = [35], application = android.app.Application::class)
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
    val token = WetToken(kind, wet.takeIf { kind == WetToken.FINISH }, frame, 0L, System.nanoTime(), generation)
    token.epoch = scene.activeEpoch
    token.seq = ++seq
    // Come SheetWetInk: un disegno legge il tratto in corso atomicamente dalla scena, solo la fine lo porta nel gettone.
    if (kind == WetToken.DRAW) scene.latest = WetScene.Latest(token.seq, token.epoch, generation, wet)
    scene.draw(canvas, token)
    if (!scene.shouldHideLayer()) scene.presented()
  }

  @Test fun delayedPresentationCannotReportALatencyFromThePreviousStrokeLayer() {
    val latency = WetLatency()
    val shown = mutableListOf<Long>()
    latency.listener = { event, _, _ -> shown.add(event) }
    val layer = WetScene(latency)
    fun preview(event: Long) {
      val stroke = WetStroke.of(line("a", 100f, 3f, 20f, 380f), 1, emptyList())
      val token = WetToken(WetToken.DRAW, null, frame, event, System.nanoTime(), 1)
      token.epoch = layer.activeEpoch
      token.seq = ++seq
      layer.latest = WetScene.Latest(token.seq, token.epoch, 1, stroke)
      layer.draw(canvas, token)
    }
    preview(100L)
    layer.activeEpoch++
    val end = WetStroke.of(line("b", 200f, 4f, 50f, 200f), 2, emptyList())
    val finish = WetToken(WetToken.FINISH, end, frame, 0L, System.nanoTime(), 2)
    finish.epoch = layer.activeEpoch
    layer.draw(canvas, finish)
    layer.presented()
    assertTrue(shown.isEmpty())
    preview(200L)
    layer.presented()
    assertEquals(listOf(200L), shown)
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

  @Test fun staleDrawTokenFromPreviousStrokeNeverReadsNextStrokeOrErasesHeldStroke() {
    val s1 = line("s1", 80f, 4f, 40f, 340f)
    send(WetToken.DRAW, s1, generation = 1)
    send(WetToken.FINISH, s1, generation = 1)
    assertTrue("s1 deve essere disegnato", Color.alpha(pixels.getPixel(180, 80)) > 0)

    // Simula un gettone DRAW ritardato della generation 1 che arriva sul thread render dopo che la generation 2 ha già
    // pubblicato `latest` con s2: il vecchio gettone deve essere ignorato senza cancellare s1 né disegnare s2 fuori posto.
    val staleToken = WetToken(WetToken.DRAW, null, frame, 0L, System.nanoTime(), generation = 1).apply {
      epoch = scene.activeEpoch
      seq = ++seq
    }
    val s2 = line("s2", 200f, 4f, 40f, 340f)
    val nextToken = WetToken(WetToken.DRAW, null, frame, 0L, System.nanoTime(), generation = 2).apply {
      epoch = scene.activeEpoch
      seq = ++seq
    }
    scene.latest = WetScene.Latest(nextToken.seq, nextToken.epoch, 2, WetStroke.of(s2, 2, emptyList()))

    scene.draw(canvas, staleToken)
    assertEquals("Il gettone stale di generation 1 non deve disegnare s2", 0, Color.alpha(pixels.getPixel(180, 200)))
    assertTrue("s1 deve restare intatto", Color.alpha(pixels.getPixel(180, 80)) > 0)

    scene.draw(canvas, nextToken)
    assertTrue("s1 resta visibile dopo il disegno di s2", Color.alpha(pixels.getPixel(180, 80)) > 0)
    assertTrue("s2 è disegnato correttamente dal suo gettone", Color.alpha(pixels.getPixel(180, 200)) > 0)
  }

  @Test fun staleEpochTokenAfterHandoffNeverDrawsAndKeepsLayerHidden() {
    val s1 = line("s1", 100f, 4f, 40f, 340f)
    send(WetToken.DRAW, s1, generation = 1)
    assertFalse(scene.shouldHideLayer())

    val staleToken = WetToken(WetToken.FINISH, WetStroke.of(s1, 1, emptyList()), frame, 0L, System.nanoTime(), generation = 1).apply {
      epoch = scene.activeEpoch
      seq = ++seq
    }
    // Handoff sul thread principale avanza activeEpoch: eventuali gettoni in volo dell'epoca vecchia devono restare invisibili.
    scene.activeEpoch = scene.activeEpoch + 1
    assertTrue(scene.shouldHideLayer())
    scene.draw(canvas, staleToken)
    assertTrue("Un gettone dell'epoca vecchia non deve mai riattivare la visibilità dello strato", scene.shouldHideLayer())

    // Il primo tratto della nuova epoca ripulisce la superficie e riattiva la visibilità.
    val s2 = line("s2", 220f, 4f, 40f, 340f)
    send(WetToken.DRAW, s2, generation = 2)
    assertFalse(scene.shouldHideLayer())
    assertEquals("Il tratto dell'epoca vecchia deve essere stato ripulito", 0, Color.alpha(pixels.getPixel(180, 100)))
    assertTrue("Il nuovo tratto deve essere visibile", Color.alpha(pixels.getPixel(180, 220)) > 0)
  }

  @Test fun atomicSrcLayerErasesOldPredictedTailAndPreservesCrossingHeldStrokesInSameBatch() {
    val held = line("held", 140f, 4f, 40f, 340f)
    send(WetToken.FINISH, held, generation = 1)

    // Tratto in corso con coda prevista lunga fino a x=320.
    val base = line("live", 140f, 4f, 60f, 180f, count = 10)
    val withTail = WetStroke.of(base, 2, listOf(WetStroke.Tip(320f, 140f, 8, .5f)))
    val t1 = WetToken(WetToken.DRAW, null, frame, 0L, System.nanoTime(), 2).apply {
      epoch = scene.activeEpoch
      seq = ++seq
    }
    scene.latest = WetScene.Latest(t1.seq, t1.epoch, 2, withTail)
    scene.draw(canvas, t1)

    // Il tratto finisce senza coda (arriva solo a x=180) e parte subito un secondo tratto nello stesso batch:
    // la vecchia coda prevista oltre x=180 deve sparire dove non passa `held`, mentre `held` resta integro!
    val shortTail = line("live2", 220f, 4f, 60f, 180f, count = 10)
    val f1 = WetToken(WetToken.FINISH, WetStroke.of(base, 2, emptyList()), frame, 0L, System.nanoTime(), 2).apply {
      epoch = scene.activeEpoch
      seq = ++seq
    }
    val d2 = WetToken(WetToken.DRAW, null, frame, 0L, System.nanoTime(), 3).apply {
      epoch = scene.activeEpoch
      seq = ++seq
    }
    scene.latest = WetScene.Latest(d2.seq, d2.epoch, 3, WetStroke.of(shortTail, 3, emptyList()))
    scene.draw(canvas, f1)
    scene.draw(canvas, d2)

    assertTrue("Il tratto trattenuto deve restare intatto dopo il passaggio SRC", Color.alpha(pixels.getPixel(260, 140)) > 0)
    assertTrue("Il primo tratto finito resta visibile", Color.alpha(pixels.getPixel(120, 140)) > 0)
    assertTrue("Il secondo tratto nello stesso batch è visibile", Color.alpha(pixels.getPixel(120, 220)) > 0)
  }

  @Test fun markHandoffCommittedIsMonotonicAndClearAckNeverShowsHiddenLayer() {
    scene.activeEpoch = 2
    assertFalse(scene.isHandoffCommitted())
    scene.markHandoffCommitted(2)
    assertTrue(scene.isHandoffCommitted())

    // Una callback Binder tardiva di un'epoca precedente non deve mai far regredire handoffCommittedEpoch.
    scene.activeEpoch = 3
    assertFalse(scene.isHandoffCommitted())
    scene.markHandoffCommitted(3)
    assertTrue(scene.isHandoffCommitted())
    scene.markHandoffCommitted(1)
    assertTrue("markHandoffCommitted deve essere monotonico", scene.isHandoffCommitted())

    // Il gettone sentinella CLEAR_ACK non deve mai cambiare visibleEpoch né disegnare pixel.
    assertTrue(scene.shouldHideLayer())
    val ack = WetToken(WetToken.CLEAR_ACK, null, frame, 0L, 0L, 0).apply {
      epoch = scene.activeEpoch
      seq = 99L
    }
    scene.draw(canvas, ack)
    assertTrue("CLEAR_ACK non deve mai rendere visibile lo strato nascosto", scene.shouldHideLayer())
  }
}
