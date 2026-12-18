package dev.pampa.pampanotes.quaderno

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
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
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformCache
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LottoGDeviceTest {
  private val cacheDir get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

  private fun toneSecond(rate: Int): ByteArray {
    val tone = ByteBuffer.allocate(rate * 2).order(ByteOrder.LITTLE_ENDIAN)
    repeat(rate) { i -> tone.putShort((20_000 * sin(2 * PI * 440 * i / rate)).toInt().toShort()) }
    return tone.array()
  }

  /** Tre tratti uguali. Si riusa un secondo di PCM anche nella prova da dieci minuti. */
  private fun encodeSignal(dir: File, seconds: Int, rate: Int): File {
    val silence = ByteArray(rate * 2)
    val tone = toneSecond(rate)
    val pcm = File(dir, "signal.pcm")
    pcm.outputStream().use { out ->
      repeat(seconds / 3) { out.write(silence) }
      repeat(seconds / 3) { out.write(tone) }
      repeat(seconds / 3) { out.write(silence) }
    }
    val encoded = ChunkEncoder.encode(pcm, rate, ChunkSpec(0, 0, seconds * 1000L), File(dir, "out")) { checkTimeout() }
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

  @Test fun m4aPeaksFollowDecodedAudioAndRespectMemoryCachePermission() = runBlocking {
    val dir = File(cacheDir, "lottog-m4a-${System.nanoTime()}").apply { mkdirs() }
    WaveformCache.clear()
    try {
      val file = encodeSignal(dir, seconds = 6, rate = 48_000)
      val asset = Asset(NotebookArchive.sha256(file), file.length(), ChunkEncoder.M4A_MIME)
      val part = RecordingPart(asset = asset, durationMs = 6_000)
      val store = NotebookStore(File(dir, "store"))
      val saved = store.save(
        NotebookDocument(info = NoteInfo(title = "Lotto G"), recordings = listOf(Recording(parts = listOf(part)))),
        assets = mapOf(asset.sha256 to file),
      )
      val key = WaveformCache.Key(asset.sha256, 60, part.durationMs)
      val uncached = AudioWaveform.extract(dir, store, saved.info.id, part, barCount = 60, cacheAllowed = { false })
      assertEnvelope(uncached)
      assertNull(WaveformCache.read(key) { true })

      val first = AudioWaveform.extract(dir, store, saved.info.id, part, barCount = 60, cacheAllowed = { true })
      assertEnvelope(first)
      assertEquals(first, WaveformCache.read(key) { true })
      assertFalse(File(dir, "quaderno-waveforms").exists())
      // Lo store vuoto non può fornire l'audio. Solo la cache può restituire le stesse barre.
      val empty = NotebookStore(File(dir, "empty"))
      val second = AudioWaveform.extract(dir, empty, saved.info.id, part, barCount = 60, cacheAllowed = { true })
      assertEquals(first, second)
      val blocked = AudioWaveform.extract(dir, empty, saved.info.id, part, barCount = 60, cacheAllowed = { false })
      assertEquals(List(60) { 0.35f }, blocked)
    } finally {
      WaveformCache.clear()
      dir.deleteRecursively()
    }
  }

  private fun decodeAndCheckDuration(file: File, expectedMs: Long): List<Float> {
    var decodedMs = 0.0
    var decoded = false
    val wave = RandomAccessFile(file, "r").use { raf ->
      AudioWaveform.extractFromRaf(raf, durationMs = expectedMs, bars = 60,
        checkActive = ::checkTimeout, onPeaks = { decoded = true },
        decode = { fd, checkpoint, sink ->
          PcmDecoder.stream(fd, checkpoint = checkpoint) { mono, rate ->
            decodedMs += mono.size * 1000.0 / rate
            sink(mono, rate)
          }
        })
    }
    assertTrue("Decodifica incompleta o ripiego sui pacchetti", decoded)
    // AAC-LC a 16 kHz usa frame da 64 ms. Un secondo copre ritardo iniziale e padding finale dei codec.
    assertEquals("Durata dei campioni PCM decodificati", expectedMs.toDouble(), decodedMs, 1000.0)
    return wave
  }

  // Codifica e decodifica di 10 minuti: sotto l'emulazione software (TCG) di un server carico
  // Android 11 ha superato i 300 s; il limite resta solo una rete di sicurezza, non una soglia.
  @Test(timeout = 900_000L)
  fun logTenMinuteM4aDecodeTime() {
    val dir = File(cacheDir, "lottog-long-${System.nanoTime()}").apply { mkdirs() }
    try {
      val file = encodeSignal(dir, seconds = 600, rate = 16_000)
      val start = SystemClock.elapsedRealtime()
      val wave = decodeAndCheckDuration(file, 600_000L)
      Log.i("QuadernoWaveform", "Decodifica e picchi M4A di 10 minuti in ${SystemClock.elapsedRealtime() - start} ms")
      assertEnvelope(wave)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test(timeout = 600_000L)
  fun logOneHourM4aEncodeAndWaveformTimeOnHardware() {
    assumeFalse(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Build.FINGERPRINT.startsWith("generic"))
    val file = File.createTempFile("lottog-hour-", ".m4a", cacheDir)
    try {
      val start = SystemClock.elapsedRealtime()
      encodeHour(file)
      val elapsed = SystemClock.elapsedRealtime() - start
      Log.i("QuadernoWaveform", "Codifica M4A di 60 minuti in ${elapsed} ms, ${file.length()} byte")
      assertTrue(file.length() in 1L..60_000_000L)

      val decodeStart = SystemClock.elapsedRealtime()
      val wave = decodeAndCheckDuration(file, 3_600_000L)
      val decodeTime = SystemClock.elapsedRealtime() - decodeStart
      Log.i("QuadernoWaveform", "Estrazione barre M4A di 60 minuti in ${decodeTime} ms")
      assertEnvelope(wave)
      if (InstrumentationRegistry.getArguments().getString("quadernoWaveform") == "preview") {
        measurePreview(file, wave)
      }
    } finally {
      file.delete()
    }
  }

  /** Include l'accesso al PN, la copia verificata e l'esecuzione delle sonde, escluso il disegno. */
  private fun measurePreview(file: File, expected: List<Float>) {
    val directory = File(cacheDir, "qn-preview-${System.nanoTime()}").apply { check(mkdirs()) }
    try {
      val store = NotebookStore(File(directory, "store"))
      val asset = Asset(NotebookArchive.sha256(file), file.length(), ChunkEncoder.M4A_MIME)
      val part = RecordingPart(asset = asset, durationMs = 3_600_000)
      val note = store.save(NotebookDocument(recordings = listOf(Recording(parts = listOf(part)))), mapOf(asset.sha256 to file))
      var estimate: List<Float>? = null
      var estimatedMs: Long? = null
      var measuredMs: Long? = null
      val start = SystemClock.elapsedRealtime()
      val final = runBlocking {
        AudioWaveform.extract(directory, store, note.info.id, part, barCount = 60, onDraft = { draft ->
          checkTimeout()
          val elapsed = SystemClock.elapsedRealtime() - start
          if (draft.sampled && estimatedMs == null) {
            estimatedMs = elapsed
            estimate = draft.peaks
          }
          if (draft.decoded > 0 && measuredMs == null) measuredMs = elapsed
        })
      }
      val full = SystemClock.elapsedRealtime() - start
      Log.i("QuadernoWaveform", "Ora da PN, ms stima=$estimatedMs primaBarra=$measuredMs integrale=$full")
      assertEquals(expected, final)
      assertNotNull("La lettura integrale deve aggiornare il grafico", measuredMs)
      assertEnvelope(requireNotNull(estimate) { "Sonde non disponibili su questo codec" })
    } finally { directory.deleteRecursively() }
  }

  private fun checkTimeout() {
    if (Thread.currentThread().isInterrupted) throw CancellationException("Tempo della prova esaurito")
  }

  /** Genera il PCM a blocchi per evitare un file intermedio da 115 MB. */
  private fun encodeHour(file: File) {
    val rate = 16_000
    val tone = toneSecond(rate)
    val silence = ByteArray(tone.size)
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
      setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
      setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
    }
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    try {
      codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      codec.start()
      val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      try {
        val info = MediaCodec.BufferInfo()
        var track = -1
        var samples = 0
        var inputEnded = false
        while (true) {
          checkTimeout()
          if (!inputEnded) {
            val index = codec.dequeueInputBuffer(1_000L)
            if (index >= 0) {
              val timeUs = samples * 1_000_000L / rate
              val second = samples / rate
              if (second == 3600) {
                codec.queueInputBuffer(index, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                inputEnded = true
              } else {
                val pcm = if (second in 1200 until 2400) tone else silence
                val input = checkNotNull(codec.getInputBuffer(index))
                input.clear()
                val offset = samples % rate
                val count = minOf(input.remaining() / 2, rate - offset, 1024)
                check(count > 0)
                input.put(pcm, offset * 2, count * 2)
                codec.queueInputBuffer(index, 0, count * 2, timeUs, 0)
                samples += count
              }
            }
          }
          val output = codec.dequeueOutputBuffer(info, if (inputEnded) 10_000L else 0L)
          if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            track = muxer.addTrack(codec.outputFormat)
            muxer.start()
          } else if (output >= 0) {
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
              muxer.writeSampleData(track, checkNotNull(codec.getOutputBuffer(output)), info)
            }
            codec.releaseOutputBuffer(output, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
          }
        }
        muxer.stop()
      } finally {
        muxer.release()
      }
    } finally {
      codec.release()
    }
  }
}
