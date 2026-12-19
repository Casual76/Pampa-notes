package dev.pampa.pampanotes.core.quaderno.input

import dev.pampa.pampanotes.core.quaderno.input.StylusButton.Action
import dev.pampa.pampanotes.core.quaderno.input.StylusButton.Effect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StylusButtonTest {

  private val stylus = StylusButton()
  private val none = Effect.NONE
  private val wheel = Effect.SHOW_OR_MOVE_WHEEL
  private val erase = Effect.TEMPORARY_ERASER

  private fun send(action: Action, down: Boolean = false, pointer: Int = 7) =
    stylus.onEvent(pointer, action, buttonDown = down)

  @Test
  fun `nessuna apertura alla pressione o per attesa e una sola richiesta a ogni rilascio`() {
    repeat(30) {
      assertEquals(none, send(Action.BUTTON_PRESS))
      repeat(100) { assertEquals(none, send(Action.HOVER, true)) }
      assertEquals(wheel, send(Action.BUTTON_RELEASE))
      assertEquals(none, send(Action.HOVER))
      assertEquals(none, send(Action.BUTTON_RELEASE))
    }
  }

  @Test
  fun `bastano i cambi di stato in hover e gli eventi dedicati duplicati sono innocui`() {
    assertEquals(none, send(Action.HOVER))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.BUTTON_PRESS, true))
    assertEquals(wheel, send(Action.HOVER))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(wheel, send(Action.HOVER))
  }

  @Test
  fun `dopo il contatto anche sollevando e tornando in hover prima del rilascio non si muove la ruota`() {
    send(Action.BUTTON_PRESS, true)
    assertEquals(erase, send(Action.DOWN, true))
    assertEquals(erase, send(Action.MOVE, true))
    assertTrue(stylus.isErasing)
    assertEquals(erase, send(Action.UP, true))
    assertFalse(stylus.isErasing)
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.BUTTON_PRESS, true))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    assertEquals(none, send(Action.DOWN))
    assertEquals(none, send(Action.UP))
  }

  @Test
  fun `il bit assente su UP e di nuovo presente al rientro in hover non è una seconda pressione`() {
    send(Action.BUTTON_PRESS)
    assertEquals(erase, send(Action.DOWN, true))
    assertEquals(erase, send(Action.UP, false))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    send(Action.HOVER, true)
    assertEquals(wheel, send(Action.HOVER))
  }

  @Test
  fun `rilasciare durante la gomma non genera un tratto di coda né blocca il prossimo contatto`() {
    assertEquals(erase, send(Action.DOWN, true))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    assertTrue(stylus.isErasing)
    assertEquals(erase, send(Action.MOVE))
    assertEquals(erase, send(Action.UP))
    assertFalse(stylus.isErasing)
    assertEquals(none, send(Action.DOWN))
  }

  @Test
  fun `il primo contatto ha precedenza sul cambio di bit nello stesso campione`() {
    send(Action.BUTTON_PRESS, true)
    assertEquals(erase, send(Action.DOWN, false))
    assertEquals(erase, send(Action.UP))
    assertEquals(none, send(Action.BUTTON_RELEASE))
  }

  @Test
  fun `premere a tratto iniziato conserva lo strumento e consuma il ciclo anche al sollevamento`() {
    assertEquals(none, send(Action.DOWN))
    assertEquals(none, send(Action.BUTTON_PRESS, true))
    assertEquals(none, send(Action.MOVE, true))
    assertFalse(stylus.isErasing)
    assertEquals(none, send(Action.UP, true))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    send(Action.BUTTON_PRESS)
    assertEquals(wheel, send(Action.BUTTON_RELEASE))
  }

  @Test
  fun `tenere premuto vale per il prossimo contatto e per più passate`() {
    send(Action.DOWN)
    assertEquals(none, send(Action.MOVE, true))
    assertEquals(none, send(Action.UP, true))
    repeat(3) {
      assertEquals(erase, send(Action.DOWN, true))
      assertEquals(erase, send(Action.UP, true))
    }
    assertEquals(none, send(Action.HOVER))
  }

  @Test
  fun `uscita dall'hover seguita da contatto col bit premuto consente la gomma anche senza un altro press`() {
    send(Action.BUTTON_PRESS)
    assertEquals(none, send(Action.HOVER_EXIT))
    assertEquals(erase, send(Action.DOWN, true))
    assertEquals(erase, send(Action.UP, true))
    assertEquals(none, send(Action.HOVER))
  }

  @Test
  fun `perdita di prossimità e rientro col tasto ancora giù non inventano una nuova pressione`() {
    send(Action.BUTTON_PRESS)
    assertEquals(none, send(Action.HOVER_EXIT))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.HOVER))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    send(Action.HOVER, true)
    assertEquals(wheel, send(Action.HOVER))
  }

  @Test
  fun `annullamento o perdita di focus azzerano sia l'attesa sia la gomma`() {
    send(Action.BUTTON_PRESS)
    stylus.cancel()
    assertEquals(none, send(Action.BUTTON_RELEASE))
    send(Action.DOWN, true)
    stylus.cancel()
    assertFalse(stylus.isErasing)
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    assertEquals(none, send(Action.DOWN))
  }

  @Test
  fun `campioni residui dopo un annullamento non riattivano la gomma`() {
    send(Action.DOWN, true)
    stylus.cancel()
    assertEquals(none, send(Action.MOVE, true))
    assertFalse(stylus.isErasing)
    assertEquals(none, send(Action.UP, true))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    assertEquals(erase, send(Action.DOWN, true))
  }

  @Test
  fun `il cambio di penna non eredita né il tasto né lo strumento e ignora rilasci tardivi`() {
    send(Action.BUTTON_PRESS)
    assertEquals(none, send(Action.HOVER, true, pointer = 2))
    assertEquals(none, send(Action.BUTTON_RELEASE, pointer = 2))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    send(Action.DOWN, true)
    assertEquals(none, send(Action.DOWN, pointer = 2))
    assertFalse(stylus.isErasing)
    assertEquals(none, send(Action.UP, pointer = 2))
    assertEquals(none, send(Action.BUTTON_RELEASE))
  }

  @Test
  fun `nessun rilascio può richiamare la ruota se è passato un contatto anche con campioni mancanti`() {
    for (first in listOf(Action.DOWN, Action.MOVE, Action.UP)) {
      for (held in listOf(false, true)) {
        stylus.cancel()
        send(Action.BUTTON_PRESS)
        assertEquals(erase, send(first, held))
        assertEquals(none, send(Action.BUTTON_RELEASE))
        assertEquals(none, send(Action.HOVER))
      }
    }
  }

  @Test fun staleHighHoverAfterADedicatedReleaseDoesNotOpenTwice() {
    send(Action.HOVER)
    send(Action.HOVER, true)
    assertEquals(wheel, send(Action.BUTTON_RELEASE, true))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.HOVER))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(wheel, send(Action.HOVER))
    send(Action.BUTTON_PRESS, true)
    assertEquals(wheel, send(Action.BUTTON_RELEASE, true))
    send(Action.BUTTON_PRESS, true)
    assertEquals(wheel, send(Action.BUTTON_RELEASE))
  }

  @Test fun anExplicitSecondPressIsNotLostBetweenStaleHighSamples() {
    send(Action.HOVER)
    send(Action.HOVER, true)
    assertEquals(wheel, send(Action.BUTTON_RELEASE, true))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.BUTTON_PRESS, true))
    assertEquals(wheel, send(Action.BUTTON_RELEASE, true))
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.DOWN, true))
    assertEquals(none, send(Action.UP))
  }

  @Test fun releaseDuringContactCannotEraseTheNextWordOrBlockAnExplicitPress() {
    send(Action.BUTTON_PRESS, true)
    assertEquals(erase, send(Action.DOWN, true))
    send(Action.BUTTON_RELEASE, true)
    assertEquals(erase, send(Action.UP, true))
    repeat(2) {
      assertEquals(none, send(Action.HOVER, true))
      assertEquals(none, send(Action.DOWN, true))
      assertEquals(none, send(Action.UP, true))
    }
    send(Action.HOVER, true)
    send(Action.BUTTON_PRESS, true)
    assertEquals(wheel, send(Action.BUTTON_RELEASE))
  }

  @Test fun dismissingAControlPreservesTheExplicitReleaseUntilTheLowBit() {
    send(Action.BUTTON_PRESS, true)
    assertEquals(wheel, send(Action.BUTTON_RELEASE, true))
    assertEquals(none, send(Action.HOVER_EXIT, true))
    assertEquals(none, send(Action.DOWN, true))
    assertEquals(none, send(Action.UP, true))
    assertFalse(stylus.erasesOnDown(7, true))
    assertEquals(none, send(Action.DOWN, true))
    assertEquals(none, send(Action.UP, true))
    assertEquals(none, send(Action.HOVER))
    assertEquals(erase, send(Action.DOWN, true))
  }

  @Test fun aButtonContactDoesNotTriggerASecondWheelOrBecomeAPenStroke() {
    send(Action.BUTTON_PRESS, true)
    assertTrue(stylus.erasesOnDown(7, true))
    assertEquals(erase, send(Action.DOWN, true))
    assertEquals(erase, send(Action.UP, true))
    assertFalse(stylus.isErasing)
    assertEquals(none, send(Action.HOVER, true))
    assertEquals(none, send(Action.HOVER))
    assertEquals(none, send(Action.BUTTON_RELEASE))
    assertEquals(none, send(Action.DOWN))
  }

  @Test fun aLateReleaseFromAnotherPointerDoesNotConsumeThePen() {
    send(Action.BUTTON_PRESS, true, pointer = 1)
    assertEquals(none, send(Action.BUTTON_RELEASE, pointer = 2))
    assertEquals(none, send(Action.HOVER_EXIT, pointer = 2))
    assertEquals(erase, send(Action.DOWN, pointer = 1))
    assertEquals(erase, send(Action.UP, pointer = 1))
    assertEquals(none, send(Action.BUTTON_RELEASE, pointer = 1))
  }
}
