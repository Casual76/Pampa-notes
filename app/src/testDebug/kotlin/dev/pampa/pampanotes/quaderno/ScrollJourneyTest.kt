package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Status
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import org.junit.Assert.*
import org.junit.Test

class ScrollJourneyTest {
  private fun run(
    samples: Int = 170, changesDrawn: Int = 170, late: Int = 0, losses: Int = 0,
    close: Boolean = true, duration: Long = 6_000_000L,
  ): ScrollJourney {
    val journey = ScrollJourney(170, PerfSeries(), PerfSeries())
    repeat(170) { i ->
      journey.change(1000L + i * 10L)
      if (i < changesDrawn) journey.drew()
    }
    journey.finish(2700)
    repeat(samples) { i ->
      val value = if (i < late) 12_000_000L else duration
      journey.report(1000L + i * 10L, value, 1_000_000L, 120f, 0, 0)
    }
    if (close) journey.report(2700, -1, 0, 120f, 0, losses)
    return journey
  }

  @Test fun oneReportCannotCertifyAWholeTrip() {
    val one = run(samples = 1)
    assertEquals(169, one.unmeasured)
    assertEquals(N7Status.NO_DATA, one.verdict())
    assertEquals(N7Status.NO_DATA, run(duration = 0).verdict())
    assertEquals(N7Status.NO_DATA, run(changesDrawn = 169).verdict())
    assertEquals(N7Status.NO_DATA, run(close = false).verdict())
    assertEquals(N7Status.PASS, run().verdict())
  }

  @Test fun aLaterReportCanStillDescribeMissedFrames() {
    val missing = run(samples = 161, losses = 9)
    assertEquals(N7Status.NO_DATA, missing.verdict())
    assertEquals(9L, missing.summary().lostReports)
    assertEquals(N7Status.NO_DATA, run(samples = 161).verdict())
    assertEquals(N7Status.PASS, run(samples = 162, losses = 8).verdict())
    assertEquals(N7Status.WARN, run(late = 9).verdict())
    assertEquals(N7Status.PASS, run(late = 8).verdict())
  }

  @Test fun repeatDrawsCannotHideMissingMeasurementsOrMissingViews() {
    val journey = ScrollJourney(2, PerfSeries(), PerfSeries())
    journey.change(10)
    repeat(5) { journey.drew() }
    journey.change(20)
    journey.finish(30)
    for (i in 0..15) journey.report(5L + i, 5_000_000L, 20, 120f, 0, 0)
    assertEquals(5, journey.draws)
    assertEquals(1, journey.covered)
    assertEquals(2, journey.summary().totalFrames.toInt())
    journey.report(30, 0, 0, 120f, 0, 0)
    assertEquals(N7Status.NO_DATA, journey.verdict())
    val incomplete = ScrollJourney(2, PerfSeries(), PerfSeries())
    incomplete.change(10)
    incomplete.drew()
    incomplete.change(20)
    incomplete.drew()
    incomplete.finish(30)
    for (i in 0..9) incomplete.report(10L + i, 5_000_000L, 20, 120f, 0, 0)
    incomplete.report(35, 0, 0, 120f, 0, 1)
    assertEquals(1L, incomplete.summary().totalFrames)
    assertEquals(N7Status.NO_DATA, incomplete.verdict())
  }

  @Test fun brokenTimersAreNotMeasurements() {
    val journey = ScrollJourney(3, PerfSeries(), PerfSeries())
    repeat(3) { i -> journey.change(10L * (i + 1)); journey.drew() }
    journey.finish(40)
    journey.report(10, 1, 2_000_000L, 120f, 0, 0)
    journey.report(20, 6_000_000L, -1, 120f, 0, 0)
    journey.report(30, 6_000_000L, 3, Float.NaN, 0, 0)
    journey.report(40, 6_000_000L, 3, 60f, 0, 0)
    assertEquals(0L, journey.summary().totalFrames)
    assertEquals(N7Status.NO_DATA, journey.verdict())
  }

  @Test fun earlierLossesCannotExplainLaterInvalidReadings() {
    val journey = ScrollJourney(40, PerfSeries(), PerfSeries())
    repeat(40) { i ->
      val stamp = (i + 1) * 10L
      journey.change(stamp)
      journey.drew()
      journey.report(stamp, if (i < 38) 6_000_000L else 0L, 5, 120f, 0, if (i == 8) 2 else 0)
    }
    journey.finish(410)
    journey.report(410, 0, 0, 120f, 0, 0)
    assertEquals(2L, journey.lostReports)
    assertEquals(4L, journey.summary().lostReports)
    assertEquals(N7Status.NO_DATA, journey.verdict())
  }

  @Test fun evenAReportWithoutAUsableTimestampCanSignalLosses() {
    val journey = ScrollJourney(40, PerfSeries(), PerfSeries())
    repeat(40) { i ->
      val stamp = (i + 1) * 10L
      journey.change(stamp)
      journey.drew()
      journey.report(if (i == 8) -1 else stamp, 6_000_000L, 5, 120f, 0, if (i == 8) 10 else 0)
    }
    journey.finish(410)
    journey.report(410, 0, 0, 120f, 0, 0)
    assertEquals(10L, journey.lostReports)
    assertEquals(N7Status.NO_DATA, journey.verdict())
  }
}
