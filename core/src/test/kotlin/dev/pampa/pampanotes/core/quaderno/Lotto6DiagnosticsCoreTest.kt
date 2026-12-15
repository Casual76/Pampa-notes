package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.diagnostics.FrameStats
import dev.pampa.pampanotes.core.quaderno.diagnostics.MemorySnapshot
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Status
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSnapshot
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSummary
import dev.pampa.pampanotes.core.quaderno.diagnostics.StorageSnapshot
import org.junit.Assert.*
import org.junit.Test

class Lotto6DiagnosticsCoreTest {

  @Test fun perfSeriesComputesNearestRankPercentilesPreservesAllTimeMaxAcrossWrapAndResets() {
    val series = PerfSeries(capacity = 10)
    assertEquals(PerfSummary.EMPTY, series.summary())

    // I valori negativi vengono ignorati senza alterare la serie.
    series.record(-5_000_000L)
    assertEquals(0L, series.summary().count)

    // Inserisce 10 campioni: 10..100 ms.
    for (i in 1..10) series.record(i * 10_000_000L)
    val first = series.summary()
    assertEquals(10L, first.count)
    assertEquals(10, first.sampleSize)
    assertEquals(50.0, first.p50Ms, 0.001)
    assertEquals(100.0, first.p95Ms, 0.001)
    assertEquals(100.0, first.maxMs, 0.001)
    assertEquals(100.0, first.lastMs, 0.001)

    // Registra un picco (900 ms) poi sovrascrive completamente l'anello con 10 campioni da 20 ms:
    // il picco massimo dall'ultimo azzeramento resta conservato (PROVE.md: riportare anche i peggiori scatti).
    series.record(900_000_000L)
    repeat(10) { series.record(20_000_000L) }
    val wrapped = series.summary()
    assertEquals(21L, wrapped.count)
    assertEquals(10, wrapped.sampleSize)
    assertEquals(20.0, wrapped.p50Ms, 0.001)
    assertEquals(20.0, wrapped.p95Ms, 0.001)
    assertEquals(900.0, wrapped.maxMs, 0.001)

    series.reset()
    assertEquals(PerfSummary.EMPTY, series.summary())
  }

  @Test fun frameStatsRespectsDynamicRefreshRatesAndEvaluatesN7Thresholds() {
    val stats = FrameStats()
    // Ignora fotogrammi o frequenze non valide.
    stats.recordFrame(-1L, 120f)
    stats.recordFrame(5_000_000L, 0f)
    stats.recordFrame(5_000_000L, Float.NaN)
    assertEquals(0L, stats.summary().totalFrames)

    // 19 fotogrammi entro budget a 120 Hz (<= 8,33 ms) e 1 lento (14 ms) -> 95,0% esatto (PASS).
    repeat(19) { stats.recordFrame(6_000_000L, 120f) }
    stats.recordFrame(14_000_000L, 120f)
    val summary = stats.summary()
    assertEquals(20L, summary.totalFrames)
    assertEquals(19L, summary.withinBudgetFrames)
    assertEquals(1L, summary.slowFrames)
    assertEquals(95.0, summary.withinBudgetPercent, 0.001)
    assertEquals(14.0, summary.worstFrameMs, 0.001)
    assertEquals(120f, summary.refreshHz, 0.001f)
    assertEquals(1_000.0 / 120.0, summary.budgetMs, 0.01)

    val open = PerfSeries().apply { record(350_000_000L) }.summary()
    val save = PerfSeries().apply { record(120_000_000L) }.summary()
    val wetOk = PerfSeries().apply { record(12_000_000L) }.summary() // <= 16.67 ms a 120 Hz
    val passSnap = PerfSnapshot(open, save, wetOk, summary, displayHz = 120f)
    assertEquals(N7Status.PASS, passSnap.openStatus)
    assertEquals(N7Status.PASS, passSnap.saveStatus)
    assertEquals(N7Status.PASS, passSnap.wetInkStatus)
    assertEquals(N7Status.PASS, passSnap.frameStatus)
    assertEquals(2_000.0 / 120.0, passSnap.wetInkTargetMs, 0.01)

    // Un altro fotogramma lento porta sotto il 95% -> WARN; wet ink > 16,67 ms a 120 Hz -> WARN.
    stats.recordFrame(22_000_000L, 120f)
    val slowOpen = PerfSeries().apply { record(2_500_000_000L) }.summary()
    val slowSave = PerfSeries().apply { record(650_000_000L) }.summary()
    val slowWet = PerfSeries().apply { record(20_000_000L) }.summary()
    val warnSnap = PerfSnapshot(slowOpen, slowSave, slowWet, stats.summary(), displayHz = 120f)
    assertEquals(N7Status.WARN, warnSnap.openStatus)
    assertEquals(N7Status.WARN, warnSnap.saveStatus)
    assertEquals(N7Status.WARN, warnSnap.wetInkStatus)
    assertEquals(N7Status.WARN, warnSnap.frameStatus)

    // A 60 Hz, 20 ms di wet ink rientra nei 2 intervalli (33,3 ms) -> PASS.
    val snap60 = PerfSnapshot(PerfSummary.EMPTY, PerfSummary.EMPTY, slowWet, FrameStats().summary(), displayHz = 60f)
    assertEquals(N7Status.NO_DATA, snap60.openStatus)
    assertEquals(N7Status.NO_DATA, snap60.saveStatus)
    assertEquals(N7Status.PASS, snap60.wetInkStatus)
    assertEquals(N7Status.NO_DATA, snap60.frameStatus)
    assertEquals(N7Thresholds.wetInkTargetMs(60f), snap60.wetInkTargetMs, 0.01)
  }

  @Test fun anonymousReportFormatsNumericMetricsAndSanitizesControlChars() {
    val open = PerfSeries().apply { record(210_000_000L) }.summary()
    val save = PerfSeries().apply { record(85_000_000L) }.summary()
    val wet = PerfSeries().apply { record(9_500_000L) }.summary()
    val frames = FrameStats().apply {
      repeat(10) { recordFrame(7_000_000L, 120f) }
    }.summary()
    val snap = PerfSnapshot(open, save, wet, frames, displayHz = 120f)
    val report = snap.formatAnonymousReport(
      versionName = "1.4.2-quaderno\nINJECTED",
      wetInkMode = "ACTIVE\r\n",
      memory = MemorySnapshot(javaUsedBytes = 42L shl 20, javaMaxBytes = 512L shl 20, nativeHeapBytes = 18L shl 20),
      storage = StorageSnapshot(storeBytes = 12L shl 20, searchIndexBytes = 2L shl 20, cacheBytes = 1L shl 20),
    )

    assertTrue(report.startsWith("Quaderno N7 · 1.4.2-quadernoINJECTED · 120 Hz"))
    assertTrue(report.contains("Apertura (<= 2000 ms p95) [OK]: n=1 p50=210.0 ms p95=210.0 ms"))
    assertTrue(report.contains("Comando → recuperabile (<= 500 ms p95) [N/D]: 0 campioni"))
    assertTrue(report.contains("Durata dello store: n=1 p50=85.0 ms p95=85.0 ms"))
    assertTrue(report.contains("Penna bagnata (<= 16.7 ms p95, ACTIVE) [OK]"))
    assertTrue(report.contains("Fotogrammi (>= 95% entro 8.3 ms) [OK]: 100.0% (10/10, lenti=0, max=7.0 ms)"))
    assertTrue(report.contains("Memoria: Java 42.0 / 512.0 MiB · Nativa 18.0 MiB"))
    assertTrue(report.contains("Spazio privato: Note 12.0 MiB · Indice 2.0 MiB · Cache 1.0 MiB · Totale 15.0 MiB"))
  }

  @Test fun frameStatsUsesApi31DeadlineBudgetWhilePreservingReal120HzDisplayRate() {
    val stats = FrameStats()
    // Su display 120 Hz con pipeline triple-buffered (FrameMetrics.DEADLINE = 16.7 ms), fotogrammi da 12 ms sono fluidi.
    val deadline120 = 16_666_667L
    repeat(19) { stats.recordFrame(12_000_000L, 120f, deadline120) }
    stats.recordFrame(22_000_000L, 120f, deadline120)
    val summary = stats.summary()
    assertEquals(20L, summary.totalFrames)
    assertEquals(19L, summary.withinBudgetFrames)
    assertEquals(1L, summary.slowFrames)
    assertEquals(95.0, summary.withinBudgetPercent, 0.001)
    assertEquals(120f, summary.refreshHz, 0.001f)
    assertEquals(16.67, summary.budgetMs, 0.05)

    val wetOk = PerfSeries().apply { record(12_000_000L) }.summary()
    val snap = PerfSnapshot(PerfSummary.EMPTY, PerfSummary.EMPTY, wetOk, summary, displayHz = 120f)
    assertEquals(120f, snap.effectiveHz, 0.001f)
    assertEquals(2_000.0 / 120.0, snap.wetInkTargetMs, 0.01)
    assertEquals(N7Status.PASS, snap.frameStatus)
    assertEquals(N7Status.PASS, snap.wetInkStatus)
    val report = snap.formatAnonymousReport("1.4.2-quaderno", "ACTIVE")
    assertTrue(report.startsWith("Quaderno N7 · 1.4.2-quaderno · 120 Hz"))
    assertTrue(report.contains("Penna bagnata (<= 16.7 ms p95, ACTIVE) [OK]"))
    assertTrue(report.contains("Fotogrammi (>= 95% entro 16.7 ms) [OK]: 95.0% (19/20, lenti=1, max=22.0 ms)"))

    // Misto di fotogrammi con DEADLINE valido e ripiego a intervallo display: budget medio coerente su tutti i campioni.
    val mixed = FrameStats()
    mixed.recordFrame(12_000_000L, 120f, 16_666_667L)
    mixed.recordFrame(6_000_000L, 120f, 0L)
    val mixedSummary = mixed.summary()
    assertEquals(2L, mixedSummary.withinBudgetFrames)
    assertEquals(12.5, mixedSummary.budgetMs, 0.05)
  }
}
