package dev.pampa.pampanotes.quaderno.voiceexport

import kotlin.math.ceil

/** La durata dichiarata può terminare prima del PCM. Solo la fine della lettura rende definitivo il grafico. */
internal data class WaveformDraft(
  val peaks: List<Float>, val decoded: Int, val sampled: Boolean, val complete: Boolean = false,
)

/**
 * Sul thread del decoder. Riduce ogni finestra di 50 ms una volta sola per barra.
 * Le sonde riempiono la coda fino a quando i campioni effettivi le sostituiscono.
 * La cache riceve sempre il calcolo finale sulla durata reale della parte.
 */
internal class WaveformProgress(bars: Int, durationMs: Long) {
  private val values = FloatArray(waveformBarCount(bars))
  private val windows = durationMs / 50.0
  private var sampled = false
  private var completed = 0
  private var lastUpdate: Long? = null

  init { require(durationMs > 0) }

  fun initial(sample: IntArray): WaveformDraft? {
    if (completed != 0 || sampled || sample.size != values.size || sample.any { it !in 0..32768 }) return null
    for (i in values.indices) values[i] = sample[i].toFloat()
    sampled = true
    return draft()
  }

  fun update(peaks: WaveformPeaks, now: Long): WaveformDraft? {
    val last = lastUpdate
    if (completed == values.size || (last != null && now - last < 250_000_000L)) return null
    val previous = completed
    while (completed < values.size) {
      val end = ceil(windows * (completed + 1) / values.size)
      if (end > peaks.completeWindows) break
      val start = (windows * completed / values.size).toInt()
      values[completed++] = peaks.maximum(start, end.toInt())
    }
    if (completed == previous) return null
    lastUpdate = now
    return draft()
  }

  private fun draft() = WaveformDraft(
    peaks = values.normalizedPeaks(if (sampled) values.size else completed),
    decoded = completed,
    sampled = sampled,
  )
}
