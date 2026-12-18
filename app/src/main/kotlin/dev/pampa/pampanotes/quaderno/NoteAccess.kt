package dev.pampa.pampanotes.quaderno

/**
 * Accesso D54 della finestra. Solo l'autenticazione concede l'accesso, mai la risposta del disco.
 * Anche durante la rimozione del blocco la nota è protetta fino alla conferma dello scrittore.
 * La generazione distingue il ritorno dal sistema da un vecchio risultato ancora in viaggio.
 */
internal data class NoteAccess(
  val generation: Long = 0,
  val grants: Set<String> = emptySet(),
  val protectedId: String? = null,
  private val changing: Boolean = false,
) {
  val covered get() = protectedId != null && protectedId !in grants

  fun stopped() = copy(generation = generation + 1, grants = emptySet())
  fun grant(id: String) = copy(grants = grants + id)
  fun revoke(id: String) = copy(grants = grants - id)
  fun open(id: String, locked: Boolean) = copy(protectedId = id.takeIf { locked }, changing = false)
  fun close(id: String) = revoke(id).copy(protectedId = null, changing = false)
  fun beginChange(id: String) = grant(id).copy(protectedId = id, changing = true)

  fun settle(id: String, published: Boolean?): NoteAccess {
    if (!changing || protectedId != id) return this
    val next = if (published == true) this else revoke(id)
    return next.open(id, locked = published != false)
  }
}
