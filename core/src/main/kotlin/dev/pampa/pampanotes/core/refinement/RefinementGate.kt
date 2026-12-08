package dev.pampa.pampanotes.core.refinement

/**
 * B5 · Se il raffinamento con un modello e' disponibile adesso.
 *
 * L'app lo spegne da remoto (`Flags.Refinement`) quando un modello sparisce o cambia comportamento: allora
 * non si accoda e non si riprova un raffinamento, e un lavoro gia' in fila si chiude senza chiamare il
 * modello. Le trascrizioni gia' salvate — la grezza e le ripulite di prima — restano tutte. Un'interfaccia
 * qui, perche' `:core` non conosce l'engine dei flag; l'app la collega (`EngineModule`).
 */
fun interface RefinementGate {
  suspend fun enabled(): Boolean

  companion object {
    /** Di serie, e nei test: acceso, com'era prima del flag. */
    val ALWAYS: RefinementGate = RefinementGate { true }
  }
}
