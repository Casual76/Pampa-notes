package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.voiceexport.AudioWaveform
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformCache
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformPeaks
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoGAppTest {
  @get:Rule val temp = TemporaryFolder()
  private val digest = "a".repeat(64)
  private val values = List(16) { if (it == 8) 1f else 0.08f }
  private val directory get() = File(temp.root, "quaderno-waveforms")

  @Test fun peaksFollowSilenceToneSilenceAcrossBlocks() {
    val peaks = WaveformPeaks()
    val samples = ShortArray(48_000) { if (it in 16_000 until 32_000) Short.MIN_VALUE else 0 }
    for (i in samples.indices step 1024) {
      peaks.add(samples.copyOfRange(i, minOf(i + 1024, samples.size)), 16_000)
    }
    val wave = peaks.bars(30)
    assertEquals(List(30) { if (it in 10..19) 1f else 0.08f }, wave)
  }

  @Test fun changingRateKeepsTimeIncludingAnUnfinishedWindow() {
    val peaks = WaveformPeaks()
    // 975 ms a 8 kHz e 25 ms a 48 kHz completano il primo secondo.
    peaks.add(ShortArray(7_800), 8_000)
    peaks.add(ShortArray(1_200), 48_000)
    peaks.add(ShortArray(48_000) { -16_000 }, 48_000)
    assertEquals(List(40) { if (it < 20) 0.08f else 1f }, peaks.bars(40))
  }

  @Test fun silentAudioStaysAtTheFloorAndBarCountIsBounded() {
    val peaks = WaveformPeaks()
    peaks.add(ShortArray(11_025), 11_025)
    assertEquals(List(16) { 0.08f }, peaks.bars(-1))
    assertEquals(List(128) { 0.08f }, peaks.bars(200))
  }

  @Test fun veryShortBlockIncludesItsLastSample() {
    val peaks = WaveformPeaks()
    peaks.add(shortArrayOf(0, 0, Short.MIN_VALUE), 44_100)
    assertEquals(List(64) { 1f }, peaks.bars(64))
  }

  @Test fun cacheRoundTripsAndSeparatesVersionsDigestsAndBarCounts() {
    val cache = WaveformCache(temp.root, allowed = true, version = 1)
    cache.write(digest, values)
    assertEquals(values, WaveformCache(temp.root, allowed = true, version = 1).read(digest, 16))
    assertNull(cache.read(digest, 32))
    assertNull(cache.read("b".repeat(64), 16))
    assertNull(WaveformCache(temp.root, allowed = true, version = 2).read(digest, 16))
    assertFalse(directory.listFiles()!!.single().name.endsWith(".tmp"))
  }

  @Test fun cacheDeletesTruncatedAndDamagedEntries() {
    val cache = WaveformCache(temp.root, allowed = true)
    cache.write(digest, values)
    val file = directory.listFiles()!!.single()
    file.writeBytes(byteArrayOf(1))
    assertNull(cache.read(digest, 16))
    assertFalse(file.exists())
    cache.write(digest, values)
    val bytes = file.readBytes()
    // Cambia un bit del picco centrale senza uscire dall'intervallo ammesso.
    val peakOffset = 8 * Float.SIZE_BYTES
    bytes[peakOffset] = (bytes[peakOffset].toInt() xor 1).toByte()
    file.writeBytes(bytes)
    assertNull(cache.read(digest, 16))
    assertFalse(file.exists())
  }

  @Test fun cacheEvictsOldestByModificationTime() {
    val cache = WaveformCache(temp.root, allowed = true, maxEntries = 2)
    cache.write(digest, values)
    assertTrue(directory.listFiles()!!.single().setLastModified(1_000L))
    cache.write("b".repeat(64), values)
    cache.write("c".repeat(64), values)
    assertEquals(2, directory.listFiles()!!.size)
    assertNull(cache.read(digest, 16))
    assertEquals(values, cache.read("b".repeat(64), 16))
    assertEquals(values, cache.read("c".repeat(64), 16))
  }

  @Test fun disabledCacheNeitherReadsNorWritesEvenForAKnownDigest() {
    val disabled = WaveformCache(temp.root, allowed = false)
    disabled.write(digest, values)
    assertFalse(directory.exists())
    val enabled = WaveformCache(temp.root, allowed = true)
    enabled.write(digest, values)
    assertNull(disabled.read(digest, 16))
    disabled.write(digest, List(16) { 1f })
    assertEquals(values, enabled.read(digest, 16))
  }

  @Test fun sweepRemovesAbandonedTempsAndKeepsCompleteEntries() {
    val cache = WaveformCache(temp.root, allowed = true)
    cache.write(digest, values)
    val audio = temp.newFile("wave-abandoned.tmp")
    val partial = File(directory, "partial.tmp").apply { createNewFile() }
    AudioWaveform.sweepAbandoned(temp.root)
    assertFalse(audio.exists())
    assertFalse(partial.exists())
    assertEquals(values, cache.read(digest, 16))
  }

  @Test(expected = CancellationException::class)
  fun cancellationDuringDecodingSkipsPacketFallbackAndCache() {
    val file = temp.newFile().apply { writeBytes(ByteArray(32)) }
    var checks = 0
    RandomAccessFile(file, "r").use { raf ->
      AudioWaveform.extractFromRaf(raf, durationMs = 1000, bars = 16,
        checkActive = {
          assertEquals("Nessun ripiego dopo l'annullamento", 1, ++checks)
          throw CancellationException()
        },
        onPeaks = { fail("Nessuna scrittura dopo l'annullamento") },
        decode = { _, sink -> sink(shortArrayOf(1), 16_000) })
    }
  }
}
