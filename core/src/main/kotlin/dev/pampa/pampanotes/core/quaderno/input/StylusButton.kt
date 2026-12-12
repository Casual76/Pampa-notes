package dev.pampa.pampanotes.core.quaderno.input

/**
 * Un'istanza per editor. Inviare in ordine solo gli eventi dello stilo attivo, identificato
 * dall'id del puntatore (non dall'indice). Filtrare dita, palmo e pulsanti estranei a monte.
 *
 * Inviare HOVER all'ingresso e a ogni movimento in prossimità. Il solo bit già attivo al
 * primo campione non dimostra una pressione. L'uscita dall'hover può precedere DOWN, che
 * porta a sua volta lo stato del tasto. Usare [cancel] per annullamento, perdita della
 * prossimità, cambio di finestra o blocco.
 */
class StylusButton {

  enum class Action { HOVER, HOVER_EXIT, BUTTON_PRESS, BUTTON_RELEASE, DOWN, MOVE, UP }

  /**
   * TEMPORARY_ERASER vale per il singolo campione di contatto, incluso UP.
   * SHOW_OR_MOVE_WHEEL richiede una sola ruota alle coordinate dell'evento corrente.
   * NONE lascia invariato lo strumento scelto nell'editor.
   */
  enum class Effect { NONE, TEMPORARY_ERASER, SHOW_OR_MOVE_WHEEL }

  // Solo ARMED può aprire la ruota. HELD include il rientro con tasto già abbassato.
  private enum class Button { UNKNOWN, UP, ARMED, HELD }
  private enum class Tip { HOVER, TOOL, ERASER }

  private var pointerId: Int? = null
  private var button = Button.UNKNOWN
  private var tip = Tip.HOVER

  val isErasing: Boolean get() = tip == Tip.ERASER

  fun cancel() {
    pointerId = null
    button = Button.UNKNOWN
    tip = Tip.HOVER
  }

  fun onEvent(pointerId: Int, action: Action, buttonDown: Boolean): Effect {
    if (action == Action.HOVER_EXIT) {
      cancel()
      return Effect.NONE
    }
    if (this.pointerId != pointerId) {
      cancel()
      this.pointerId = pointerId
    }

    if (action == Action.DOWN || action == Action.MOVE || action == Action.UP) {
      // Il contatto consuma il ciclo anche se nello stesso campione il bit è già risalito.
      // Lo strumento scelto al primo punto resta lo stesso fino all'ultimo.
      if (action == Action.DOWN || tip == Tip.HOVER) {
        // Un MOVE o UP tardivo dopo cancel, da solo, non può iniziare una cancellazione.
        val erase = button == Button.ARMED || (action == Action.DOWN && buttonDown)
        tip = if (erase) Tip.ERASER else Tip.TOOL
      }
      // Tra UP e il primo hover il bit può mancare. Non sintetizzare un nuovo fronte.
      button = when {
        buttonDown -> Button.HELD
        action == Action.UP -> Button.UNKNOWN
        else -> Button.UP
      }
      val effect = if (isErasing) Effect.TEMPORARY_ERASER else Effect.NONE
      if (action == Action.UP) tip = Tip.HOVER
      return effect
    }

    if (action == Action.HOVER) tip = Tip.HOVER
    // Gli eventi dedicati indicano il fronte anche se il bit non è ancora aggiornato.
    val pressed = action == Action.BUTTON_PRESS || (action == Action.HOVER && buttonDown)
    if (!pressed) {
      val show = button == Button.ARMED
      button = Button.UP
      return if (show) Effect.SHOW_OR_MOVE_WHEEL else Effect.NONE
    }

    button = when {
      tip != Tip.HOVER || button == Button.HELD -> Button.HELD
      button == Button.UNKNOWN && action == Action.HOVER -> Button.HELD
      else -> Button.ARMED
    }
    return Effect.NONE
  }
}
