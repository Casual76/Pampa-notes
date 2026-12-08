package dev.pampa.pampanotes.ui.common

import dev.antigravity.fluidengine.audio.FluidAudioEnvelopes
import dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope
import java.io.File
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Una registrazione da disegnare: dove starebbe il suo file su questo dispositivo, e quanto dura davvero. */
data class LocalAudioPart(val file: File, val durationMs: Long)

/**
 * Wave B · L'onda di una sessione, **solo da quello che c'e' qui**.
 *
 * Una sessione di Pampa Notes e' fatta di N registrazioni, e il lettore parla in tempo di sessione: l'onda e' quella
 * delle parti messe in fila ([concat]). Le regole che contano:
 *
 * - **Mai la rete.** Un'onda e' un ornamento: una registrazione che sta solo sul computer di casa non si scarica per
 *   disegnarla. Se manca anche una sola parte (ne' file ne' `.fluidwave`), l'onda non c'e' e la pagina tiene il suo
 *   cursore di sempre: mezza onda con un buco muto si leggerebbe come silenzio, ed e' una bugia.
 * - **Il sidecar prima di tutto.** `<parte>.<ext>.fluidwave` (quello di `FluidAudioEnvelopes.sidecar`, che lo sweep degli
 *   orfani protegge da Wave A) si rilegge in un attimo. Decodificare il file si fa solo dove serve davvero ([decode]:
 *   la sessione aperta, non la Home) e solo sotto [DECODE_LIMIT_MS]: diciannove ore di audio non si decodificano per un
 *   disegno.
 * - **Fuori dal thread principale**: tutto su `Dispatchers.IO`.
 */
object LocalWaveforms {

  /** Oltre questa durata complessiva il file non si decodifica: vale solo un sidecar gia' pronto. */
  const val DECODE_LIMIT_MS: Long = 3 * 60 * 60_000L

  /** Quanti valori al massimo tiene l'onda messa in fila: bastano per qualunque larghezza di riga. */
  const val MAX_VALUES: Int = 4_000

  /**
   * L'onda di [parts] in fila, o null se anche una parte non ha un'onda disponibile qui.
   *
   * @param decode se si puo' decodificare un file locale senza sidecar (sotto [DECODE_LIMIT_MS] in tutto).
   * @param requireAudio vero (la sessione, che con l'onda fa saltare il lettore): una parte senza il suo file non vale,
   *   anche se il sidecar e' rimasto. Falso (l'anteprima della Home): basta il sidecar.
   */
  suspend fun load(parts: List<LocalAudioPart>, decode: Boolean, requireAudio: Boolean = true): FluidAudioEnvelope? =
    withContext(Dispatchers.IO) {
      if (parts.isEmpty()) return@withContext null
      val total = parts.sumOf { it.durationMs.coerceAtLeast(0L) }
      val allowDecode = decode && total in 1..DECODE_LIMIT_MS
      val envelopes = ArrayList<Pair<FluidAudioEnvelope, Long>>(parts.size)
      for (part in parts) {
        val envelope = loadOne(part.file, allowDecode, requireAudio) ?: return@withContext null
        envelopes += envelope to part.durationMs
      }
      concat(envelopes)
    }

  private suspend fun loadOne(audio: File, decode: Boolean, requireAudio: Boolean): FluidAudioEnvelope? {
    val hasAudio = audio.isFile
    if (requireAudio && !hasAudio) return null
    val side = FluidAudioEnvelopes.sidecar(audio)
    if (side.isFile && (!hasAudio || side.lastModified() >= audio.lastModified())) {
      quietly { side.inputStream().buffered().use { FluidAudioEnvelope.read(it) } }?.let { return it }
    }
    if (!decode || !hasAudio) return null
    // `load` rilegge il sidecar o decodifica il file locale (e salva il sidecar accanto): mai rete.
    return quietly { FluidAudioEnvelopes.load(audio) }
  }

  /**
   * Un'onda che non si legge e' un'onda che non c'e' (null), ma un annullamento resta un annullamento: `runCatching`
   * inghiottiva anche la [CancellationException] di chi aveva cambiato parti a meta' lettura, e il lavoro vecchio
   * continuava a scrivere un'onda che non era piu' di nessuno.
   */
  private inline fun <T> quietly(block: () -> T): T? = try {
    block()
  } catch (cancel: CancellationException) {
    throw cancel
  } catch (_: Exception) {
    null
  }

  /**
   * Le onde delle parti, messe in fila nel tempo della sessione. Ogni parte occupa la **sua durata vera** (quella della
   * riga, non quella dell'inviluppo, che arrotonda al passo); il passo dell'onda in uscita cresce con la durata, cosi'
   * una registrazione di ore resta sotto [maxValues] valori. Ogni valore e' il picco del suo tratto: un colpo di tosse
   * non sparisce in una media. Null se non c'e' niente da disegnare. Pura.
   */
  fun concat(parts: List<Pair<FluidAudioEnvelope, Long>>, maxValues: Int = MAX_VALUES): FluidAudioEnvelope? {
    if (parts.isEmpty()) return null
    val durations = parts.map { (envelope, ms) -> if (ms > 0L) ms else envelope.durationMillis }
    val total = durations.sum()
    if (total <= 0L) return null
    val bucket = max(FluidAudioEnvelope.DefaultBucketMillis.toLong(), ceil(total.toDouble() / maxValues.coerceAtLeast(1)).toLong())
    val count = ceil(total.toDouble() / bucket).toInt().coerceAtLeast(1)
    val out = FloatArray(count)
    var offset = 0L
    for (index in parts.indices) {
      val envelope = parts[index].first
      val duration = durations[index]
      if (duration <= 0L) continue
      val scale = if (envelope.durationMillis > 0L) envelope.durationMillis.toDouble() / duration else 0.0
      val first = (offset / bucket).toInt().coerceIn(0, count - 1)
      val last = ((offset + duration - 1) / bucket).toInt().coerceIn(0, count - 1)
      for (i in first..last) {
        val from = max(i * bucket, offset) - offset
        val to = min((i + 1) * bucket, offset + duration) - offset
        if (to <= from || scale <= 0.0) continue
        val localFrom = (from * scale).toLong()
        val localTo = max((to * scale).toLong(), localFrom + 1)
        out[i] = max(out[i], envelope.peak(localFrom, localTo))
      }
      offset += duration
    }
    return FluidAudioEnvelope.of(out, bucket.toInt())
  }
}
