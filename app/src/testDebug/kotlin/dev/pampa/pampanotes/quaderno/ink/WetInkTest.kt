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
@Config(sdk = [35])
class WetInkTest {
  private fun points(count: Int, x0: Float = 0f) = InkPoints.Builder().apply {
    for (i in 0 until count) add(x0 + i * 10f, 100f, i * 4, 0.5f)
  }.build()

  private val stroke = PenStroke("wet", Brush.FOUNTAIN, width = 4f, points = points(40))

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
}
