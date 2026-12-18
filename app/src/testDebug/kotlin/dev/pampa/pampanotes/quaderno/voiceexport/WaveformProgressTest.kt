package dev.pampa.pampanotes.quaderno.voiceexport

import org.junit.Assert.*
import org.junit.Test

class WaveformProgressTest {
  @Test fun estimatesAndDecodedBarsUseOneScaleUntilTheFullResultArrives() {
    val progress = WaveformProgress(16, 160_000)
    val sample = IntArray(16) { 4096 }.also { it[1] = 16384 }
    val first = requireNotNull(progress.initial(sample))
    assertEquals(0, first.decoded)
    assertTrue(first.sampled)
    assertEquals(0.25f, first.peaks.first(), .0001f)
    val peaks = WaveformPeaks()
    peaks.add(ShortArray(10_000) { 8192 }, 1000)
    val next = requireNotNull(progress.update(peaks, 0))
    assertEquals(1, next.decoded)
    assertEquals(.5f, next.peaks.first(), .0001f)
    assertEquals(1f, next.peaks[1], .0001f)
    peaks.add(ShortArray(10_000), 1000)
    val more = requireNotNull(progress.update(peaks, 300_000_000))
    assertEquals(2, more.decoded)
    assertEquals(1f, more.peaks.first(), .0001f)
    assertEquals(.08f, more.peaks[1], .0001f)
    assertEquals(.5f, more.peaks[2], .0001f)
    assertEquals(1f, next.peaks[1], .0001f)
  }

  @Test fun unsampledTailIsUnknownAndAFirstBarWaitsForItsLastWindow() {
    val progress = WaveformProgress(16, 160_000)
    val peaks = WaveformPeaks()
    peaks.add(ShortArray(9999), 1000)
    assertNull(progress.update(peaks, 1))
    peaks.add(shortArrayOf(Short.MIN_VALUE), 1000)
    val first = requireNotNull(progress.update(peaks, 2))
    assertEquals(1, first.decoded)
    assertFalse(first.sampled)
    assertEquals(1f, first.peaks.first(), .0001f)
    assertTrue(first.peaks.drop(1).all { it == 0f })
    peaks.add(ShortArray(10_000), 1000)
    assertNull(progress.update(peaks, 250_000_001))
    assertEquals(2, requireNotNull(progress.update(peaks, 250_000_002)).decoded)
    assertNull(progress.update(peaks, 600_000_000))
  }

  @Test fun aShortPulseBetweenProbesReplacesTheEstimateAndDoesNotChangeTheFinal() {
    val progress = WaveformProgress(64, 3_600_000)
    val peaks = WaveformPeaks()
    val pcm = ShortArray(56_250)
    pcm[10] = Short.MIN_VALUE
    val sampled = requireNotNull(progress.initial(IntArray(64)))
    assertTrue(sampled.peaks.all { it == .08f })
    repeat(64) { i ->
      peaks.add(pcm, 1000)
      val current = requireNotNull(progress.update(peaks, i * 1_000_000_000L))
      assertEquals(i + 1, current.decoded)
      assertTrue(current.peaks.take(i + 1).all { it == 1f })
      assertTrue(current.peaks.drop(i + 1).all { it == .08f })
      if (i == 63) assertEquals(peaks.bars(64), current.peaks)
    }
  }

  @Test fun invalidPreviewsNeverMasqueradeAsMeasuredSilence() {
    for (sample in listOf(IntArray(0), IntArray(16) { -1 }, IntArray(16) { 32769 })) {
      assertNull(WaveformProgress(16, 160_000).initial(sample))
    }
  }
}
