package dev.pampa.pampanotes.quaderno.voiceexport

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.pampa.pampanotes.core.audio.PcmDecoder
import dev.pampa.pampanotes.core.audio.Resampler
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A recording made somewhere else, as an MP3 or a voice message, written again as the app writes its own: so it can be cut, listened to
 * from a word and sent to anybody as all the others. One voice is enough: two channels become one.
 */
internal object VoiceConvert {
  /** By its first bytes: the name and the type say what they want. A film has a voice too, and a photo of an iPhone begins like one. */
  fun recognizes(head: ByteArray): Boolean {
    fun says(text: String, at: Int = 0) = head.size >= at + text.length && text.indices.all { head[at + it].toInt() == text[it].code }
    if (says("OggS") || says("fLaC") || says("#!AMR") || says("ID3") || says("RIFF") && says("WAVE", 8)) return true
    if (says("ftyp", 4)) return PHOTOS.none { says(it, 8) }
    if (head.size < 4) return false
    val (a, b, c, d) = List(4) { head[it].toInt() and 0xFF }
    if (a == 0x1A && b == 0x45 && c == 0xDF && d == 0xA3) return true
    // A frame of an MPEG sound: eleven ones, and then a version, a rate and a quality which exist. Without a layer it is an AAC.
    if (a != 0xFF || b and 0xE0 != 0xE0) return false
    return when (b shr 1 and 3) {
      0 -> b and 0xF0 == 0xF0 && c shr 2 and 15 < 13
      // Nobody writes the first layer any more, and a text in UTF-16 begins like it.
      3 -> false
      else -> b shr 3 and 3 != 1 && c shr 4 != 15 && c shr 4 != 0 && c shr 2 and 3 != 3
    }
  }

  /** @throws Exception when nobody on this device can hear it. */
  fun convert(source: File, target: File, checkCancelled: () -> Unit) {
    var writer: Writer? = null
    try {
      var resampler: Resampler? = null
      var from = 0
      FileInputStream(source).use { input ->
        PcmDecoder.stream(input.fd, checkpoint = checkCancelled) { mono, rate ->
          val out = writer ?: Writer(target, rateFor(rate), checkCancelled).also { writer = it }
          val same = resampler?.takeIf { from == rate } ?: Resampler(rate, out.rate).also { resampler = it; from = rate }
          out.write(same.process(mono))
        }
      }
      requireNotNull(writer) { "No sound" }.finish()
    } finally {
      writer?.close()
    }
  }

  /** The nearest one below which an AAC can have: a voice message keeps its own, a studio one comes down. */
  fun rateFor(rate: Int): Int = RATES.firstOrNull { it <= rate } ?: RATES.last()

  private class Writer(target: File, val rate: Int, private val checkCancelled: () -> Unit) : AutoCloseable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
    private val muxer = MediaMuxer(target.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var samples = 0L
    private var frames = 0L

    init {
      try {
        codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
          setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
          setInteger(MediaFormat.KEY_BIT_RATE, if (rate >= 32_000) 96_000 else 48_000)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
      } catch (failure: Exception) {
        close()
        throw failure
      }
    }

    fun write(mono: ShortArray) {
      var at = 0
      while (at < mono.size) {
        checkCancelled()
        val index = codec.dequeueInputBuffer(WAIT_US)
        if (index >= 0) {
          val buffer = checkNotNull(codec.getInputBuffer(index)).apply { clear() }.order(ByteOrder.nativeOrder()).asShortBuffer()
          val count = minOf(buffer.remaining(), mono.size - at)
          buffer.put(mono, at, count)
          codec.queueInputBuffer(index, 0, count * 2, samples * 1_000_000L / rate, 0)
          at += count
          samples += count
        }
        drain(0)
      }
    }

    fun finish() {
      require(samples > 0) { "No sound" }
      while (true) {
        checkCancelled()
        val index = codec.dequeueInputBuffer(WAIT_US)
        if (index >= 0) {
          codec.queueInputBuffer(index, 0, 0, samples * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
          break
        }
        drain(0)
      }
      while (!drain(WAIT_US)) checkCancelled()
      require(track >= 0 && frames > 0) { "No sound" }
      info.set(0, 0, frames * FRAME * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
      muxer.writeSampleData(track, ByteBuffer.allocateDirect(1), info)
      muxer.stop()
      track = -1
    }

    /** True at the end. */
    private fun drain(waitUs: Long): Boolean {
      while (true) {
        val index = codec.dequeueOutputBuffer(info, waitUs)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          // Only what the sound is. What the encoder says of its own delay would shift every word by a hair.
          val config = aacLcConfig(rate, 1, requireNotNull(codec.outputFormat.getByteBuffer("csd-0")))
          track = muxer.addTrack(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply { setByteBuffer("csd-0", ByteBuffer.wrap(config)) })
          muxer.start()
          continue
        }
        if (index < 0) return false
        val last = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
          check(track >= 0)
          val data = checkNotNull(codec.getOutputBuffer(index))
          data.position(info.offset).limit(info.offset + info.size)
          val size = info.size
          val offset = info.offset
          info.set(offset, size, frames++ * FRAME * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_KEY_FRAME)
          muxer.writeSampleData(track, data, info)
        }
        codec.releaseOutputBuffer(index, false)
        if (last) return true
      }
    }

    override fun close() {
      runCatching { codec.stop() }
      runCatching { codec.release() }
      runCatching { muxer.release() }
    }
  }

  private const val WAIT_US = 10_000L
  private const val FRAME = 1024L
  private val RATES = listOf(48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000)
  private val PHOTOS = listOf("heic", "heix", "heim", "heis", "hevc", "mif1", "msf1", "avif", "avis")
}
