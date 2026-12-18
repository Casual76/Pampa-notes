package dev.pampa.pampanotes.quaderno.voiceexport

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.audio.PcmDecoder
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WaveformPreviewDeviceTest {
  @get:Rule val files = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

  @Test(timeout = 180_000L)
  fun samplesSyntheticAacAndLeavesOriginalDecodableAfterRevocation() {
    val name = files.newFile()
    RandomAccessFile(name, "rw").use { source ->
      check(name.delete())
      writeTenMinutes(source)
      val length = source.length()
      source.seek(7)

      // In emulazione verifichiamo il codec senza una soglia di velocità della macchina ospite.
      val peaks = requireNotNull(WaveformPreview.sampleWithClock(source, files.root, 600_000, 16,
        checkpoint = { assertTrue(files.root.listFiles()!!.isEmpty()) }, nanoTime = { 0L }))
      assertEquals(16, peaks.size)
      for (bar in peaks.indices) {
        if (bar in 5..10) assertTrue("Tono assente nella barra $bar", peaks[bar] in 8000..32768)
        else assertTrue("Contaminazione nella barra $bar", peaks[bar] in 0..1000)
      }
      assertEquals(7L, source.filePointer)
      assertNull(WaveformPreview.sample(source, files.root, 601_000, 16) {})
      assertEquals(7L, source.filePointer)

      var polls = 0
      val revoked = SecurityException()
      assertSame(revoked, assertThrows(SecurityException::class.java) {
        WaveformPreview.sampleWithClock(source, files.root, 600_000, 16,
          checkpoint = { if (++polls == 100) throw revoked }, nanoTime = { 0L })
      })
      assertTrue(files.root.listFiles()!!.isEmpty())
      assertEquals(length, source.length())
      assertEquals(7L, source.filePointer)

      // L'integrale può rileggere il primo blocco dallo stesso descrittore.
      source.seek(0)
      val stop = CancellationException()
      assertSame(stop, assertThrows(CancellationException::class.java) {
        PcmDecoder.stream(source.fd) { mono, rate ->
          assertEquals(16_000, rate)
          assertTrue(mono.isNotEmpty())
          throw stop
        }
      })
    }
  }

  /** Riusa due pacchetti stabili per produrre 9375 AU da 64 ms, senza PCM su disco. */
  private fun writeTenMinutes(source: RandomAccessFile) {
    val (silence, tone) = encodePackets()
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16_000, 1)
    format.setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(0x14, 0x08))) // AAC-LC mono, 16 kHz.
    val muxer = MediaMuxer(source.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    try {
      val track = muxer.addTrack(format)
      muxer.start()
      val info = MediaCodec.BufferInfo()
      repeat(9375) { index ->
        // Tono nel terzo centrale e un impulso fuori dalle sonde della prima barra.
        val packet = if (index in 3125 until 6250 || index == 16) tone else silence
        packet.rewind()
        info.set(0, packet.remaining(), index * 64_000L, MediaCodec.BUFFER_FLAG_KEY_FRAME)
        muxer.writeSampleData(track, packet, info)
      }
      info.set(0, 0, 600_000_000L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
      muxer.writeSampleData(track, silence, info)
      muxer.stop()
    } finally {
      muxer.release()
    }
  }

  private fun encodePackets(): Pair<ByteBuffer, ByteBuffer> {
    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 16_000, 1).apply {
      setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
      setInteger(MediaFormat.KEY_BIT_RATE, 32_000)
    }
    val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    try {
      codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
      codec.start()
      val info = MediaCodec.BufferInfo()
      var queued = 0
      val encoded = mutableListOf<ByteBuffer>()
      while (encoded.size < 24) {
        check(!Thread.currentThread().isInterrupted)
        if (queued <= 32) {
          val index = codec.dequeueInputBuffer(10_000)
          if (index >= 0) {
            val end = queued == 32
            val input = checkNotNull(codec.getInputBuffer(index)).order(ByteOrder.nativeOrder())
            input.clear()
            if (!end) repeat(1024) { i ->
              // 32 periodi per pacchetto, per poter ripetere lo stesso tono a 500 Hz.
              val value = if (queued < 12) 0 else (18_000 * sin(2 * PI * i / 32)).toInt()
              input.putShort(value.toShort())
            }
            codec.queueInputBuffer(index, 0, input.position(), queued * 64_000L,
              if (end) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            queued++
          }
        }
        val index = codec.dequeueOutputBuffer(info, 10_000)
        if (index >= 0) {
          if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
            val data = checkNotNull(codec.getOutputBuffer(index))
            data.position(info.offset)
            data.limit(info.offset + info.size)
            encoded.add(ByteBuffer.allocateDirect(info.size).apply { put(data); flip() })
          }
          codec.releaseOutputBuffer(index, false)
          if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
      }
      return encoded[5] to encoded[23]
    } finally {
      codec.release()
    }
  }
}
