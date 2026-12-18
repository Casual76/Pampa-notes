package dev.pampa.pampanotes.quaderno.voiceexport

import kotlin.math.abs
import kotlin.math.ceil

internal fun waveformBarCount(requested: Int) = requested.coerceIn(16, 128)

// Ampiezza relativa a −30 dBFS, 10^(-30/20). Il rumore di fondo non deve riempire il grafico.
internal const val MIN_NORMALIZATION_PEAK = 0.0316227766f

/** Picchi mono in finestre di 50 ms, senza conservare i blocchi PCM (72.000 float per ora). */
internal class WaveformPeaks {
  private val windowsPerSecond = 20
  private var peaks = FloatArray(1024)
  private var completed = 0
  private var rate = 0
  // Frazione di finestra già coperta = phase / rate. Conserva il resto anche a 11.025 Hz.
  private var phase = 0L

  private val decodedWindows: Double
    get() = if (rate == 0) 0.0 else completed + phase.toDouble() / rate
  val decodedDurationMs: Double
    get() = decodedWindows * 1000 / windowsPerSecond

  fun add(mono: ShortArray, sampleRate: Int) {
    if (mono.isEmpty()) return
    require(sampleRate >= windowsPerSecond)
    if (sampleRate != rate) {
      if (rate > 0) phase = phase * sampleRate / rate
      rate = sampleRate
    }
    var i = 0
    while (i < mono.size) {
      val remaining = (rate - phase + windowsPerSecond - 1) / windowsPerSecond
      val count = minOf(mono.size - i, remaining.toInt())
      val end = i + count
      var peak = peaks[completed].toInt()
      while (i < end) peak = maxOf(peak, abs(mono[i++].toInt()))
      peaks[completed] = peak.toFloat()
      phase += count * windowsPerSecond
      if (phase >= rate) {
        completed++
        phase -= rate
        if (completed == peaks.size) peaks = peaks.copyOf(peaks.size * 2)
      }
    }
  }

  /** Esclude l'ultima finestra finché un altro blocco può ancora alzarne il picco. */
  internal val completeWindows get() = completed

  internal fun maximum(start: Int, end: Int): Float {
    var peak = 0f
    for (window in start until end) peak = maxOf(peak, peaks[window])
    return peak
  }

  fun bars(barCount: Int, timelineMs: Long = 0L): List<Float> {
    val bars = waveformBarCount(barCount)
    val decoded = decodedWindows
    check(decoded > 0)
    val duration = if (timelineMs > 0L) timelineMs.toDouble() * windowsPerSecond / 1000 else decoded
    val values = FloatArray(bars)
    for (bar in values.indices) {
      val start = duration * bar / bars
      if (start >= decoded) break // Il resto dello slider rimane al minimo, anche con una coda parziale.
      val end = ceil(minOf(decoded, duration * (bar + 1) / bars)).toInt()
      // Se una finestra copre più barre (registrazioni brevi), tutte ne condividono il picco.
      values[bar] = maximum(start.toInt(), end)
    }
    return values.normalizedPeaks()
  }
}

/** Zero distingue una barra ancora ignota dal minimo visibile del silenzio misurato. */
internal fun FloatArray.normalizedPeaks(known: Int = size): List<Float> {
  var maximum = MIN_NORMALIZATION_PEAK * 32768f
  for (i in 0 until known) maximum = maxOf(maximum, this[i])
  return List(size) { i -> if (i < known) (this[i] / maximum).coerceIn(0.08f, 1f) else 0f }
}
