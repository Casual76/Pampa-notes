package dev.pampa.pampanotes.core.quaderno.diagnostics

import org.junit.Assert.*
import org.junit.Test

class FrameCoverageTest {
  private fun FrameStats.report(): PerfSnapshot = PerfSnapshot(
    PerfSummary.EMPTY, PerfSummary.EMPTY, PerfSummary.EMPTY, summary(), displayHz = 120f,
  )

  @Test fun noVerdictIfMissingReportsCouldReverseAPass() {
    val stats = FrameStats()
    repeat(18) { stats.recordFrame(7_000_000L, 120f) }
    stats.recordFrame(7_000_000L, 120f, 0, lostReports = 2)
    val result = stats.report()
    assertEquals(N7Status.NO_DATA, result.frameStatus)
    assertEquals(19L, result.frames.totalFrames)
    assertEquals(19L, result.frames.withinBudgetFrames)
    assertEquals(0L, result.frames.slowFrames)
    assertEquals(100.0, result.frames.withinBudgetPercent, .0001)
    assertEquals(2L, result.frames.lostReports)
    val text = result.formatAnonymousReport("1", "active")
    assertTrue(text.contains("mancanti=2"))
    assertTrue(text.contains("19/19"))
    assertFalse(text.lineSequence().first { it.startsWith("Fotogrammi") }.contains("[OK]"))
  }

  @Test fun aMissingReportCouldAlsoPreventAnUnjustifiedWarning() {
    val stats = FrameStats()
    repeat(18) { stats.recordFrame(7_000_000L, 120f) }
    stats.recordFrame(12_000_000L, 120f, 0, lostReports = 1)
    assertEquals(N7Status.NO_DATA, stats.report().frameStatus)
    stats.recordFrame(12_000_000L, 120f)
    assertEquals(N7Status.WARN, stats.report().frameStatus)
  }

  @Test fun exactlyNinetyFivePercentEvenInTheWorstCaseIsAPass() {
    val stats = FrameStats()
    repeat(18) { stats.recordFrame(7_000_000L, 120f) }
    stats.recordFrame(7_000_000L, 120f, 0, lostReports = 1)
    assertEquals(N7Status.PASS, stats.report().frameStatus)
  }

  @Test fun reportedMeanBudgetIncludesMixedRefreshRatesEvenOnOlderAndroid() {
    val stats = FrameStats()
    stats.recordFrame(11_000_000L, 60f)
    stats.recordFrame(11_000_000L, 120f)
    assertEquals(12.5, stats.summary().budgetMs, .0001)
    assertEquals(120f, stats.summary().refreshHz, 0f)
    assertEquals(1L, stats.summary().withinBudgetFrames)
    assertEquals(1L, stats.summary().slowFrames)
    stats.recordFrame(11_000_000L, 120f, 16_666_667L)
    assertEquals(13.889, stats.summary().budgetMs, .001)
    assertEquals(2L, stats.summary().withinBudgetFrames)
    assertEquals(1L, stats.summary().deadlineFrames)
  }

  @Test fun missedReportsAreIndependentOfTheValidityOfTheFollowingFrame() {
    val stats = FrameStats()
    stats.recordFrame(-1L, 60f, 0, lostReports = Int.MAX_VALUE)
    stats.recordFrame(-1L, 60f, 0, lostReports = 2)
    stats.recordFrame(-1L, 60f, 0, lostReports = -8)
    val empty = stats.report()
    assertEquals(N7Status.NO_DATA, empty.frameStatus)
    assertEquals(0L, empty.frames.totalFrames)
    assertEquals(Int.MAX_VALUE + 2L, empty.frames.lostReports)
    assertTrue(empty.formatAnonymousReport("1", "active").contains("mancanti=2147483649"))
    stats.recordFrame(11_000_000L, 60f)
    assertEquals(N7Status.NO_DATA, stats.report().frameStatus)
    stats.reset()
    assertEquals(FrameSummary.EMPTY, stats.summary())
  }

  @Test fun missingGraphicsCountersAndRealZeroAreDifferent() {
    val snapshot = FrameStats().report()
    val memory = MemorySnapshot(42L shl 20, 512L shl 20, 18L shl 20)
    fun format(mem: MemorySnapshot) = snapshot.formatAnonymousReport("1", "active", memory = mem)
    assertFalse(format(memory).contains("PSS"))
    val full = format(memory.copy(processPssBytes = 90L shl 20, graphicsBytes = 0))
    assertTrue(full.contains("PSS 90.0 MiB"))
    assertTrue(full.contains("Grafica 0.0 MiB"))
    assertTrue(full.contains("Java 42.0 / 512.0 MiB"))
    assertTrue(full.contains("Nativa 18.0 MiB"))
  }

  @Test fun changingRefreshRatesAreRatedAgainstIndividualBudgets() {
    val stats = FrameStats()
    stats.recordFrame(11_000_000L, 60f)
    stats.recordFrame(11_000_000L, 120f)
    val line = stats.report().formatAnonymousReport("1", "active").lineSequence().single { it.startsWith("Fotogrammi") }
    assertTrue(line, line.contains("budget medio 12.5 ms"))
    assertTrue(line, line.contains("50.0%"))
    assertFalse(line, line.contains("entro 12.5 ms"))
  }

  @Test fun aWarningJustBelowTheTargetDoesNotSayNinetyFivePercent() {
    val stats = FrameStats()
    repeat(113) { stats.recordFrame(5_000_000L, 60f) }
    repeat(6) { stats.recordFrame(21_000_000L, 60f) }
    val snapshot = stats.report()
    assertEquals(N7Status.WARN, snapshot.frameStatus)
    val line = snapshot.formatAnonymousReport("1", "active").lineSequence().single { it.startsWith("Fotogrammi") }
    assertTrue(line, line.contains("94.9%"))
    assertTrue(line, line.contains("113/119"))
  }
}
