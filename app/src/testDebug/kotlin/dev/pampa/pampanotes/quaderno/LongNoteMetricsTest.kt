package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Status
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import org.junit.Assert.*
import org.junit.Test

class LongNoteMetricsTest {
  @Test fun diagnosticSeparatesQueuePreparationAndReturnInBoundedSeries() {
    QuadernoMetrics.reset()
    try {
      val sample = SaveTiming(3, 10_000_000, 160_000_000, 320_000_000, 550_000_000, 620_000_000)
      QuadernoMetrics.recordAttempt(sample.copy(savedNs = null))
      assertEquals(0L, QuadernoMetrics.snapshot().commandPrepared.count)
      repeat(PerfSeries.DEFAULT_CAPACITY + 1) { QuadernoMetrics.recordAttempt(sample) }
      val snapshot = QuadernoMetrics.snapshot()
      assertEquals(PerfSeries.DEFAULT_CAPACITY, snapshot.commandSaved.sampleSize)
      assertEquals(PerfSeries.DEFAULT_CAPACITY, snapshot.commandPrepared.sampleSize)
      assertEquals(300.0, snapshot.save.p95Ms, 0.0)
      assertEquals(540.0, snapshot.commandPrepared.p95Ms, 0.0)
      assertEquals(610.0, snapshot.commandSaved.p50Ms, 0.0)
      assertEquals(N7Status.WARN, snapshot.preparedStatus)
      val report = snapshot.formatAnonymousReport("test", "ACTIVE")
      val threshold = report.lineSequence().single { it.contains("500 ms p95") }
      assertTrue(threshold.startsWith("Comando → recuperabile (<= 500 ms p95) [SOPRA SOGLIA]"))
      assertTrue(threshold.contains("p95=540.0 ms"))
      assertTrue(report.lineSequence().single { it.startsWith("Comando → salvato") }.contains("p95=610.0 ms"))
      assertTrue(report.lineSequence().single { it.startsWith("Durata dello store") }.contains("p95=300.0 ms"))
    } finally { QuadernoMetrics.reset() }
    assertEquals(0L, QuadernoMetrics.snapshot().commandPrepared.count)
    assertEquals(0L, QuadernoMetrics.snapshot().commandSaved.count)
  }
}
