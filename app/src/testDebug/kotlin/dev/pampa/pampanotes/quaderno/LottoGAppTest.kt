package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.editor.InkPaster
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.UnconfirmedPublication
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import dev.pampa.pampanotes.quaderno.voiceexport.AudioWaveform
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformCache
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformProgress
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformDraft
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformPeaks
import dev.pampa.pampanotes.quaderno.voiceexport.audioDigests
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

private fun writeQuietWav(file: File) {
  val bytes = ByteBuffer.allocate(32_044).order(ByteOrder.LITTLE_ENDIAN)
  bytes.put("RIFF".encodeToByteArray()).putInt(32_036).put("WAVEfmt ".encodeToByteArray())
    .putInt(16).putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
    .put("data".encodeToByteArray()).putInt(32_000)
  repeat(16_000) { bytes.putShort(300) }
  file.writeBytes(bytes.array())
}

class LottoGAppTest {
  @get:Rule val temp = TemporaryFolder()
  private val digest = "a".repeat(64)
  private val values = List(16) { if (it == 8) 1f else 0.08f }
  private val key = WaveformCache.Key(digest, 16, 1000)
  @Before @After fun resetCache() = WaveformCache.clear()

  private fun audioSource(): Triple<NotebookStore, String, RecordingPart> {
    val store = NotebookStore(temp.newFolder())
    val file = temp.newFile().apply { writeBytes(ByteArray(128)) }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
    val part = RecordingPart(asset = asset, durationMs = 1000)
    val recording = Recording(parts = listOf(part))
    val note = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(asset.sha256 to file))
    return Triple(store, note.info.id, part)
  }

  @Test fun onlyFullDecodingCanPopulateTheCacheAndReplaceAnEstimatedPeak() {
    val progress = WaveformProgress(16, 160_000)
    val first = requireNotNull(progress.initial(IntArray(16) { 16_000 }))
    val drafts = mutableListOf(first)
    val cached = mutableListOf<List<Float>>()
    val pcm = ShortArray(10_000)
    var now = 0L
    val result = RandomAccessFile(temp.newFile().also { it.writeBytes(ByteArray(10)) }, "r").use { file ->
      AudioWaveform.extractFromRaf(file, 160_000, 16, nanoTime = { now },
        progress = progress, onDraft = { drafts.add(it) }, onPeaks = { cached.add(it) },
        decode = { _, checkpoint, sink ->
          repeat(16) { i ->
            checkpoint()
            now += 1_000_000_000L
            sink(if (i == 9) pcm.copyOf().apply { set(11, Short.MIN_VALUE) } else pcm, 1000)
            assertTrue(cached.isEmpty())
          }
        })
    }
    assertEquals((0..16).toList(), drafts.map { it.decoded })
    assertEquals(List(16) { if (it == 9) 1f else .08f }, result)
    assertEquals(result, cached.single())
    assertEquals(result, drafts.last().peaks)
  }

  @Test fun failedPcmAfterAValidDraftNeverPublishesPacketSizesAsAudio() {
    val file = temp.newFile().also { it.writeBytes(ByteArray(10)) }
    val drafts = mutableListOf<WaveformDraft>()
    val result = RandomAccessFile(file, "r").use { input ->
      AudioWaveform.extractFromRaf(input, 160_000, 16, progress = WaveformProgress(16, 160_000),
        onDraft = { drafts.add(it) }, onPeaks = { fail("Nessuna conferma dopo un errore PCM") },
        decode = { _, _, sink ->
          sink(ShortArray(10_000) { 2000 }, 1000)
          throw IOException("Decoder interrotto")
        })
    }
    assertEquals(1, drafts.single().decoded)
    assertTrue(result.isEmpty())
  }

  @Test fun cancellationAfterFirstBarCannotCacheAnIncompletePreview() {
    val file = temp.newFile().also { it.writeBytes(ByteArray(10)) }
    val cached = mutableListOf<List<Float>>()
    val drafts = mutableListOf<WaveformDraft>()
    assertThrows(CancellationException::class.java) {
      RandomAccessFile(file, "r").use { input ->
        AudioWaveform.extractFromRaf(input, 160_000, 16,
          progress = WaveformProgress(16, 160_000), onDraft = { drafts.add(it) }, onPeaks = { cached.add(it) },
          checkActive = { if (drafts.isNotEmpty()) throw CancellationException() },
          decode = { _, checkpoint, sink ->
            sink(ShortArray(10_000) { 2000 }, 1000)
            checkpoint()
          })
      }
    }
    assertTrue(cached.isEmpty())
    assertEquals(1, drafts.single().decoded)
  }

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
    val floor = Math.pow(10.0, -30.0 / 20).toFloat()
    assertEquals(List(16) { 300f / 32768f / floor }, peaks.bars(16))
  }

  @Test fun failedDecoderReturnsFallbackWithoutWritingPeaks() {
    val file = temp.newFile().apply { writeBytes(ByteArray(32)) }
    val result = RandomAccessFile(file, "r").use { raf ->
      AudioWaveform.extractFromRaf(raf, durationMs = 1000, bars = 16,
        decode = { _, _, _ -> throw TranscriptionError.Decode("x") },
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
        decode = { _, _, sink -> sink(ShortArray(16_000) { 5000 }, 16_000) },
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
          decode = { _, _, sink -> sink(ShortArray(ms * 16) { 5000 }, 16_000) },
          onPeaks = { cached = true })
      }
      assertEquals("Durata decodificata $ms ms", ms in 1700..2300, cached)
    }
  }

  @Test fun wavAndM4aUseTheSameNoiseFloor() {
    val file = temp.newFile().also(::writeQuietWav)
    val wave = AudioWaveform.extractFromFile(file, 1000, 16)
    val pcm = WaveformPeaks().apply { add(ShortArray(16_000) { 300 }, 16_000) }
    assertEquals(pcm.bars(16), wave)
  }

  @Test fun cacheSeparatesDigestsBarCountsAndDurations() {
    WaveformCache.write(key, values) { true }
    assertEquals(values, WaveformCache.read(key) { true })
    assertNull(WaveformCache.read(key.copy(sha256 = "b".repeat(64))) { true })
    assertNull(WaveformCache.read(key.copy(bars = 32)) { true })
    assertNull(WaveformCache.read(key.copy(durationMs = 1001)) { true })
    assertNull(WaveformCache.read(key) { false })
    WaveformCache.write(key, List(16) { 1f }) { false }
    assertEquals(values, WaveformCache.read(key) { true })
  }

  @Test fun wrongBarCountCannotReplaceAValidEntryAndOriginalMimeCannotHideIt() {
    WaveformCache.write(key, values) { true }
    WaveformCache.write(key, values.drop(1)) { true }
    assertEquals(values, WaveformCache.read(key) { true })
    val document = NotebookDocument(originals = listOf(Asset(digest, 100, "application/octet-stream")))
    WaveformCache.forget(document.audioDigests())
    assertNull(WaveformCache.read(key) { true })
  }

  @Test fun cacheEvictsLeastRecentlyReadEntry() {
    for (ms in 1L..256L) WaveformCache.write(key.copy(durationMs = ms), values) { true }
    val oldest = key.copy(durationMs = 1)
    assertEquals(values, WaveformCache.read(oldest) { true })
    WaveformCache.write(key, values) { true }
    assertNull(WaveformCache.read(key.copy(durationMs = 2)) { true })
    assertEquals(values, WaveformCache.read(oldest) { true })
    assertEquals(values, WaveformCache.read(key) { true })
  }

  @Test fun forgetErasesAllDurationsAndBarCountsForSelectedDigestsOnly() {
    val keys = listOf(key, key.copy(durationMs = 999), key.copy(bars = 32))
    val other = key.copy(sha256 = "b".repeat(64))
    for (entry in keys) WaveformCache.write(entry, List(entry.bars) { 1f }) { true }
    WaveformCache.write(other, values) { true }
    WaveformCache.forget(setOf(digest))
    for (entry in keys) assertNull(WaveformCache.read(entry) { true })
    assertEquals(values, WaveformCache.read(other) { true })
  }

  @Test fun extractRechecksPermissionAfterDecodingBeforeCaching() = runBlocking {
    val (store, id, part) = audioSource()
    var allowed = true
    val checks = mutableListOf<Boolean>()
    val result = AudioWaveform.extract(temp.root, store, id, part, 16,
      decode = { _, _, sink ->
        assertTrue(checks.isNotEmpty() && checks.all { it })
        sink(ShortArray(16_000) { 5000 }, 16_000)
        allowed = false
      },
      cacheAllowed = {
        checks.add(allowed)
        allowed
      })
    assertEquals(List(16) { 1f }, result)
    assertFalse(checks.last())
    assertNull(WaveformCache.read(key.copy(sha256 = part.asset.sha256)) { true })
    assertFalse(File(temp.root, "quaderno-waveforms").exists())
  }

  @Test fun sameDigestWithTwoDurationsFollowsEachSliderInEitherOrder() = runBlocking {
    val (store, id, part) = audioSource()
    val longer = part.copy(durationMs = 2000)
    for (order in listOf(listOf(part, longer), listOf(longer, part))) {
      WaveformCache.clear()
      var decodes = 0
      for (current in order + part) {
        val wave = AudioWaveform.extract(temp.root, store, id, current, 16,
          decode = { _, _, sink ->
            decodes++
            sink(ShortArray(16_000) { 5000 }, 16_000)
          }, cacheAllowed = { true })
        assertEquals(List(16) { if (current == longer && it >= 8) 0.08f else 1f }, wave)
      }
      assertEquals(2, decodes)
    }
  }

  @Test fun concurrentExtractsWaitForTheSingleDecoder() = runBlocking(Dispatchers.IO) {
    val (store, id, part) = audioSource()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val first = async {
      AudioWaveform.extract(temp.root, store, id, part, 16, decode = { _, _, sink ->
        entered.countDown()
        assertTrue(release.await(10, TimeUnit.SECONDS))
        sink(ShortArray(16_000), 16_000)
      })
    }
    assertTrue(entered.await(10, TimeUnit.SECONDS))
    var started = false
    var decoding = false
    // Sullo stesso dispatcher UNDISPATCHED esegue il secondo estrattore fino alla prima sospensione.
    val second = async(start = CoroutineStart.UNDISPATCHED) {
      AudioWaveform.extract(temp.root, store, id, part, 16,
        decode = { _, _, sink ->
          decoding = true
          sink(ShortArray(16_000) { 5000 }, 16_000)
        }, cacheAllowed = {
          started = true
          false
        })
    }
    try {
      assertTrue(started)
      assertFalse(decoding)
      assertFalse(second.isCompleted)
    } finally {
      release.countDown()
    }
    assertEquals(List(16) { 0.08f }, first.await())
    assertEquals(List(16) { 1f }, second.await())
    assertTrue(decoding)
  }

  @Test fun stalledDecoderFallsBackAfterFifteenSecondsWithoutCaching() {
    val file = temp.newFile().apply { writeBytes(ByteArray(32)) }
    var now = 0L
    var expired = false
    val wave = RandomAccessFile(file, "r").use { raf ->
      AudioWaveform.extractFromRaf(raf, 1000, 16, nanoTime = { now },
        onPeaks = { fail("Il ripiego non va in cache") },
        decode = { _, checkpoint, _ ->
          now = 25_000_000_000L // setDataSource e configurazione del codec non consumano la scadenza.
          checkpoint()
          now += 14_999_999_999L
          checkpoint()
          now++
          try {
            checkpoint()
            fail("Il codec fermo doveva scadere")
          } catch (failure: TranscriptionError.Decode) {
            expired = true
            throw failure
          }
        })
    }
    assertTrue(expired)
    assertEquals(List(16) { 0.35f }, wave)
  }

  @Test fun pcmOutputRestartsTheIdleDeadline() {
    val file = temp.newFile().apply { writeBytes(ByteArray(32)) }
    var now = 0L
    val wave = RandomAccessFile(file, "r").use { raf ->
      AudioWaveform.extractFromRaf(raf, 1000, 16, nanoTime = { now },
        decode = { _, checkpoint, sink ->
          checkpoint()
          repeat(2) {
            now += 14_000_000_000L
            checkpoint()
            sink(ShortArray(8000) { 5000 }, 16_000)
          }
        })
    }
    assertEquals(List(16) { 1f }, wave)
  }

  @Test fun sweepRemovesEntireLegacyDirectoryAndAbandonedWaveTempsOnly() {
    val directory = temp.newFolder("quaderno-waveforms")
    File(directory, "v2-$digest-16.bin").writeBytes(byteArrayOf(1))
    File(directory, "nested").apply { mkdir() }.resolve("partial.tmp").writeText("x")
    val audio = temp.newFile("wave-abandoned.tmp")
    val other = temp.newFile("keep.tmp")
    repeat(2) { assertTrue(AudioWaveform.sweepAbandoned(temp.root)) }
    assertFalse(audio.exists())
    assertFalse(directory.exists())
    assertTrue(other.exists())
  }

  @Test fun legacySweepDeletesLinksWithoutTouchingExternalSentinel() {
    val cache = temp.newFolder("cache")
    val outside = temp.newFolder("outside")
    val sentinel = File(outside, "keep").apply { writeText("sentinella") }
    val legacy = File(cache, "quaderno-waveforms").apply { check(mkdir()) }
    Files.createSymbolicLink(File(legacy, "link").toPath(), outside.toPath())
    assertTrue(AudioWaveform.sweepAbandoned(cache))
    assertFalse(legacy.exists())
    assertEquals("sentinella", sentinel.readText())
    Files.createSymbolicLink(legacy.toPath(), outside.toPath())
    assertTrue(AudioWaveform.sweepAbandoned(cache))
    assertFalse(Files.isSymbolicLink(legacy.toPath()))
    assertEquals("sentinella", sentinel.readText())
  }

  @Test fun unavailableCacheDoesNotPreventTheNextStartupSweep() {
    val cache = temp.newFile("cache")
    assertFalse(AudioWaveform.sweepAbandoned(cache))
    check(cache.delete() && cache.mkdir())
    val legacy = File(cache, "quaderno-waveforms").apply { check(mkdir()) }
    File(legacy, "abandoned.bin").writeText("x")
    assertTrue(AudioWaveform.sweepAbandoned(cache))
    assertFalse(legacy.exists())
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
        decode = { _, _, sink -> sink(shortArrayOf(1), 16_000) })
    }
  }
}

// Solo le prove del ViewModel richiedono un'applicazione Android e il looper principale.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LottoGWaveformLockAppTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()

  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val models = ViewModelStore()
  private lateinit var model: QuadernoViewModel
  private val auth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
  private val values = List(16) { 0.5f }

  @Before @After fun resetCache() = WaveformCache.clear()

  @After fun clearViewModels() {
    rule.runOnUiThread { models.clear() }
  }

  private fun launch(save: ((NotebookDocument, Map<String, File>, (Long) -> Unit) -> NotebookDocument)? = null) {
    rule.runOnUiThread {
      val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle(), saveNote = save) } }
      model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java]
    }
    awaitIdle()
  }

  private fun awaitIdle() {
    rule.waitUntil(10_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
  }

  private fun key(part: RecordingPart) = WaveformCache.Key(part.asset.sha256, 16, part.durationMs)

  private fun cache(part: RecordingPart) {
    WaveformCache.write(key(part), values) { true }
    assertEquals(values, cached(part))
  }

  private fun cached(part: RecordingPart) = WaveformCache.read(key(part)) { true }

  /** Uno store separato installa il file senza notificare il ViewModel, come quando manca la conferma. */
  private fun lockInFlight(
    initiallyLocked: Boolean = false,
    failConfirmation: Boolean = false,
    failSecondWrite: Boolean = false,
    during: (NotebookSession) -> Unit = {},
  ): NotebookSession {
    val disk = NotebookStore(File(app.filesDir, "quaderno"))
    val installed = CountDownLatch(1)
    val resume = CountDownLatch(1)
    var writes = 0
    launch { doc, files, _ ->
      writes++
      if (failSecondWrite && writes == 2) throw IOException("seconda scrittura")
      val stored = disk.save(doc, files)
      if (writes == 1) {
        installed.countDown()
        check(resume.await(15, TimeUnit.SECONDS))
        if (failConfirmation) throw UnconfirmedPublication(IOException("conferma"))
      }
      stored
    }
    val note = model.store.save(NotebookDocument(info = NoteInfo(locked = initiallyLocked)))
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val active = requireNotNull(model.session)
    try {
      rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
      rule.waitUntil(5_000L) {
        ShadowLooper.idleMainLooper()
        installed.count == 0L
      }
      rule.runOnUiThread {
        assertTrue(model.activeLocked)
        assertTrue(active.state.value.document.info.locked)
        model.onAppBackground()
        model.onAppResume()
        assertTrue(model.relocked)
      }
      during(active)
    } finally {
      resume.countDown()
    }
    awaitIdle()
    return active
  }

  @Test fun unconfirmedLockKeepsInstalledProtectionAcrossStopAndRetry() {
    val active = lockInFlight(failConfirmation = true)
    assertTrue(model.store.inspect(active.noteId).info.locked)
    assertTrue(active.state.value.document.info.locked)
    assertTrue(model.relocked && model.secureScreen)
    assertEquals(SaveState.FAILED, active.state.value.save)
    active.retry()
    assertTrue(runBlocking { withTimeout(5_000L) { active.flush() } })
    assertTrue(model.store.inspect(active.noteId).info.locked)
    assertTrue(model.relocked && model.secureScreen)
  }

  @Test fun confirmedLockSurvivesFailureOfQueuedEdit() {
    val active = lockInFlight(failSecondWrite = true) { session ->
      rule.runOnUiThread { session.rename("Titolo in attesa") }
    }
    assertEquals(SaveState.FAILED, active.state.value.save)
    assertEquals("Titolo in attesa", active.state.value.document.info.title)
    assertTrue(model.store.inspect(active.noteId).info.locked)
    assertTrue(active.state.value.document.info.locked)
    assertTrue(model.relocked && model.secureScreen)
    assertNull("nothing is said over the cover", model.passing)
    active.retry()
    assertTrue(runBlocking { withTimeout(5_000L) { active.flush() } })
    val saved = model.store.inspect(active.noteId)
    assertTrue(saved.info.locked)
    assertEquals("Titolo in attesa", saved.info.title)
  }

  @Test fun unconfirmedRemovalReadsInstalledFlagBeforeDroppingProtection() {
    val active = lockInFlight(initiallyLocked = true, failConfirmation = true)
    assertEquals(SaveState.FAILED, active.state.value.save)
    assertFalse(model.store.inspect(active.noteId).info.locked)
    assertFalse(active.state.value.document.info.locked)
    assertFalse(model.activeLocked || model.relocked || model.secureScreen)
    active.retry()
    assertTrue(runBlocking { withTimeout(5_000L) { active.flush() } })
    assertFalse(model.store.inspect(active.noteId).info.locked)
  }

  @Test fun freshAuthenticationDuringLockSaveSurvivesEarlierConfirmation() {
    val active = lockInFlight {
      rule.runOnUiThread { model.unlockActiveNote(auth) }
      rule.waitUntil(5_000L) {
        ShadowLooper.idleMainLooper()
        !model.relocked
      }
      assertTrue(model.busy)
    }
    assertTrue(model.store.inspect(active.noteId).info.locked)
    assertTrue(model.secureScreen)
    assertFalse(model.relocked)
    rule.runOnUiThread { model.onAppBackground() }
    assertTrue(model.relocked)
  }

  @Test fun backgroundWhileLockSaveAwaitsConfirmationKeepsNoteAndWaveformCovered() {
    val file = temp.newFile().also(::writeQuietWav)
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 1000)
    launch()
    val note = model.store.save(NotebookDocument(recordings = listOf(Recording(parts = listOf(part)))),
      mapOf(asset.sha256 to file))
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val changed = model.store.onNoteChanged
    val published = CountDownLatch(1)
    val confirm = CountDownLatch(1)
    model.store.onNoteChanged = { doc ->
      changed?.invoke(doc)
      if (doc.info.id == note.info.id && doc.info.locked) {
        published.countDown()
        confirm.await(15, TimeUnit.SECONDS)
      }
    }
    try {
      rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
      rule.waitUntil(5_000L) {
        ShadowLooper.idleMainLooper()
        published.count == 0L
      }
      rule.runOnUiThread {
        assertTrue(model.busy)
        assertFalse(model.authenticating)
        model.onAppBackground()
        model.onAppResume()
        assertTrue(model.relocked)
      }
    } finally {
      confirm.countDown()
      model.store.onNoteChanged = changed
    }
    awaitIdle()
    assertTrue(model.store.inspect(note.info.id).info.locked)
    assertTrue(model.relocked)
    assertTrue(model.secureScreen)
    val result = runBlocking {
      withTimeout(5_000) { model.waveformInForeground(part) { _, _ -> error("Nota coperta") } }
    }
    assertTrue(result.isEmpty())
    rule.runOnUiThread { model.unlockActiveNote(auth) }
    ShadowLooper.idleMainLooper()
    assertFalse(model.relocked)
    assertEquals(values, runBlocking { model.waveformInForeground(part) { _, _ -> values } })
    rule.runOnUiThread { model.close() }
    awaitIdle()
  }

  @Test fun failedLockRemovalAfterBackgroundRollsBackToCoveredNote() {
    launch()
    val note = model.store.save(NotebookDocument(info = NoteInfo(locked = true)))
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val active = requireNotNull(model.session)
    val changed = model.store.save(note.copy(info = note.info.copy(title = "Revisione concorrente")))
    // Il lock del documento ferma lo scrittore prima del conflitto con la revisione concorrente.
    model.store.deliver(mapOf(changed.info.id to changed.revision)) {
      rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
      rule.waitUntil(5_000L) {
        ShadowLooper.idleMainLooper()
        active.state.value.save == SaveState.SAVING
      }
      rule.runOnUiThread {
        assertTrue(model.secureScreen)
        model.onAppBackground()
        model.onAppResume()
        assertTrue(model.relocked)
      }
    }
    awaitIdle()
    assertTrue(active.state.value.document.info.locked)
    assertTrue(model.relocked)
    assertTrue(model.secureScreen)
    rule.runOnUiThread { model.resolveConflictUseDisk(auth) }
    awaitIdle()
    rule.runOnUiThread { model.close() }
    awaitIdle()
  }

  @Test fun stalePromptDoesNotUnlockAfterStopAndResume() {
    launch()
    val note = model.store.save(NotebookDocument(info = NoteInfo(locked = true)))
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val delayed = CompletableDeferred<NoteAuthOutcome>()
    rule.runOnUiThread {
      model.onAppBackground()
      model.onAppResume()
      model.unlockActiveNote(NoteAuthenticator { _, _ -> delayed.await() })
      model.onAppBackground()
      assertTrue(model.relocked)
      model.onAppResume()
      delayed.complete(NoteAuthOutcome.SUCCESS)
    }
    awaitIdle()
    assertTrue(model.relocked)
    assertTrue(model.secureScreen)
  }

  @Test fun concurrentEditDuringPromptDoesNotCoverAFreeNote() {
    launch()
    val note = model.store.save(NotebookDocument())
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val active = requireNotNull(model.session)
    val gate = CompletableDeferred<NoteAuthOutcome>()
    rule.runOnUiThread { model.toggleActiveNoteLock(NoteAuthenticator { _, _ -> gate.await() }) }
    rule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); model.authenticating }
    model.store.save(note.copy(info = note.info.copy(title = "Titolo concorrente")))
    active.rename("Titolo locale")
    assertFalse(runBlocking { withTimeout(5_000) { active.flush() } })
    gate.complete(NoteAuthOutcome.SUCCESS)
    awaitIdle()
    assertEquals(SaveState.CONFLICT, active.state.value.save)
    assertFalse(model.activeLocked || model.relocked)
    assertFalse(model.store.inspect(note.info.id).info.locked)
    assertEquals(app.getString(R.string.qn_failed), model.message)
  }

  @Test fun keepLocalPreservesAConcurrentLock() {
    launch()
    val note = model.store.save(NotebookDocument())
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val active = requireNotNull(model.session)
    val disk = NotebookStore(File(app.filesDir, "quaderno"))
    disk.save(note.copy(info = note.info.copy(locked = true)))
    active.rename("Modifica locale")
    assertFalse(runBlocking { withTimeout(5_000) { active.flush() } })
    assertEquals(SaveState.CONFLICT, active.state.value.save)
    val other = disk.load(note.info.id)
    rule.runOnUiThread { model.resolveConflictKeepLocal(NoteAuthenticator { _, _ -> NoteAuthOutcome.CANCELLED }) }
    awaitIdle()
    assertEquals(other, disk.load(note.info.id))
    assertSame(active, model.session)
    rule.runOnUiThread { model.resolveConflictKeepLocal(auth) }
    awaitIdle()
    assertTrue(disk.inspect(note.info.id).info.locked)
    assertEquals("Modifica locale", disk.inspect(note.info.id).info.title)
  }

  @Test fun lockStopAndCloseOnlyRevokeCopiesFromTheProtectedNote() {
    launch()
    val note = model.store.save(NotebookDocument())
    val id = note.info.id
    rule.runOnUiThread { model.open(id, auth) }
    awaitIdle()
    val clipboard = checkNotNull(app.getSystemService(android.content.ClipboardManager::class.java))
    fun copy() {
      assertTrue(NoteTextClipboard.copy(app, id, "Testo del foglio", model.activeLocked))
      assertTrue(clipboard.hasPrimaryClip())
    }
    rule.runOnUiThread {
      copy()
      model.onAppBackground()
      model.onAppResume()
      assertTrue(clipboard.hasPrimaryClip())
      model.toggleActiveNoteLock(auth)
    }
    awaitIdle()
    rule.runOnUiThread {
      assertFalse(clipboard.hasPrimaryClip())
      copy()
      model.onAppBackground()
      model.onAppResume()
      assertFalse(clipboard.hasPrimaryClip())
      model.unlockActiveNote(auth)
    }
    rule.waitUntil(5_000) { ShadowLooper.idleMainLooper(); !model.relocked }
    rule.runOnUiThread {
      copy()
      model.close()
    }
    awaitIdle()
    assertFalse(clipboard.hasPrimaryClip())
  }

  @Test fun protectedPasteIsBoundToOneSessionAndRevocationWinsAtCommit() {
    launch()
    val note = model.store.save(NotebookDocument(info = NoteInfo(locked = true)))
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val active = requireNotNull(model.session)
    val other = NotebookSession(NotebookDocument()) { doc, _ -> doc }
    val stroke = PenStroke("line", Brush.MONOLINE, -1, 3f, InkPoints.Builder().apply {
      add(10f, 10f, 0, .5f)
      add(50f, 10f, 10, .5f)
    }.build())
    val content = requireNotNull(InkClip.capture(NotePage(strokes = listOf(stroke)), setOf(stroke.id)))
    val paster = InkPaster(app.cacheDir)
    val at = SheetPoint(100.0, 100.0)
    rule.runOnUiThread {
      val entry = InkClipboard.copy(app, active.noteId, content, null, protectedNote = true)
      runBlocking {
        assertEquals(InkPaster.Outcome.Refused, paster.paste(entry, other, other.state.value.page.id, at))
        var firstCheck = true
        val result = paster.paste(entry, active, active.state.value.page.id, at) {
          if (!firstCheck) model.onAppBackground()
          firstCheck = false
          model.acceptsClipboard(active, true)
        }
        assertEquals(InkPaster.Outcome.Refused, result)
        assertFalse(active.state.value.canUndo)
        assertFalse(other.state.value.canUndo)
        assertNull(InkClipboard.entry)
      }
    }
  }

  @Test fun invalidatedWaveformWaitsForResumeAndRechecksProtectionBeforeRetry() {
    val file = temp.newFile().also(::writeQuietWav)
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 1000)
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    val note = store.save(NotebookDocument(recordings = listOf(Recording(parts = listOf(part)))),
      mapOf(asset.sha256 to file))
    launch()
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    fun interrupt(locked: Boolean) = runBlocking {
      withTimeout(10_000) {
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
          model.waveformInForeground(part) { id, allowed ->
            assertEquals(note.info.id, id)
            assertEquals(!locked, allowed())
            if (++attempts == 1) {
              release.await()
              // Finished behind another app, the shape of an ordinary note is kept, and is there when one comes back.
              assertEquals(!locked, allowed())
              List(16) { 1f }
            } else values
          }
        }
        assertEquals(1, attempts)
        rule.runOnUiThread { model.onAppBackground() }
        release.complete(Unit)
        yield()
        assertFalse(pending.isCompleted)
        assertEquals(1, attempts)
        rule.runOnUiThread { model.onAppResume() }
        assertEquals(if (locked) emptyList<Float>() else values, pending.await())
        assertEquals(if (locked) 1 else 2, attempts)
      }
    }
    interrupt(locked = false)
    assertEquals(AudioWaveform.extractFromFile(file, 1000), runBlocking { model.loadRecordingWaveform(part) })
    val drawn = WaveformCache.Key(asset.sha256, 64, 1000)
    rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    assertNotNull("a look at another app does not cost the whole lesson again", WaveformCache.read(drawn) { true })
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
    awaitIdle()
    assertTrue(store.inspect(note.info.id).info.locked)
    assertNull(WaveformCache.read(drawn) { true })
    interrupt(locked = true)
    rule.runOnUiThread { model.close() }
    awaitIdle()
  }

  @Test fun lockingNoteForgetsEveryRecordingPartAndMovingAnotherPartForgetsItToo() {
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
    launch()
    rule.runOnUiThread { model.open(target.info.id, auth) }
    awaitIdle()
    assertEquals(target.info.id, model.session?.noteId)
    parts.forEach(::cache)
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
    awaitIdle()
    assertTrue(store.inspect(target.info.id).info.locked)
    for (part in parts.take(3)) assertNull(cached(part))
    assertEquals(values, cached(parts.last()))

    rule.runOnUiThread { model.close() }
    awaitIdle()
    assertNull(model.session)
    rule.runOnUiThread { model.open(source.info.id, auth) }
    awaitIdle()
    assertEquals(source.info.id, model.session?.noteId)
    cache(parts.last())
    rule.runOnUiThread { model.moveRecording(recording.id, target.info.id, auth) }
    awaitIdle()
    assertEquals(3, store.load(target.info.id).recordings.size)
    assertNull(cached(parts.last()))
    rule.runOnUiThread { model.close() }
    awaitIdle()
  }

  @Test fun copiesPreservingProtectionForgetSharedAudio() {
    launch()
    val file = temp.newFile().apply { writeBytes(ByteArray(128) { 9 }) }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
    val part = RecordingPart(asset = asset, durationMs = 1000)
    val recording = Recording(parts = listOf(part))
    runBlocking(Dispatchers.IO) {
      val locked = model.store.save(NotebookDocument(info = NoteInfo(locked = true), recordings = listOf(recording)),
        mapOf(asset.sha256 to file))
      cache(part)
      assertTrue(model.store.saveLocalCopy(locked, emptyMap(), "Copia").info.locked)
      assertNull(cached(part))
      cache(part)
      assertTrue(model.store.duplicate(locked.info.id, "Duplicato").info.locked)
      assertNull(cached(part))
    }
  }

  @Test fun lockingAfterRemovalForgetsAudioRetainedInOriginalsAndBackgroundClearsCache() {
    val file = temp.newFile().also(::writeQuietWav)
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 1000)
    val recording = Recording(parts = listOf(part))
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    val note = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(asset.sha256 to file))
    launch()
    rule.runOnUiThread { model.open(note.info.id, auth) }
    awaitIdle()
    val session = requireNotNull(model.session)
    cache(part)
    rule.runOnUiThread { session.removeRecording(recording.id) }
    assertTrue(session.state.value.document.recordings.isEmpty())
    assertTrue(asset in session.state.value.document.originals)
    assertEquals(values, cached(part))
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }
    awaitIdle()
    val locked = store.load(note.info.id)
    assertTrue(locked.info.locked)
    assertTrue(asset in locked.originals)
    assertNull(cached(part))
    // Una copia libera dello stesso audio può aver ripopolato la LRU.
    cache(part)
    rule.runOnUiThread { model.onAppBackground() }
    assertNull(cached(part))
    rule.runOnUiThread { model.close() }
    awaitIdle()
  }

  /** Lotto CY · The shape stays for the note which is open and which anybody may see, and for no other. */
  @Test fun afterALookAtAnotherAppOnlyTheOpenNoteIsStillDrawn() {
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    val files = List(3) { i -> temp.newFile().apply { writeBytes(ByteArray(128) { i.toByte() }) } }
    val parts = files.map { RecordingPart(asset = Asset(NotebookArchive.sha256(it), it.length(), "audio/mp4"), durationMs = 1000) }
    val assets = parts.map { it.asset.sha256 }.zip(files).toMap()
    fun note(title: String, part: RecordingPart, locked: Boolean = false) =
      store.save(NotebookDocument(info = NoteInfo(title = title, locked = locked), recordings = listOf(Recording(parts = listOf(part)))), assets)
    val lesson = note("Lezione", parts[0])
    val other = note("Altra", parts[1])
    val secret = note("Diario", parts[2], locked = true)
    val copy = note("Copia della lezione", parts[0], locked = true)
    launch()
    fun away() = rule.runOnUiThread { model.onAppBackground(); model.onAppResume() }
    rule.runOnUiThread { model.open(lesson.info.id, auth) }
    awaitIdle()
    parts.forEach(::cache)
    away()
    assertEquals(values, cached(parts[0]))
    assertNull(cached(parts[1]))
    assertNull(cached(parts[2]))
    // Beside it a protected note with the same voice: when that one goes, its shape goes too.
    rule.runOnUiThread { model.openReference(copy.info.id, auth) }
    awaitIdle()
    assertEquals(copy.info.id, model.referenceDoc?.info?.id)
    cache(parts[0])
    away()
    assertNull(model.referenceDoc)
    assertNull(cached(parts[0]))
    rule.runOnUiThread { model.close() }
    awaitIdle()

    // Protected by somebody else, who does not tell this screen.
    cache(parts[1])
    NotebookStore(File(app.filesDir, "quaderno")).run { save(load(other.info.id).let { it.copy(info = it.info.copy(locked = true)) }) }
    rule.runOnUiThread { model.renameNote(lesson.info.id, "Lezione 2") }
    awaitIdle()
    assertNull(cached(parts[1]))
    cache(parts[2])
    rule.runOnUiThread { model.open(secret.info.id, auth) }
    awaitIdle()
    assertNull(cached(parts[2]))
    // While a protected note is still leaving the screen nothing is kept.
    rule.runOnUiThread { model.switchTo(lesson.info.id, auth) }
    awaitIdle()
    assertEquals(lesson.info.id, model.session?.noteId)
    cache(parts[0])
    away()
    assertNull(cached(parts[0]))
    rule.runOnUiThread { model.settled() }
    cache(parts[0])
    away()
    assertEquals(values, cached(parts[0]))
    rule.runOnUiThread { model.close() }
    awaitIdle()
  }

  private fun prepareLockedBatch(): RecordingPart {
    val file = temp.newFile().also(::writeQuietWav)
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 1000)
    val source = NotebookStore(temp.newFolder())
    val note = source.save(NotebookDocument(recordings = listOf(Recording(parts = listOf(part)))),
      mapOf(asset.sha256 to file))
    val exported = temp.newFile("audio.pn")
    source.export(listOf(note.info.id), exported, audio = { _, input, output ->
      input.copyTo(output, overwrite = true)
      "audio/wav"
    })
    // L'export ordinario azzera locked. Simula un archivio in ingresso che lo dichiara nell'indice.
    val locked = temp.newFile("locked.pn")
    ZipFile(exported).use { zip ->
      ZipOutputStream(locked.outputStream()).use { out ->
        for (entry in zip.entries()) {
          out.putNextEntry(ZipEntry(entry.name))
          zip.getInputStream(entry).use { input ->
            if (entry.name == "records/00000000.jsonl") {
              val record = org.json.JSONObject(input.bufferedReader().readText())
              record.getJSONObject("info").put("locked", true)
              out.write((record.toString() + "\n").encodeToByteArray())
            } else input.copyTo(out)
          }
          out.closeEntry()
        }
      }
    }
    val other = temp.newFile("other.pn")
    source.export(listOf(source.save(NotebookDocument()).info.id), other)
    launch()
    rule.runOnUiThread { model.chooseMany(listOf(Uri.fromFile(locked), Uri.fromFile(other))) }
    awaitIdle()
    val review = requireNotNull(model.batch)
    assertEquals(2, review.notes.size)
    assertEquals(setOf(asset.sha256), review.lockedAudioDigests)
    cache(part)
    return part
  }

  @Test fun batchImportForgetsLockedAudioOnPublication() {
    val part = prepareLockedBatch()
    val id = requireNotNull(model.batch).notes.single { it.locked }.id
    rule.runOnUiThread { model.confirmBatch(false) }
    awaitIdle()
    assertNull(model.batch)
    assertTrue(model.store.inspect(id).info.locked)
    assertNull(cached(part))
  }

  @Test fun batchImportForgetsLockedAudioEvenWhenCommitFails() {
    val part = prepareLockedBatch()
    requireNotNull(model.batch).pending.close()
    rule.runOnUiThread { model.confirmBatch(false) }
    awaitIdle()
    assertNotNull(model.batch)
    assertTrue(model.store.list().isEmpty())
    assertNull(cached(part))
    rule.runOnUiThread { model.cancelBatch() }
  }
}
