package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NotePage

/**
 * N2a · Le pagine [ids], nel loro ordine, tolte da dove sono e messe perché la prima stia in [target] nell'elenco
 * risultante. Null se non c'è niente da spostare o se l'ordine non cambia. Le pagine restano le stesse istanze: le
 * annotazioni seguono la pagina, non la posizione.
 */
internal fun List<NotePage>.movingPages(ids: Set<String>, target: Int): List<NotePage>? {
  val moving = filter { it.id in ids }
  if (moving.isEmpty() || moving.size != ids.size) return null
  val rest = filterNot { it.id in ids }
  val at = target.coerceIn(0, rest.size)
  val result = rest.subList(0, at) + moving + rest.subList(at, rest.size)
  return result.takeUnless { moved -> moved.indices.all { moved[it] === this[it] } }
}
