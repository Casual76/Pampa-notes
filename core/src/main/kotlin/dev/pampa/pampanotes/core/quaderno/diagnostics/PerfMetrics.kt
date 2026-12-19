package dev.pampa.pampanotes.core.quaderno.diagnostics

import java.util.Locale
import kotlin.math.ceil

/**
 * Soglie iniziali di prestazione definite in `docs/quaderno/PROVE.md` («Come misurare, non soltanto guardare»).
 * Tutte le misure sono rigorosamente offline, in memoria e prive di qualunque dato personale o contenuto di note.
 */
object N7Thresholds {
  /** Prima zona utilizzabile all'apertura di una nota: p95 <= 2.000 ms. */
  const val OPEN_P95_TARGET_MS: Double = 2_000.0

  /** Salvataggio durevole dal comando concluso: p95 <= 500 ms. */
  const val SAVE_P95_TARGET_MS: Double = 500.0

  /** Scorrimento del foglio: almeno il 95% dei fotogrammi entro il tempo di un intervallo di schermo. */
  const val FRAMES_WITHIN_TARGET_PCT: Double = 95.0

  /** Penna istantanea (strato bagnato): p95 entro 2 intervalli di schermo (es. ~16,7 ms a 120 Hz, ~33,3 ms a 60 Hz). */
  const val WET_INK_TARGET_FRAMES: Double = 2.0

  const val MIN_REFRESH_HZ: Float = 24f
  const val MAX_REFRESH_HZ: Float = 240f
  const val DEFAULT_REFRESH_HZ: Float = 60f

  fun frameBudgetMs(refreshHz: Float): Double {
    val hz = if (refreshHz.isFinite() && refreshHz > 0f) refreshHz.coerceIn(MIN_REFRESH_HZ, MAX_REFRESH_HZ)
    else DEFAULT_REFRESH_HZ
    return 1_000.0 / hz.toDouble()
  }

  fun wetInkTargetMs(refreshHz: Float): Double = frameBudgetMs(refreshHz) * WET_INK_TARGET_FRAMES
}

enum class N7Status { NO_DATA, PASS, WARN }

data class PerfSummary(
  val count: Long,
  val sampleSize: Int,
  val lastMs: Double,
  val p50Ms: Double,
  val p95Ms: Double,
  val maxMs: Double,
) {
  companion object {
    val EMPTY = PerfSummary(count = 0L, sampleSize = 0, lastMs = 0.0, p50Ms = 0.0, p95Ms = 0.0, maxMs = 0.0)
  }
}

/**
 * Serie circolare a capacità fissa in nanosecondi con calcolo dei percentili (nearest-rank) a zero allocazioni
 * sul percorso di scrittura. Conserva anche il picco massimo dall'ultimo azzeramento (`allTimeMaxNs`).
 */
class PerfSeries(private val capacity: Int = DEFAULT_CAPACITY) {
  init {
    require(capacity in 1..MAX_CAPACITY) { "Capacità fuori intervallo: $capacity" }
  }

  private val samples = LongArray(capacity)
  private var head = 0
  private var size = 0
  private var totalCount = 0L
  private var lastNs = 0L
  private var allTimeMaxNs = 0L

  @Synchronized
  fun record(durationNs: Long) {
    if (durationNs < 0L) return
    samples[head] = durationNs
    head = (head + 1) % capacity
    if (size < capacity) size++
    totalCount++
    lastNs = durationNs
    if (durationNs > allTimeMaxNs) allTimeMaxNs = durationNs
  }

  @Synchronized
  fun summary(): PerfSummary {
    if (size == 0) return PerfSummary.EMPTY
    val sorted = LongArray(size)
    if (size < capacity) {
      System.arraycopy(samples, 0, sorted, 0, size)
    } else {
      System.arraycopy(samples, 0, sorted, 0, capacity)
    }
    sorted.sort()
    return PerfSummary(
      count = totalCount,
      sampleSize = size,
      lastMs = lastNs / NANOS_PER_MS,
      p50Ms = percentileMs(sorted, 0.50),
      p95Ms = percentileMs(sorted, 0.95),
      maxMs = allTimeMaxNs / NANOS_PER_MS,
    )
  }

  @Synchronized
  fun reset() {
    samples.fill(0L)
    head = 0
    size = 0
    totalCount = 0L
    lastNs = 0L
    allTimeMaxNs = 0L
  }

  companion object {
    const val DEFAULT_CAPACITY = 128
    const val MAX_CAPACITY = 4096
    private const val NANOS_PER_MS = 1_000_000.0

    internal fun percentileMs(sorted: LongArray, p: Double): Double {
      if (sorted.isEmpty()) return 0.0
      val rank = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
      return sorted[rank - 1] / NANOS_PER_MS
    }
  }
}

data class FrameSummary(
  val totalFrames: Long,
  val withinBudgetFrames: Long,
  val slowFrames: Long,
  val withinBudgetPercent: Double,
  val worstFrameMs: Double,
  val refreshHz: Float,
  val budgetMs: Double,
  val lostReports: Long = 0L,
  val deadlineFrames: Long = 0L,
  val variableBudget: Boolean = false,
) {
  /** Truncate to the displayed tenth so a value below the target never rounds up to it. */
  val displayPercent: Double get() = if (totalFrames == 0L) 0.0
    else kotlin.math.floor(withinBudgetFrames * 1000.0 / totalFrames) / 10.0

  // A missing report says nothing about whether the corresponding frame was slow.
  internal val status: N7Status get() {
    if (totalFrames == 0L) return N7Status.NO_DATA
    val target = N7Thresholds.FRAMES_WITHIN_TARGET_PCT * (totalFrames + lostReports)
    return when {
      withinBudgetFrames * 100.0 >= target -> N7Status.PASS
      (withinBudgetFrames + lostReports) * 100.0 < target -> N7Status.WARN
      else -> N7Status.NO_DATA
    }
  }

  companion object {
    val EMPTY = FrameSummary(
      totalFrames = 0L,
      withinBudgetFrames = 0L,
      slowFrames = 0L,
      withinBudgetPercent = 100.0,
      worstFrameMs = 0.0,
      refreshHz = N7Thresholds.DEFAULT_REFRESH_HZ,
      budgetMs = N7Thresholds.frameBudgetMs(N7Thresholds.DEFAULT_REFRESH_HZ),
    )
  }
}

/**
 * Contatori thread-safe di fluidità del foglio.
 * Su API 31+ valuta ogni fotogramma contro il `budgetNs` effettivo concesso dalla pipeline (`FrameMetrics.DEADLINE`),
 * allineato a `JankStatsApi31Impl` e `PROVE.md`, conservando comunque la frequenza reale del display (`Display.refreshRate`).
 * Quando `budgetNs <= 0` (API < 31 o prove sintetiche), usa l'intervallo teorico `1000 / Hz`.
 */
class FrameStats {
  private var totalFrames = 0L
  private var withinBudgetFrames = 0L
  private var slowFrames = 0L
  private var worstFrameNs = 0L
  private var lastRefreshHz = N7Thresholds.DEFAULT_REFRESH_HZ
  private var deadlineFrames = 0L
  private var firstBudgetNs = 0L
  private var variableBudget = false
  private var effectiveBudgetSumNs = 0L
  private var missing = 0L

  @Synchronized
  fun recordFrame(durationNs: Long, refreshHz: Float, budgetNs: Long = 0L, lostReports: Int = 0) {
    missing += lostReports.coerceAtLeast(0)
    if (durationNs <= 0L || !refreshHz.isFinite() || refreshHz <= 0f) return
    val hz = refreshHz.coerceIn(N7Thresholds.MIN_REFRESH_HZ, N7Thresholds.MAX_REFRESH_HZ)
    val intervalNs = (1_000_000_000.0 / hz.toDouble()).toLong()
    val effectiveBudgetNs = if (budgetNs in 1L..MAX_DEADLINE_NS) {
      deadlineFrames++
      budgetNs
    } else {
      intervalNs
    }
    if (totalFrames == 0L) firstBudgetNs = effectiveBudgetNs
    else if (firstBudgetNs != effectiveBudgetNs) variableBudget = true
    effectiveBudgetSumNs += effectiveBudgetNs
    lastRefreshHz = hz
    totalFrames++
    if (durationNs <= effectiveBudgetNs) withinBudgetFrames++ else slowFrames++
    if (durationNs > worstFrameNs) worstFrameNs = durationNs
  }

  @Synchronized
  fun summary(): FrameSummary {
    if (totalFrames == 0L) return FrameSummary.EMPTY.copy(lostReports = missing)
    val pct = (withinBudgetFrames.toDouble() * 100.0) / totalFrames.toDouble()
    val reportedBudgetMs = (effectiveBudgetSumNs.toDouble() / totalFrames.toDouble()) / 1_000_000.0
    return FrameSummary(
      totalFrames = totalFrames,
      withinBudgetFrames = withinBudgetFrames,
      slowFrames = slowFrames,
      withinBudgetPercent = pct,
      worstFrameMs = worstFrameNs / 1_000_000.0,
      refreshHz = lastRefreshHz,
      budgetMs = reportedBudgetMs,
      lostReports = missing,
      deadlineFrames = deadlineFrames,
      variableBudget = variableBudget,
    )
  }

  @Synchronized
  fun reset() {
    totalFrames = 0L
    withinBudgetFrames = 0L
    slowFrames = 0L
    worstFrameNs = 0L
    lastRefreshHz = N7Thresholds.DEFAULT_REFRESH_HZ
    deadlineFrames = 0L
    firstBudgetNs = 0L
    variableBudget = false
    effectiveBudgetSumNs = 0L
    missing = 0L
  }

  companion object {
    const val MAX_DEADLINE_NS = 500_000_000L
  }
}

data class MemorySnapshot(
  val javaUsedBytes: Long,
  val javaMaxBytes: Long,
  val nativeHeapBytes: Long,
  val processPssBytes: Long? = null,
  val graphicsBytes: Long? = null,
)

data class StorageSnapshot(
  val storeBytes: Long,
  val searchIndexBytes: Long,
  val cacheBytes: Long,
) {
  val totalBytes: Long get() = storeBytes + searchIndexBytes + cacheBytes
}

data class PerfSnapshot(
  val open: PerfSummary,
  val save: PerfSummary,
  val wetInk: PerfSummary,
  val frames: FrameSummary,
  val displayHz: Float,
  val commandPrepared: PerfSummary = PerfSummary.EMPTY,
  val commandSaved: PerfSummary = PerfSummary.EMPTY,
  val inkJournal: PerfSummary = PerfSummary.EMPTY,
) {
  val openStatus: N7Status
    get() = when {
      open.count == 0L -> N7Status.NO_DATA
      open.p95Ms <= N7Thresholds.OPEN_P95_TARGET_MS -> N7Status.PASS
      else -> N7Status.WARN
    }

  private fun saveStatusFor(series: PerfSummary) = when {
    series.count == 0L -> N7Status.NO_DATA
    series.p95Ms <= N7Thresholds.SAVE_P95_TARGET_MS -> N7Status.PASS
    else -> N7Status.WARN
  }

  val saveStatus: N7Status get() = saveStatusFor(save)
  val preparedStatus: N7Status get() = saveStatusFor(commandPrepared)
  val inkJournalStatus: N7Status get() = saveStatusFor(inkJournal)

  val wetInkTargetMs: Double
    get() = N7Thresholds.wetInkTargetMs(effectiveHz)

  val wetInkStatus: N7Status
    get() = when {
      wetInk.count == 0L -> N7Status.NO_DATA
      wetInk.p95Ms <= wetInkTargetMs -> N7Status.PASS
      else -> N7Status.WARN
    }

  val frameStatus: N7Status get() = frames.status

  val effectiveHz: Float
    get() = when {
      frames.totalFrames > 0L -> frames.refreshHz
      displayHz.isFinite() && displayHz > 0f -> displayHz.coerceIn(N7Thresholds.MIN_REFRESH_HZ, N7Thresholds.MAX_REFRESH_HZ)
      else -> N7Thresholds.DEFAULT_REFRESH_HZ
    }

  /**
   * Formatta un riepilogo anonimo di soli numeri (zero titoli, zero ID, zero percorsi locali) pronto da copiare
   * negli appunti durante il collaudo N7 su dispositivo fisico.
   */
  fun formatAnonymousReport(
    versionName: String,
    wetInkMode: String,
    memory: MemorySnapshot? = null,
    storage: StorageSnapshot? = null,
  ): String = buildString {
    val cleanVersion = versionName.filter { !it.isISOControl() }.take(64)
    val cleanMode = wetInkMode.filter { !it.isISOControl() }.take(32)
    appendLine("Quaderno N7 · $cleanVersion · ${String.format(Locale.US, "%.0f", effectiveHz)} Hz")
    appendLine("Apertura (<= 2000 ms p95) [${statusTag(openStatus)}]: ${formatSeries(open)}")
    appendLine("Tratto → registro (<= 500 ms p95) [${statusTag(inkJournalStatus)}] · ${formatSeries(inkJournal)}")
    appendLine("Comando → PN preparato (<= 500 ms p95) [${statusTag(preparedStatus)}]: ${formatSeries(commandPrepared)}")
    appendLine("Comando → salvato: ${formatSeries(commandSaved)}")
    appendLine("Durata dello store: ${formatSeries(save)}")
    appendLine(
      "Penna bagnata (<= ${String.format(Locale.US, "%.1f", wetInkTargetMs)} ms p95, $cleanMode) " +
        "[${statusTag(wetInkStatus)}]: ${formatSeries(wetInk)}",
    )
    if (frames.totalFrames == 0L) {
      appendLine("Fotogrammi (>= 95% entro budget) [N/D]: 0 campioni")
    } else {
      val time = String.format(Locale.US, "%.1f", frames.budgetMs)
      val limit = if (frames.variableBudget) "puntuali, budget medio $time ms" else "entro $time ms"
      val frameTag = if (frameStatus == N7Status.WARN) "SOTTO SOGLIA" else statusTag(frameStatus)
      appendLine(
        "Fotogrammi (>= 95% $limit) [$frameTag]: " +
          String.format(Locale.US, "%.1f", frames.displayPercent) + "% " +
          "(${frames.withinBudgetFrames}/${frames.totalFrames}, lenti=${frames.slowFrames}, " +
          "max=${String.format(Locale.US, "%.1f", frames.worstFrameMs)} ms)",
      )
    }
    if (frames.lostReports > 0) {
      appendLine("Misure dei fotogrammi mancanti=" + frames.lostReports + " · percentuale sui dati ricevuti")
    }
    if (memory != null) {
      appendLine(
        "Memoria: Java ${formatMiB(memory.javaUsedBytes)} / ${formatMiB(memory.javaMaxBytes)} MiB · " +
          "Nativa ${formatMiB(memory.nativeHeapBytes)} MiB",
      )
    }
    memory?.processPssBytes?.let { appendLine("Processo · PSS " + formatMiB(it) + " MiB") }
    memory?.graphicsBytes?.let { appendLine("Grafica " + formatMiB(it) + " MiB") }
    if (storage != null) {
      appendLine(
        "Spazio privato: Note ${formatMiB(storage.storeBytes)} MiB · " +
          "Indice ${formatMiB(storage.searchIndexBytes)} MiB · " +
          "Cache ${formatMiB(storage.cacheBytes)} MiB · " +
          "Totale ${formatMiB(storage.totalBytes)} MiB",
      )
    }
  }.trimEnd()

  companion object {
    private fun statusTag(status: N7Status): String = when (status) {
      N7Status.NO_DATA -> "N/D"
      N7Status.PASS -> "OK"
      N7Status.WARN -> "SOPRA SOGLIA"
    }

    private fun formatSeries(s: PerfSummary): String =
      if (s.count == 0L) "0 campioni"
      else String.format(
        Locale.US,
        "n=%d p50=%.1f ms p95=%.1f ms max=%.1f ms last=%.1f ms",
        s.count, s.p50Ms, s.p95Ms, s.maxMs, s.lastMs,
      )

    internal fun formatMiB(bytes: Long): String =
      String.format(Locale.US, "%.1f", bytes.coerceAtLeast(0L) / (1024.0 * 1024.0))
  }
}
