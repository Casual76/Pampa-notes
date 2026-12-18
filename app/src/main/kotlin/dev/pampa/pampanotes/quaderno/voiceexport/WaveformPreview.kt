package dev.pampa.pampanotes.quaderno.voiceexport

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import dev.pampa.pampanotes.core.audio.PcmDecoder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import kotlin.math.abs

private const val SAMPLES = 1024
private const val GROUP = 6
private const val WARMUP = 2 * SAMPLES
private const val LIMIT_NS = 3_000_000_000L

/** Stima provvisoria in picchi PCM mono grezzi. Un minimo non certifica il silenzio. */
internal object WaveformPreview {
  fun sample(
    source: RandomAccessFile,
    cacheDir: File,
    durationMs: Long,
    bars: Int,
    checkpoint: () -> Unit,
  ): IntArray? = sampleWithClock(source, cacheDir, durationMs, bars, checkpoint, System::nanoTime)

  internal fun sampleWithClock(
    source: RandomAccessFile,
    cacheDir: File,
    durationMs: Long,
    bars: Int,
    checkpoint: () -> Unit,
    nanoTime: () -> Long,
  ): IntArray? = previewAttempt(source, checkpoint, nanoTime) { poll ->
    if (!eligible(bars, durationMs)) return@previewAttempt null
    val timeline = inspectM4a(source, forImport = true, checkCancelled = poll)
    poll()
    val file = File.createTempFile("wave-", ".tmp", cacheDir)
    try {
      RandomAccessFile(file, "rw").use { output ->
        // Anche il costruttore del muxer può scrivere. Prima va scollegato il nome.
        check(file.delete())
        val plan = remux(source, output, timeline, durationMs, bars, poll)
        poll()
        require(output.length() in 1L..2_097_152L)
        val written = inspectM4a(output, checkCancelled = poll)
        require(written.samples == plan.packets && abs(written.durationUs - plan.pts(plan.packets)) <= 1000)
        output.seek(0)
        val peaks = PreviewPeaks(plan)
        poll()
        PcmDecoder.stream(output.fd, checkpoint = poll, sink = peaks::add)
        peaks.finish()
      }
    } finally {
      file.delete()
    }
  }

  private fun remux(
    source: RandomAccessFile,
    output: RandomAccessFile,
    timeline: M4aTimeline,
    durationMs: Long,
    bars: Int,
    poll: () -> Unit,
  ): PreviewPlan {
    val extractor = MediaExtractor()
    try {
      source.seek(0)
      extractor.setDataSource(source.fd)
      poll()
      require(extractor.trackCount == 1)
      val format = extractor.getTrackFormat(0)
      require(format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC)
      // I nomi delle chiavi di ritardo e padding sono disponibili anche prima dell'API 30.
      for (key in listOf(MediaFormat.KEY_IS_ADTS, "encoder-delay", "encoder-padding")) {
        require(!format.containsKey(key) || format.getInteger(key) == 0)
      }
      if (format.containsKey(MediaFormat.KEY_AAC_PROFILE)) {
        require(format.getInteger(MediaFormat.KEY_AAC_PROFILE) == MediaCodecInfo.CodecProfileLevel.AACObjectLC)
      }
      val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      val csd = aacLcConfig(rate, channels, requireNotNull(format.getByteBuffer("csd-0")))
      val plan = PreviewPlan(bars, durationMs, rate, timeline)
      require(abs(format.getLong(MediaFormat.KEY_DURATION) - timeline.durationUs) <= 1000)
      plan.checkTiming(source, poll)
      source.seek(0)
      extractor.selectTrack(0)
      val clean = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
      clean.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
      poll()
      val muxer = MediaMuxer(output.fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
      try {
        val audio = muxer.addTrack(clean)
        muxer.start()
        // 768 pacchetti da al massimo 2 KiB lasciano 512 KiB per il contenitore.
        val data = ByteBuffer.allocateDirect(2048)
        val info = MediaCodec.BufferInfo()
        plan.copyPackets(
          checkpoint = poll,
          seek = { extractor.seekTo(it, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) },
          timeUs = {
            require(extractor.sampleTrackIndex == 0)
            extractor.sampleTime
          },
          advance = extractor::advance,
          write = { pts ->
            val flags = extractor.sampleFlags
            require(flags == 0 || flags == MediaExtractor.SAMPLE_FLAG_SYNC)
            data.clear()
            val size = extractor.readSampleData(data, 0)
            require(size in 1..data.capacity())
            info.set(0, size, pts, if (flags == 0) 0 else MediaCodec.BUFFER_FLAG_KEY_FRAME)
            muxer.writeSampleData(audio, data, info)
          },
        )
        poll()
        info.set(0, 0, plan.pts(plan.packets), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        muxer.writeSampleData(audio, data, info)
        muxer.stop()
      } finally {
        muxer.release()
      }
      return plan
    } finally {
      extractor.release()
    }
  }
}

internal fun previewAttempt(
  source: RandomAccessFile,
  checkpoint: () -> Unit,
  nanoTime: () -> Long = System::nanoTime,
  read: (poll: () -> Unit) -> IntArray?,
): IntArray? {
  val start = nanoTime()
  var revoked: Throwable? = null
  fun poll() {
    try {
      checkpoint()
    } catch (failure: Throwable) {
      // PcmDecoder può avvolgere l'eccezione del chiamante in TranscriptionError.Decode.
      revoked = failure
      throw failure
    }
    check(nanoTime() - start < LIMIT_NS)
  }

  val result = try {
    val position = source.filePointer
    try {
      poll()
      read(::poll)
    } finally {
      source.seek(position)
    }
  } catch (failure: Exception) {
    revoked?.let { throw it }
    if (failure is CancellationException) throw failure
    null
  }
  checkpoint()
  return result?.takeIf { nanoTime() - start < LIMIT_NS }
}

private fun eligible(bars: Int, durationMs: Long) =
  bars in 16..128 && durationMs in 600_000L..Int.MAX_VALUE.toLong() && durationMs >= 5000L * bars

/** Ogni gruppo comincia quattro pacchetti prima del centro, arrotondato per difetto. */
internal class PreviewPlan(
  val bars: Int,
  private val durationMs: Long,
  val rate: Int,
  private val timeline: M4aTimeline,
) {
  init {
    require(eligible(bars, durationMs) && rate in 7350..96_000)
    AacClock(timeline, rate, durationMs, forImport = true)
    require(abs(timeline.durationUs - durationMs * 1000) <= pts(2) + 1000)
  }

  val perBar = if (bars <= 64) 2 else 1
  val probes = perBar * bars
  val packets = GROUP * probes

  // inspectM4a ha già validato struttura, dimensioni e traccia unica. La durata totale
  // e i soli seek non escludono due salti di tempo opposti tra una sonda e l'altra.
  fun checkTiming(input: RandomAccessFile, poll: () -> Unit) = with(input) {
    fun child(parent: LongRange, name: String): LongRange {
      var offset = parent.first
      var found: LongRange? = null
      while (offset <= parent.last) {
        poll()
        seek(offset)
        val size = readInt().toUInt().toLong()
        val type = fourCC()
        val end = when (size) {
          0L -> parent.last + 1
          1L -> offset + readLong()
          else -> offset + size
        }
        require(end in filePointer..parent.last + 1 && type != "ctts")
        if (type == name) {
          require(found == null)
          found = filePointer until end
        }
        offset = end
      }
      return requireNotNull(found)
    }

    val movie = child(0L until length(), "moov")
    val media = child(child(movie, "trak"), "mdia")
    val header = child(media, "mdhd")
    seek(header.first)
    val wide = readUnsignedByte() == 1
    seek(header.first + if (wide) 20 else 12)
    val scale = readInt().toUInt().toLong()
    val table = child(child(child(media, "minf"), "stbl"), "stts")
    seek(table.first)
    require(readInt() == 0)
    val runs = readInt()
    require(runs in 1..4096 && table.last + 1 - filePointer == runs * 8L)
    val entries = ByteBuffer.wrap(ByteArray(runs * 8).also { readFully(it) })
    var count = 0
    var ticks = 0L
    // All'interno di una sequenza a passo costante basta verificare i due estremi.
    repeat(runs) {
      if (it % 128 == 0) poll()
      val n = entries.int
      val step = entries.int
      require(n in 1..timeline.samples - count && step > 0)
      count += n
      ticks += n.toLong() * step
      require(ticks <= Long.MAX_VALUE / 1_000_000 && matches(ticks * 1_000_000 / scale, count))
    }
    require(count == timeline.samples)
  }

  fun pts(index: Int) = index * 1_000_000L * SAMPLES / rate

  fun firstPacket(probe: Int): Int {
    val center = (2 * probe + 1) * durationMs * rate / (2L * probes * SAMPLES * 1000)
    return center.toInt() - 4
  }

  fun copyPackets(
    checkpoint: () -> Unit,
    seek: (Long) -> Unit,
    timeUs: () -> Long,
    advance: () -> Boolean,
    write: (Long) -> Unit,
  ) {
    var written = 0
    repeat(probes) { probe ->
      checkpoint()
      val first = firstPacket(probe)
      seek(pts(first))
      val actual = timeUs()
      // PREVIOUS_SYNC può cadere prima del gruppo, anche per l'arrotondamento del tempo.
      val skip = requireNotNull((0..2).firstOrNull { matches(actual, first - it) })
      for (offset in -skip until GROUP) {
        checkpoint()
        if (offset != -skip) {
          require(advance())
          require(matches(timeUs(), first + offset))
        }
        if (offset >= 0) write(pts(written++))
      }
    }
  }

  private fun matches(actual: Long, index: Int) = actual >= 0 && abs(actual - pts(index)) <= 1000
}

internal class PreviewPeaks(private val plan: PreviewPlan) {
  private val peaks = IntArray(plan.bars)
  private var received = 0

  fun add(mono: ShortArray, rate: Int) {
    require(rate == plan.rate && mono.size <= plan.packets * SAMPLES - received)
    var i = 0
    while (i < mono.size) {
      val group = received / (GROUP * SAMPLES)
      val offset = received % (GROUP * SAMPLES)
      val bar = group / plan.perBar
      val count = minOf(GROUP * SAMPLES - offset, mono.size - i)
      val end = i + count
      i += (WARMUP - offset).coerceIn(0, count)
      while (i < end) peaks[bar] = maxOf(peaks[bar], abs(mono[i++].toInt()))
      received += count
    }
  }

  fun finish(): IntArray {
    require(received == plan.packets * SAMPLES)
    return peaks
  }
}
