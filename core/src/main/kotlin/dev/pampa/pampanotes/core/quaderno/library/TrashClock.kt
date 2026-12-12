package dev.pampa.pampanotes.core.quaderno.library

import java.util.concurrent.TimeUnit
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * D52, M1 · Il tempo del cestino su questo dispositivo. I trenta giorni non si contano dal momento scritto nella nota
 * (un altro orologio, una copia arrivata da un altro dispositivo) né dall'orologio di adesso preso com'è: si contano su
 * un tempo che avanza con le osservazioni di questo dispositivo, al massimo [MAX_STEP] fra una e l'altra, e mai indietro.
 * Un orologio spostato avanti di un mese fa avanzare il cestino di [MAX_STEP]; chi non apre l'app per settimane trova
 * il cestino com'era, che si svuota dopo. Per sbaglio si aspetta, non si elimina.
 *
 * @property elapsed il tempo del cestino adesso, in millisecondi da quando questo dispositivo lo conta.
 * @property wall l'orologio dell'ultima osservazione; null prima della prima.
 * @property seen per ogni elemento nel cestino ([noteKey], [folderKey]) il tempo del cestino in cui questo dispositivo
 *   l'ha visto lì per la prima volta.
 */
@Serializable
data class TrashClock(
  val elapsed: Long = 0L,
  val wall: Long? = null,
  val seen: Map<String, Long> = emptyMap(),
) {
  /** Il tempo passato dall'ultima osservazione, fra zero e [MAX_STEP]. */
  fun observe(now: Long): TrashClock {
    val last = wall ?: return copy(wall = now)
    val step = (now - last).coerceIn(0L, MAX_STEP)
    return copy(elapsed = elapsed + step, wall = now)
  }

  /** Gli elementi nel cestino adesso: quelli nuovi cominciano a contare da qui, quelli usciti si dimenticano. */
  fun track(keys: Set<String>): TrashClock {
    val next = keys.associateWith { seen[it] ?: elapsed }
    return if (next == seen) this else copy(seen = next)
  }

  fun expired(key: String): Boolean = seen[key]?.let { elapsed - it >= TrashPolicy.RETENTION_MS } == true

  /** Per un elemento non ancora visto i trenta giorni sono interi. */
  fun daysLeft(key: String): Int = TrashPolicy.daysLeft(seen[key] ?: elapsed, elapsed)

  fun encode(): String = Json.encodeToString(this)

  companion object {
    /** Fra due osservazioni il cestino avanza al massimo di tre giorni. */
    val MAX_STEP: Long = TimeUnit.DAYS.toMillis(3)
    private const val MAX_TEXT = 1024 * 1024
    private val reader = Json { ignoreUnknownKeys = true }

    fun noteKey(id: String, trashedAt: Long) = "n:$id:$trashedAt"
    fun folderKey(id: String, trashedAt: Long) = "f:$id:$trashedAt"

    /** Un testo rovinato riparte da zero: si aspetta di più, non si elimina prima. */
    fun decode(text: String?): TrashClock {
      if (text == null || text.length > MAX_TEXT) return TrashClock()
      return runCatching { reader.decodeFromString<TrashClock>(text) }.getOrNull()
        ?.takeIf { it.elapsed >= 0 && it.seen.values.all { at -> at in 0..it.elapsed } } ?: TrashClock()
    }
  }
}
