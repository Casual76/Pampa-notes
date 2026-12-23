package dev.pampa.pampanotes.quaderno.voiceexport

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.audio.ChunkEncoder
import dev.pampa.pampanotes.core.audio.ChunkSpec
import dev.pampa.pampanotes.core.audio.PcmDecoder
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CurrentAudioDeviceTest {
  @get:Rule val files = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
  private val marker = "FOTO-E-POSIZIONE-PRIVATE"
  private val rate = 48_000
  private enum class ExtraTrack { AUDIO, METADATA }

  @Test fun importaSoloAacSingoloSenzaGpsEConservaDurataESegnaleAncheInUscita() {
    val scratch = files.newFolder()
    for (extra in ExtraTrack.entries) {
      val multiple = recording(extra)
      assertThrows(IllegalArgumentException::class.java) {
        VoiceImport.prepare(multiple, scratch, "Audio", "root")
      }
      assertTrue(scratch.listFiles()!!.isEmpty())
    }

    val source = recording()
    assertNotNull(location(source))
    val prepared = VoiceImport.prepare(source, scratch, "Audio", "root")
    val part = prepared.document.recordings.single().parts.single()
    val clean = prepared.files.values.single()
    val timeline = RandomAccessFile(clean, "r").use { inspectM4a(it) }
    assertEquals("audio/mp4", part.asset.mime)
    assertEquals(NotebookArchive.sha256(clean), part.asset.sha256)
    assertEquals(timeline.durationUs / 1000, part.durationMs)
    assertTrue(abs(part.durationMs - 1500) < 50)
    assertNull(location(clean))
    val target = files.newFile()
    assertEquals("audio/mp4", CurrentAudio.project(part, clean, target))
    val before = PcmDecoder.decodeToPcm(source, files.newFile())
    assertTrue(before.frameEnergies.count { it > .1f } >= 9)
    for (audio in listOf(clean, target)) {
      val decoded = PcmDecoder.decodeToPcm(audio, files.newFile())
      assertEquals(before.durationMs, decoded.durationMs)
      assertArrayEquals(before.frameEnergies, decoded.frameEnergies, .001f)
    }
  }

  /**
   * Lotto BO · Each cut leaves out the packets it falls in. Once the copy kept the length which was asked for, and after two
   * cuts it no longer matched its own file: the app refused to play what it had written.
   */
  @Test fun bo01AVoiceCutAgainAndAgainIsStillTheLengthOfItsFile() {
    val scratch = files.newFolder()
    var file = recording()
    var part = part(file).copy(durationMs = RandomAccessFile(file, "r").use { inspectM4a(it).durationUs / 1000 })
    var drift = 0L
    repeat(4) { times ->
      val cut = part.copy(trimStartMs = 101, trimEndMs = part.durationMs - 101)
      val target = files.newFile()
      assertEquals("audio/mp4", CurrentAudio.project(cut, file, target))
      val lasting = CurrentAudio.lasting(target)
      drift += cut.effectiveDurationMs - lasting
      val asset = Asset(NotebookArchive.sha256(target), target.length(), "audio/mp4")
      val accepted = requireNotNull(VoiceImport.acceptableTimes(asset, target, scratch) {}) { "cut $times" }
      assertTrue("cut $times: $lasting in $accepted", lasting in accepted)
      part = RecordingPart(asset = asset, durationMs = lasting)
      file = target
    }
    assertTrue("a cut takes away a little more than it was asked: $drift", drift > 0)
  }

  @Test fun conservaPacchettiTempiEPosizioniSonoreMaNonLaPosizioneGpsONotePrivate() {
    val source = recording(ExtraTrack.METADATA)
    val original = source.readBytes()
    val target = files.newFile()
    assertTrue(original.toString(Charsets.ISO_8859_1).contains(marker))
    assertNotNull(location(source))

    assertEquals("audio/mp4", CurrentAudio.project(part(source), source, target))
    assertArrayEquals(original, source.readBytes())
    assertFalse(target.readBytes().toString(Charsets.ISO_8859_1).contains(marker))
    assertNull(location(target))

    readAudio(source) { before ->
      readAudio(target) { after ->
        assertEquals(1, after.trackCount)
        val a = ByteBuffer.allocate(4096)
        val b = ByteBuffer.allocate(4096)
        var frames = 0
        while (before.sampleTrackIndex >= 0) {
          a.clear()
          b.clear()
          val size = before.readSampleData(a, 0)
          assertEquals(size, after.readSampleData(b, 0))
          assertArrayEquals(a.array().copyOf(size), b.array().copyOf(size))
          assertTrue(abs(before.sampleTime - after.sampleTime) <= 1_000_000L / rate + 1)
          assertEquals(before.advance(), after.advance())
          frames++
        }
        assertTrue(frames > 50)
      }
    }
    val raw = PcmDecoder.decodeToPcm(source, files.newFile())
    val clean = PcmDecoder.decodeToPcm(target, files.newFile())
    assertTrue(raw.frameEnergies.count { it > .1f } >= 9)
    assertEquals(raw.durationMs, clean.durationMs)
    assertArrayEquals(raw.frameEnergies, clean.frameEnergies, .001f)
  }

  @Test fun rifiutaDueTracceAudioEUnaDurataCheImplicherebbeUnTaglio() {
    val dual = recording(ExtraTrack.AUDIO)
    val single = recording(ExtraTrack.METADATA)
    val target = files.newFile()
    assertThrows(IllegalArgumentException::class.java) { CurrentAudio.project(part(dual), dual, target) }
    assertThrows(IllegalArgumentException::class.java) {
      CurrentAudio.project(part(single).copy(durationMs = 500), single, target)
    }
    assertEquals(0L, target.length())
  }

  private fun part(source: File) =
    RecordingPart(asset = Asset("a".repeat(64), source.length(), "audio/mp4"), durationMs = 1500)

  private fun recording(extra: ExtraTrack? = null): File {
    val pcm = files.newFile()
    val signal = ByteBuffer.allocate(rate * 3).order(ByteOrder.LITTLE_ENDIAN)
    repeat(rate * 3 / 2) { sample ->
      val active = sample / 48 % 500 in 150..249
      signal.putShort(if (active) (20_000 * sin(sample * .1)).toInt().toShort() else 0)
    }
    pcm.writeBytes(signal.array())
    val aac = ChunkEncoder.encode(pcm, rate, ChunkSpec(0, 0, 1500), files.newFolder())
    assertEquals("audio/mp4", aac.mime)
    val file = files.newFile()
    readAudio(aac.file) { input ->
      val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      try {
        muxer.setLocation(44.5f, 11.25f)
        val format = input.getTrackFormat(0)
        val audio = muxer.addTrack(format)
        val other = when (extra) {
          ExtraTrack.AUDIO -> muxer.addTrack(format)
          ExtraTrack.METADATA -> muxer.addTrack(MediaFormat().apply {
            setString(MediaFormat.KEY_MIME, "application/private")
          })
          null -> null
        }
        muxer.start()
        val info = MediaCodec.BufferInfo()
        val data = ByteBuffer.allocate(4096)
        val metadata = ByteBuffer.wrap(marker.toByteArray())
        var frames = 0
        while (input.sampleTrackIndex >= 0) {
          data.clear()
          val size = input.readSampleData(data, 0)
          require(size > 0) { "Unexpected AAC sample size $size after $frames packets" }
          info.set(0, size, input.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
          muxer.writeSampleData(audio, data, info)
          if (other != null && extra == ExtraTrack.AUDIO) {
            muxer.writeSampleData(other, data, info)
          } else if (other != null) {
            info.set(0, metadata.capacity(), input.sampleTime, 0)
            muxer.writeSampleData(other, metadata, info)
          }
          frames++
          if (!input.advance()) break
        }
        assertTrue(frames > 50)
        muxer.stop()
      } finally {
        muxer.release()
      }
    }
    return file
  }

  private fun readAudio(file: File, block: (MediaExtractor) -> Unit) {
    val extractor = MediaExtractor()
    try {
      extractor.setDataSource(file.path)
      extractor.selectTrack((0 until extractor.trackCount).single {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
      })
      block(extractor)
    } finally {
      extractor.release()
    }
  }

  private fun location(file: File): String? {
    val retriever = MediaMetadataRetriever()
    try {
      retriever.setDataSource(file.path)
      return retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)
    } finally {
      retriever.release()
    }
  }
}
