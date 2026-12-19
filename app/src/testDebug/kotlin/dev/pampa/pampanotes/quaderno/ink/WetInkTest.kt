package dev.pampa.pampanotes.quaderno.ink

import android.graphics.RectF
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** D40 · Il tratto bagnato: coda prevista solo a schermo, area da ridisegnare piccola, passaggio al foglio senza vuoti. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class WetInkTest {
  private fun points(count: Int, x0: Float = 0f) = InkPoints.Builder().apply {
    for (i in 0 until count) add(x0 + i * 10f, 100f, i * 4, 0.5f)
  }.build()

  private val stroke = PenStroke("wet", Brush.FOUNTAIN, width = 4f, points = points(40))

  @Test fun theBrushAlwaysUsesThePressureOutlineUsedByTheEraserAndPrint() {
    for (size in listOf(1, 2, 20, 511, 512, 513)) {
      val ink = stroke.copy(brush = Brush.BRUSH, points = points(size))
      val preview = WetStroke.of(ink, 3, listOf(WetStroke.Tip(150f, 101f, 4, .8f)))
      assertFalse(preview.isNativeShape)
      assertFalse(ink.nativeShape())
      assertEquals(size + 1, preview.stroke.points.size)
      assertSame(ink, preview.committed())
    }
  }

  @Test fun thePredictionCannotBecomeTheNextRealSampleOrSwitchTheRenderingThreshold() {
    for (size in listOf(1, 511, 512, 513)) {
      val real = InkPoints.Builder(1024)
      repeat(size) { i -> real.add(i.toFloat(), 24f, i * 4, .44f, .51f, -.3f) }
      val base = stroke.copy(brush = Brush.MONOLINE, points = real.snapshot())
      val tail = listOf(WetStroke.Tip(800f, 88f, 4, .6f), WetStroke.Tip(801f, 87f, 8, .7f))
      val preview = WetStroke.of(base, 2, tail)
      real.add(-10f, 22f, size * 4, .3f)
      val n = if (size <= NATIVE_POINTS) minOf(size + 2, NATIVE_POINTS) else size + 2
      assertSame(base, preview.committed())
      assertEquals(size, base.points.size)
      assertEquals(n, preview.stroke.points.size)
      assertEquals(size <= NATIVE_POINTS, preview.isNativeShape)
      if (n > size) assertEquals(800f, preview.stroke.points.x(size), 0f)
      assertEquals(-10f, real.snapshot().x(size), 0f)
      assertThrows(IndexOutOfBoundsException::class.java) { base.points.x(size) }
    }
  }

  @Test fun thePredictedTailIsDrawnAfterTheRealPointsAndNeverStored() {
    val wet = WetStroke.of(stroke, generation = 1, tail = listOf(WetStroke.Tip(410f, 104f, 6, null)))
    assertEquals(40, wet.real)
    assertEquals(41, wet.stroke.points.size)
    assertEquals(410f, wet.stroke.points.x(40), 0f)
    // Senza pressione prevista la coda tiene quella dell'ultimo punto vero; il tempo non torna indietro.
    assertEquals(0.5f, wet.stroke.points.pressure(40)!!, 0f)
    assertEquals(stroke.points.timeMs(39) + 6, wet.stroke.points.timeMs(40))
    assertEquals(40, stroke.points.size)
    assertEquals(stroke.copy(points = stroke.points), wet.committed())
    assertSame(stroke, WetStroke.of(stroke, 1, emptyList()).stroke)
  }

  @Test fun appendingRedrawsOnlyTheEndOfTheStrokeAndTheOldTail() {
    val before = WetStroke.of(stroke, 1, listOf(WetStroke.Tip(600f, 100f, 6, 0.5f)))
    val longer = stroke.copy(points = points(42))
    val after = WetStroke.of(longer, 1, listOf(WetStroke.Tip(430f, 100f, 6, 0.5f)))
    val damage = RectF()
    WetStroke.damage(before, after, damage)
    // La coda vecchia (fino a 600) va cancellata, l'inizio del tratto no.
    assertTrue(damage.right >= 600f)
    assertTrue(damage.left > 200f)
    assertTrue(damage.left <= (42 - 1 - WetStroke.REDRAW_BACK) * 10f)
    // Un tratto sostituito (una forma riconosciuta) ridisegna tutto quello che occupavano i due.
    val shape = WetStroke.of(stroke.copy(points = points(2, x0 = 50f)), 2, emptyList())
    WetStroke.damage(after, shape, damage)
    assertTrue(damage.left <= 0f && damage.right >= 430f)
    WetStroke.damage(null, before, damage)
    assertTrue(damage.left <= 0f && damage.right >= 600f)
  }

  @Test fun finishedStrokesWaitForAPauseThenLeaveTheLayerInOneFrame() {
    val handoff = WetHandoff()
    assertEquals(WetHandoff.Start.WET, handoff.begin())
    handoff.finished("a")
    assertEquals(WetHandoff.Start.WET, handoff.begin())
    handoff.finished("b")
    assertEquals(setOf("a", "b"), handoff.pending)
    // La pausa (o un altro gesto) consegna tutto al foglio nello stesso fotogramma in cui lo strato si sposta via.
    assertTrue(handoff.hide())
    assertTrue(handoff.pending.isEmpty())
    assertFalse(handoff.hide())
    // Subito dopo, un nuovo tratto passa dal foglio; dopo qualche fotogramma lo strato si svuota e torna pronto.
    assertEquals(WetHandoff.Start.SHEET, handoff.begin())
    repeat(WetHandoff.EARLY_FRAMES) { assertFalse(handoff.frame()) }
    assertEquals(WetHandoff.Start.CLEAR_THEN_WET, handoff.begin())
    assertTrue(handoff.ready)
    handoff.finished("c")
    assertTrue(handoff.hide())
    repeat(WetHandoff.HANDOFF_FRAMES - 1) { assertFalse(handoff.frame()) }
    assertTrue(handoff.frame())
    assertTrue(handoff.ready)
    assertEquals(WetHandoff.Start.WET, handoff.begin())
  }

  @Test fun aLayerThatFallsBehindTheSheetTwiceInARowGivesTheInkBackToTheSheet() {
    val guard = WetGuard()
    assertTrue(guard.stroke(4_000_000L))
    // Un tratto lento (il primo, con il JIT) si perdona; due di fila no.
    assertTrue(guard.stroke(600_000_000L))
    assertTrue(guard.stroke(3_000_000L))
    assertTrue(guard.stroke(600_000_000L))
    assertFalse(guard.stroke(700_000_000L))
  }

  // Revisione 2: una forma (stessi punti, posizioni diverse) seguita dal tratto vero va ridisegnata tutta.
  @Test fun aShapeFollowedByTheRawStrokeRedrawsTheirWholeUnionEvenInTheSameGeneration() {
    val raw = PenStroke("s", Brush.MONOLINE, width = 3f, points = InkPoints.Builder().apply {
      for (i in 0..30) add(100f + i * 20f, if (i % 2 == 0) 304f else 296f, i * 8, .5f)
    }.build())
    val shape = raw.copy(points = InkPoints.Builder().apply { for (i in 0..30) add(100f + i * 20f, 304f, i * 8, .5f) }.build())
    val longer = raw.copy(points = InkPoints.Builder().apply {
      for (i in 0..30) add(100f + i * 20f, if (i % 2 == 0) 304f else 296f, i * 8, .5f)
      add(701f, 304f, 250, .5f)
    }.build())
    val damage = RectF()
    WetStroke.damage(WetStroke.of(shape, 3, emptyList()), WetStroke.of(longer, 3, emptyList()), damage)
    assertTrue("$damage", damage.left <= 100f && damage.right >= 701f)
  }

  // Revisione 6: dove la resa passa da nativa a Path (oltre 512 punti) si ridisegna tutto, e la coda non la fa cambiare.
  @Test fun theRenderingModeNeverChangesUnderTheWetStrokeWithoutAFullRedraw() {
    fun monoline(count: Int) = PenStroke("m", Brush.MONOLINE, width = 3f, points = InkPoints.Builder().apply {
      for (i in 0 until count) add(10f + i, 100f + (i % 7), i * 2, .5f)
    }.build())
    val damage = RectF()
    WetStroke.damage(WetStroke.of(monoline(512), 1, emptyList()), WetStroke.of(monoline(513), 1, emptyList()), damage)
    assertTrue("$damage", damage.left <= 10f)
    val tail = List(4) { WetStroke.Tip(530f + it, 100f, 2 * it + 2, .5f) }
    val nearLimit = WetStroke.of(monoline(510), 1, tail)
    assertTrue(nearLimit.stroke.points.size <= 512)
    assertEquals(510, nearLimit.real)
  }

  // Revisione 3: il ripiego si riarma da solo dopo un po' di tratti sul foglio, e alla ripresa.
  @Test fun theFallbackTriesTheLayerAgainLaterAndOnResume() {
    val guard = WetGuard()
    assertTrue(guard.stroke(600_000_000L))
    assertFalse(guard.stroke(600_000_000L))
    repeat(WetGuard.RETRY_AFTER - 1) { assertFalse(guard.sheetStroke()) }
    assertTrue(guard.sheetStroke())
    // Riprovato, un tratto lento lo rispegne subito; uno veloce lo tiene acceso.
    assertFalse(guard.stroke(700_000_000L))
    guard.resume()
    assertTrue(guard.stroke(2_000_000L))
    assertEquals(0, guard.strikes)
  }
}
