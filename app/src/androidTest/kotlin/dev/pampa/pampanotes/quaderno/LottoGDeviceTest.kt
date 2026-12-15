package dev.pampa.pampanotes.quaderno

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.audio.ChunkEncoder
import dev.pampa.pampanotes.core.audio.ChunkSpec
import dev.pampa.pampanotes.core.audio.PcmDecoder
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.voiceexport.AudioWaveform
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformPeaks
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LottoGDeviceTest {
  private val cacheDir get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

  /** Tre tratti uguali. Si riusa un secondo di PCM anche nella prova da dieci minuti. */
  private fun encodeSignal(dir: File, seconds: Int, rate: Int): File {
    val silence = ByteArray(rate * 2)
    val tone = ByteBuffer.allocate(silence.size).order(ByteOrder.LITTLE_ENDIAN)
    repeat(rate) { i -> tone.putShort((20_000 * sin(2 * PI * 440 * i / rate)).toInt().toShort()) }
    val pcm = File(dir, "signal.pcm")
    pcm.outputStream().use { out ->
      repeat(seconds / 3) { out.write(silence) }
      repeat(seconds / 3) { out.write(tone.array()) }
      repeat(seconds / 3) { out.write(silence) }
    }
    val encoded = ChunkEncoder.encode(pcm, rate, ChunkSpec(0, 0, seconds * 1000L), File(dir, "out"))
    pcm.delete()
    assertEquals(ChunkEncoder.M4A_MIME, encoded.mime)
    return encoded.file
  }

  private fun assertEnvelope(wave: List<Float>) {
    assertEquals(60, wave.size)
    // Lascia margine ai bordi del tono per il ritardo dell'encoder e le finestre a cavallo.
    assertTrue("Silenzio iniziale: $wave", wave.take(16).all { it < 0.25f })
    assertTrue("Tono: $wave", wave.subList(24, 36).all { it > 0.8f })
    assertTrue("Silenzio finale: $wave", wave.takeLast(16).all { it < 0.25f })
  }

  @Test fun m4aPeaksFollowDecodedAudioAndRespectDiskCachePermission() = runBlocking {
    val dir = File(cacheDir, "lottog-m4a-${System.nanoTime()}").apply { mkdirs() }
    try {
      val file = encodeSignal(dir, seconds = 6, rate = 48_000)
      val asset = Asset(NotebookArchive.sha256(file), file.length(), ChunkEncoder.M4A_MIME)
      val part = RecordingPart(asset = asset, durationMs = 6_000)
      val store = NotebookStore(File(dir, "store"))
      val saved = store.save(
        NotebookDocument(info = NoteInfo(title = "Lotto G"), recordings = listOf(Recording(parts = listOf(part)))),
        assets = mapOf(asset.sha256 to file),
      )
      val cache = File(dir, "quaderno-waveforms").apply { mkdirs() }
      val uncached = AudioWaveform.extract(dir, store, saved.info.id, part, barCount = 60, cacheAllowed = false)
      assertEnvelope(uncached)
      assertTrue(cache.listFiles()!!.isEmpty())

      val first = AudioWaveform.extract(dir, store, saved.info.id, part, barCount = 60, cacheAllowed = true)
      assertEnvelope(first)
      assertTrue(cache.listFiles()!!.single().isFile)
      // Lo store vuoto non può fornire l'audio. Solo la cache può restituire le stesse barre.
      val empty = NotebookStore(File(dir, "empty"))
      val second = AudioWaveform.extract(dir, empty, saved.info.id, part, barCount = 60, cacheAllowed = true)
      assertEquals(first, second)
      val blocked = AudioWaveform.extract(dir, empty, saved.info.id, part, barCount = 60, cacheAllowed = false)
      assertEquals(List(60) { 0.35f }, blocked)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test fun logTenMinuteM4aDecodeTime() {
    val dir = File(cacheDir, "lottog-long-${System.nanoTime()}").apply { mkdirs() }
    try {
      val file = encodeSignal(dir, seconds = 600, rate = 16_000)
      val peaks = WaveformPeaks()
      val start = SystemClock.elapsedRealtime()
      RandomAccessFile(file, "r").use { PcmDecoder.stream(it.fd, sink = peaks::add) }
      val wave = peaks.bars(60)
      Log.i("QuadernoWaveform", "Decodifica e picchi M4A di 10 minuti in ${SystemClock.elapsedRealtime() - start} ms")
      assertEnvelope(wave)
    } finally {
      dir.deleteRecursively()
    }
  }
}
