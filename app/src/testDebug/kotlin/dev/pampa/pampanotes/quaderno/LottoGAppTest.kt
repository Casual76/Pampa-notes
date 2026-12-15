package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import dev.pampa.pampanotes.quaderno.voiceexport.AudioWaveform
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformCache
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformPeaks
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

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
    assertEquals(975.0, peaks.decodedDurationMs, 0.001)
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

  @Test fun lowMicrophoneNoiseIsNotAmplifiedToFullScale() {
    val peaks = WaveformPeaks()
    peaks.add(ShortArray(16_000) { if (it % 2 == 0) 100 else -300 }, 16_000)
    peaks.bars(16).forEach { assertEquals(300f / 1036f, it, 0.0001f) }
  }

  @Test fun failedDecoderReturnsFallbackWithoutWritingPeaks() {
    val file = temp.newFile().apply { writeBytes(ByteArray(32)) }
    val result = RandomAccessFile(file, "r").use { raf ->
      AudioWaveform.extractFromRaf(raf, durationMs = 1000, bars = 16,
        decode = { _, _ -> throw TranscriptionError.Decode("x") },
        onPeaks = { fail("Il ripiego non va in cache") })
    }
    assertEquals(List(16) { 0.35f }, result)
  }

  @Test fun copyAssetChecksCancellationBetweenBlocksAndCanBeRetried() {
    val store = NotebookStore(temp.newFolder())
    val file = temp.newFile().apply { writeBytes(ByteArray(150_000) { it.toByte() }) }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
    val recording = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 1000)))
    val note = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(asset.sha256 to file))
    val out = ByteArrayOutputStream()
    try {
      store.copyAsset(note.info.id, asset, out) {
        if (out.size() > 0) throw CancellationException()
      }
      fail("La copia doveva fermarsi tra due blocchi")
    } catch (_: CancellationException) {
      assertTrue(out.size().toLong() in 1L until file.length())
    }
    out.reset()
    store.copyAsset(note.info.id, asset, out)
    assertArrayEquals(file.readBytes(), out.toByteArray())
  }

  @Test fun truncatedDecodeLeavesTailAtFloorAndDoesNotEnterCache() {
    val file = temp.newFile().apply { writeBytes(ByteArray(32)) }
    val result = RandomAccessFile(file, "r").use { raf ->
      AudioWaveform.extractFromRaf(raf, durationMs = 2000, bars = 16,
        decode = { _, sink -> sink(ShortArray(16_000) { 5000 }, 16_000) },
        onPeaks = { fail("Una decodifica parziale non va in cache") })
    }
    assertEquals(List(16) { if (it < 8) 1f else 0.08f }, result)
  }

  @Test fun durationToleranceIncludesFivePercentPlusTwoHundredMilliseconds() {
    val file = temp.newFile().apply { writeBytes(ByteArray(32)) }
    for (ms in listOf(1699, 1700, 2300, 2301)) {
      var cached = false
      RandomAccessFile(file, "r").use { raf ->
        AudioWaveform.extractFromRaf(raf, durationMs = 2000, bars = 16,
          decode = { _, sink -> sink(ShortArray(ms * 16) { 5000 }, 16_000) },
          onPeaks = { cached = true })
      }
      assertEquals("Durata decodificata $ms ms", ms in 1700..2300, cached)
    }
  }

  @Test fun cacheRoundTripsAndSeparatesVersionsDigestsAndBarCounts() {
    val cache = WaveformCache(temp.root, allowed = { true }, version = 1)
    cache.write(digest, values)
    assertEquals(values, WaveformCache(temp.root, allowed = { true }, version = 1).read(digest, 16))
    assertNull(cache.read(digest, 32))
    assertNull(cache.read("b".repeat(64), 16))
    assertNull(WaveformCache(temp.root, allowed = { true }, version = 2).read(digest, 16))
    assertFalse(directory.listFiles()!!.single().name.endsWith(".tmp"))
  }

  @Test fun cacheDeletesTruncatedAndDamagedEntries() {
    val cache = WaveformCache(temp.root, allowed = { true })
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

  @Test fun cacheEvictsLeastRecentlyReadEntry() {
    val cache = WaveformCache(temp.root, allowed = { true }, maxEntries = 2)
    cache.write(digest, values)
    assertTrue(directory.listFiles()!!.single().setLastModified(1_000L))
    val other = "b".repeat(64)
    cache.write(other, values)
    assertTrue(directory.listFiles()!!.single { other in it.name }.setLastModified(2_000L))
    assertEquals(values, cache.read(digest, 16))
    cache.write("c".repeat(64), values)
    assertEquals(2, directory.listFiles()!!.size)
    assertEquals(values, cache.read(digest, 16))
    assertNull(cache.read(other, 16))
    assertEquals(values, cache.read("c".repeat(64), 16))
  }

  @Test fun forgetErasesAllVersionsAndBarCountsForSelectedDigestsOnly() {
    val other = "b".repeat(64)
    for (version in listOf(1, 2, 10)) {
      val cache = WaveformCache(temp.root, allowed = { true }, version = version)
      cache.write(digest, values)
      cache.write(digest, values + values)
      cache.write(other, values)
    }
    assertEquals(9, directory.listFiles()!!.size)
    WaveformCache.forget(temp.root, listOf(digest))
    val kept = directory.listFiles()!!
    assertEquals(3, kept.size)
    assertTrue(kept.all { other in it.name })
  }

  @Test fun revokingPermissionBetweenReadAndWritePreventsPublication() {
    var allowed = true
    val cache = WaveformCache(temp.root, allowed = { allowed })
    assertNull(cache.read(digest, 16))
    allowed = false
    cache.write(digest, values)
    assertFalse(directory.exists())
  }

  @Test fun revokingPermissionBeforeRenameAlsoDeletesTheTemporaryFile() {
    val cache = WaveformCache(temp.root, allowed = {
      directory.listFiles().orEmpty().none { it.name.endsWith(".tmp") }
    })
    cache.write(digest, values)
    assertTrue(directory.listFiles()!!.isEmpty())
  }

  @Test fun disabledCacheNeitherReadsNorWritesEvenForAKnownDigest() {
    val disabled = WaveformCache(temp.root, allowed = { false })
    disabled.write(digest, values)
    assertFalse(directory.exists())
    val enabled = WaveformCache(temp.root, allowed = { true })
    enabled.write(digest, values)
    assertNull(disabled.read(digest, 16))
    disabled.write(digest, List(16) { 1f })
    assertEquals(values, enabled.read(digest, 16))
  }

  @Test fun sweepRemovesAbandonedTempsAndKeepsCompleteEntries() {
    val cache = WaveformCache(temp.root, allowed = { true })
    val old = WaveformCache(temp.root, allowed = { true }, version = 1)
    old.write(digest, values)
    assertEquals(values, old.read(digest, 16))
    cache.write(digest, values)
    val audio = temp.newFile("wave-abandoned.tmp")
    val partial = File(directory, "partial.tmp").apply { createNewFile() }
    AudioWaveform.sweepAbandoned(temp.root)
    assertFalse(audio.exists())
    assertFalse(partial.exists())
    assertNull(old.read(digest, 16))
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

// Solo le prove del ViewModel richiedono un'applicazione Android e il looper principale.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LottoGWaveformLockAppTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()

  @Test fun lockingNoteForgetsEveryRecordingPartAndMovingAnotherPartForgetsItToo() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    val files = List(4) { i -> temp.newFile().apply { writeBytes(ByteArray(128) { i.toByte() }) } }
    val parts = files.map { file ->
      val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
      RecordingPart(asset = asset, durationMs = 1000)
    }
    val assets = parts.map { it.asset.sha256 }.zip(files).toMap()
    val target = store.save(NotebookDocument(info = NoteInfo(title = "Destinazione"), recordings = listOf(
      Recording(parts = parts.take(2)), Recording(parts = listOf(parts[2])),
    )), assets)
    val recording = Recording(parts = listOf(parts.last()))
    val source = store.save(NotebookDocument(info = NoteInfo(title = "Origine"), recordings = listOf(recording)), assets)
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    fun awaitIdle() {
      rule.waitUntil(10_000L) {
        ShadowLooper.idleMainLooper()
        !model.busy
      }
    }
    awaitIdle()
    val auth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    rule.runOnUiThread { model.open(target.info.id, auth) }
    awaitIdle()
    assertEquals(target.info.id, model.session?.noteId)
    val cache = WaveformCache(app.cacheDir, allowed = { true })
    val values = List(16) { 0.5f }
    for (part in parts) {
      cache.write(part.asset.sha256, values)
      assertEquals(values, cache.read(part.asset.sha256, 16))
    }

    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
    awaitIdle()
    assertTrue(store.inspect(target.info.id).info.locked)
    for (part in parts.take(3)) assertNull(cache.read(part.asset.sha256, 16))
    assertEquals(values, cache.read(parts.last().asset.sha256, 16))

    rule.runOnUiThread { model.close() }
    awaitIdle()
    assertNull(model.session)
    rule.runOnUiThread { model.open(source.info.id, auth) }
    awaitIdle()
    assertEquals(source.info.id, model.session?.noteId)
    rule.runOnUiThread { model.moveRecording(recording.id, target.info.id, auth) }
    awaitIdle()
    assertEquals(3, store.load(target.info.id).recordings.size)
    assertNull(cache.read(parts.last().asset.sha256, 16))
    rule.runOnUiThread { model.close() }
    awaitIdle()
  }

  @Test fun copiesPreservingProtectionForgetSharedAudio() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    val file = temp.newFile().apply { writeBytes(ByteArray(128) { 9 }) }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
    val recording = Recording(parts = listOf(RecordingPart(asset = asset, durationMs = 1000)))
    val cache = WaveformCache(app.cacheDir, allowed = { true })
    runBlocking(Dispatchers.IO) {
      val locked = model.store.save(NotebookDocument(info = NoteInfo(locked = true), recordings = listOf(recording)),
        mapOf(asset.sha256 to file))
      cache.write(asset.sha256, List(16) { 0.5f })
      assertNotNull(cache.read(asset.sha256, 16))
      assertTrue(model.store.saveLocalCopy(locked, emptyMap(), "Copia").info.locked)
      assertNull(cache.read(asset.sha256, 16))
      cache.write(asset.sha256, List(16) { 0.5f })
      assertNotNull(cache.read(asset.sha256, 16))
      assertTrue(model.store.duplicate(locked.info.id, "Duplicato").info.locked)
      assertNull(cache.read(asset.sha256, 16))
    }
  }
}
