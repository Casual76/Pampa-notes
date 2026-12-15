package dev.pampa.pampanotes.quaderno.voiceexport

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

internal class AacClock(
  private val timeline: M4aTimeline,
  private val rate: Int,
  durationMs: Long,
  private val forImport: Boolean = false,
) {
  private val frameUs = 1024_000_000L / rate
  private var lastUs = -1L
  private var count = 0

  init {
    val paddingMs = 2 * frameUs / 1000 + 1
    require(durationMs == 0L || abs(timeline.durationUs / 1000 - durationMs) <= paddingMs)
    if (forImport) checkTime(timeline.samples, timeline.durationUs)
  }

  // AAC-LC has 1024 samples per packet. Round the total, never each packet.
  private fun checkTime(index: Int, timeUs: Long) =
    require(abs(timeUs - index * 1024_000_000L / rate) <= 1000) { "Unexpected AAC timing" }

  fun packet(timeUs: Long) {
    require(count < timeline.samples && timeUs > lastUs && timeUs < timeline.durationUs)
    require(count > 0 || timeUs == 0L)
    if (forImport) checkTime(count, timeUs)
    lastUs = timeUs
    count++
  }

  fun finish() {
    require(count == timeline.samples && abs(timeline.durationUs - lastUs - frameUs) <= 1000)
  }
}

internal fun aacLcConfig(rate: Int, channels: Int, csd: ByteBuffer): ByteArray {
  val frequency = listOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050,
    16_000, 12_000, 11_025, 8_000, 7_350).indexOf(rate)
  require(frequency >= 0 && channels in 1..2)
  val config = (2 shl 11) or (frequency shl 7) or (channels shl 3)
  val input = csd.duplicate().order(ByteOrder.BIG_ENDIAN)
  require(input.remaining() >= 2 && input.short.toInt() == config)
  if (input.hasRemaining()) {
    require(input.remaining() == 3 && input.short.toInt() == 0x56e5 && input.get().toInt() == 0)
  }
  return byteArrayOf((config shr 8).toByte(), config.toByte())
}

internal fun projectAac(
  input: RandomAccessFile,
  target: File,
  timeline: M4aTimeline,
  durationMs: Long,
  forImport: Boolean = false,
  checkCancelled: () -> Unit = {},
): M4aTimeline {
  val extractor = MediaExtractor()
  try {
    input.seek(0)
    extractor.setDataSource(input.fd)
    if (forImport) require(extractor.trackCount == 1) { "Expected a single audio track" }
    val track = requireNotNull((0 until extractor.trackCount).singleOrNull {
      extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    })
    val format = extractor.getTrackFormat(track)
    require(format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC)
    val delay = if (Build.VERSION.SDK_INT >= 30) MediaFormat.KEY_ENCODER_DELAY else "encoder-delay"
    val padding = if (Build.VERSION.SDK_INT >= 30) MediaFormat.KEY_ENCODER_PADDING else "encoder-padding"
    for (key in listOf(MediaFormat.KEY_IS_ADTS, delay, padding)) {
      require(!format.containsKey(key) || format.getInteger(key) == 0)
    }
    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    val config = aacLcConfig(rate, channels, requireNotNull(format.getByteBuffer("csd-0")))
    val clock = AacClock(timeline, rate, durationMs, forImport)
    val roundingUs = 1_000_000L / rate + 1
    require(abs(format.getLong(MediaFormat.KEY_DURATION) - timeline.durationUs) <= 1000)

    val clean = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
    clean.setByteBuffer("csd-0", ByteBuffer.wrap(config))
    extractor.selectTrack(track)
    checkCancelled()
    RandomAccessFile(target, "rw").use { output ->
      output.setLength(0)
      val muxer = MediaMuxer(output.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      try {
        val audio = muxer.addTrack(clean)
        muxer.start()
        val data = ByteBuffer.allocateDirect(65536)
        val info = MediaCodec.BufferInfo()
        var remaining = if (forImport) input.length() else Long.MAX_VALUE
        // The API 26 extractor can advance past the last packet. Verify the count independently below.
        while (extractor.sampleTrackIndex >= 0) {
          require(extractor.sampleTrackIndex == track)
          val timeUs = extractor.sampleTime
          clock.packet(timeUs)
          val flags = extractor.sampleFlags
          require(flags == 0 || flags == MediaExtractor.SAMPLE_FLAG_SYNC)
          data.clear()
          val size = extractor.readSampleData(data, 0)
          require(size in 1..data.capacity() && size <= remaining)
          remaining -= size
          info.set(0, size, timeUs, if (flags == MediaExtractor.SAMPLE_FLAG_SYNC) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
          muxer.writeSampleData(audio, data, info)
          checkCancelled()
          if (!extractor.advance()) break
        }
        clock.finish()
        info.set(0, 0, timeline.durationUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        muxer.writeSampleData(audio, data, info)
        muxer.stop()
      } finally {
        muxer.release()
      }
      val written = inspectM4a(output, checkCancelled = checkCancelled)
      require(written.samples == timeline.samples && abs(written.durationUs - timeline.durationUs) <= roundingUs)
      return written
    }
  } finally {
    extractor.release()
  }
}

/**
 * Lotto F (T24) · Proietta in un nuovo contenitore MP4/AAC-LC pulito solo i pacchetti compresi nell'intervallo
 * `[trimStartMs, trimEndMs)`, ribasando i timestamp da `0` così nessun byte tagliato sopravvive in uscita.
 */
internal fun projectAacTrimmed(
  input: RandomAccessFile,
  target: File,
  timeline: M4aTimeline,
  durationMs: Long,
  trimStartMs: Long,
  trimEndMs: Long,
  checkCancelled: () -> Unit = {},
): M4aTimeline {
  val extractor = MediaExtractor()
  try {
    input.seek(0)
    extractor.setDataSource(input.fd)
    val track = requireNotNull((0 until extractor.trackCount).singleOrNull {
      extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
    })
    val format = extractor.getTrackFormat(track)
    require(format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC)
    val delay = if (Build.VERSION.SDK_INT >= 30) MediaFormat.KEY_ENCODER_DELAY else "encoder-delay"
    val padding = if (Build.VERSION.SDK_INT >= 30) MediaFormat.KEY_ENCODER_PADDING else "encoder-padding"
    for (key in listOf(MediaFormat.KEY_IS_ADTS, delay, padding)) {
      require(!format.containsKey(key) || format.getInteger(key) == 0)
    }
    val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
    val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    val config = aacLcConfig(rate, channels, requireNotNull(format.getByteBuffer("csd-0")))
    val clock = AacClock(timeline, rate, durationMs, forImport = false)
    val frameUs = 1024_000_000L / rate
    val roundingUs = 1_000_000L / rate + 1
    require(abs(format.getLong(MediaFormat.KEY_DURATION) - timeline.durationUs) <= 1000)

    require(timeline.durationUs > 0L)
    val trimStartUs = (trimStartMs.coerceAtLeast(0L) * 1000L).coerceAtMost((timeline.durationUs - 1L).coerceAtLeast(0L))
    val rawTrimEndUs = (trimEndMs.coerceAtLeast(trimStartMs) * 1000L).coerceIn(trimStartUs + 1L, timeline.durationUs)
    val trimEndActive = rawTrimEndUs < timeline.durationUs || trimEndMs < durationMs
    // LOW-3 · Se il taglio finale cade nel padding encoder oltre `timeline.durationUs`, esclude comunque l'ultimo pacchetto.
    val trimEndUs = if (trimEndActive && rawTrimEndUs >= timeline.durationUs) {
      (timeline.durationUs - frameUs).coerceAtLeast(trimStartUs + 1L)
    } else rawTrimEndUs
    val trimStartActive = trimStartUs > 0L

    val clean = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
    clean.setByteBuffer("csd-0", ByteBuffer.wrap(config))
    extractor.selectTrack(track)
    checkCancelled()
    var keptCount = 0
    var firstKeptUs = -1L
    var lastOutUs = 0L
    var fallbackBytes: ByteArray? = null
    var fallbackFlags = 0
    RandomAccessFile(target, "rw").use { output ->
      output.setLength(0)
      val muxer = MediaMuxer(output.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      try {
        val audio = muxer.addTrack(clean)
        muxer.start()
        val data = ByteBuffer.allocateDirect(65536)
        val info = MediaCodec.BufferInfo()
        while (extractor.sampleTrackIndex >= 0) {
          require(extractor.sampleTrackIndex == track)
          val timeUs = extractor.sampleTime
          clock.packet(timeUs)
          val flags = extractor.sampleFlags
          require(flags == 0 || flags == MediaExtractor.SAMPLE_FLAG_SYNC)
          // H1 · Esclude i pacchetti AAC a cavallo del taglio così nessun audio tagliato sopravvive e clean.sha256 != original.sha256.
          val strictKeep = (!trimStartActive || timeUs >= trimStartUs) &&
            (!trimEndActive || timeUs + frameUs <= trimEndUs)
          val isFallbackCandidate = keptCount == 0 &&
            (fallbackBytes == null || (timeUs <= trimStartUs && timeUs + frameUs + 1000L > trimStartUs))
          if (strictKeep || isFallbackCandidate) {
            data.clear()
            val size = extractor.readSampleData(data, 0)
            require(size in 1..data.capacity())
            if (strictKeep) {
              fallbackBytes = null
              if (firstKeptUs < 0L) firstKeptUs = timeUs
              val outTimeUs = (timeUs - firstKeptUs).coerceAtLeast(0L)
              lastOutUs = outTimeUs
              info.set(0, size, outTimeUs, if (flags == MediaExtractor.SAMPLE_FLAG_SYNC) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
              muxer.writeSampleData(audio, data, info)
              keptCount++
            } else {
              val copy = ByteArray(size)
              data.rewind()
              data.get(copy)
              fallbackBytes = copy
              fallbackFlags = flags
            }
          }
          checkCancelled()
          if (!extractor.advance()) break
        }
        clock.finish()
        if (keptCount == 0) {
          val fb = requireNotNull(fallbackBytes) { "Empty audio trim window" }
          data.clear()
          data.put(fb)
          data.flip()
          lastOutUs = 0L
          info.set(0, fb.size, 0L, if (fallbackFlags == MediaExtractor.SAMPLE_FLAG_SYNC) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
          muxer.writeSampleData(audio, data, info)
          keptCount = 1
        }
        info.set(0, 0, lastOutUs + frameUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        muxer.writeSampleData(audio, data, info)
        muxer.stop()
      } finally {
        muxer.release()
      }
      val written = inspectM4a(output, checkCancelled = checkCancelled)
      require(written.samples == keptCount && written.durationUs > 0L && abs(written.durationUs - (lastOutUs + frameUs)) <= roundingUs)
      return written
    }
  } finally {
    extractor.release()
  }
}
