package dev.pampa.pampanotes.quaderno.voiceexport

import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import dev.pampa.pampanotes.core.audio.PcmDecoder
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.transcription.TranscriptionError
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal typealias WaveformDecode = (FileDescriptor, () -> Unit, (ShortArray, Int) -> Unit) -> Unit

/**
 * Lotto F (T24) · Estrae fuori dal main thread una forma d'onda compatta ([barCount] barre normalizzate `0f..1f`)
 * per l'anteprima del ritaglio non distruttivo, senza allocare buffer audio completi in RAM:
 * - WAV PCM: scansione diretta campionata a stride su `RandomAccessFile` (zero codec).
 * - M4A/AAC: picchi del PCM decodificato a blocchi. Le dimensioni dei pacchetti sono solo un ripiego.
 */
internal object AudioWaveform {
  private const val PREFIX = "wave-"
  private const val MIN_PACKET_BUFFER = 64 * 1024
  private const val MAX_PACKET_BUFFER = 16 * 1024 * 1024
  private const val IDLE_TIMEOUT_NS = 15_000_000_000L
  private val decoder = Semaphore(1)
  private val decodePcm: WaveformDecode = { fd, checkpoint, sink ->
    PcmDecoder.stream(fd, checkpoint = checkpoint, sink = sink)
  }

  /** H6 · Spazza all'avvio eventuali file residui di forma d'onda interrotti da arresti anomali. */
  fun sweepAbandoned(cacheDir: File): Boolean {
    // Nessun marcatore di migrazione: se una cancellazione fallisce si riprova al prossimo avvio.
    val legacy = File(cacheDir, "quaderno-waveforms").toPath()
    var clean = runCatching {
      if (!Files.notExists(legacy, NOFOLLOW_LINKS)) {
        // walkFileTree non segue i link, neppure se il link è la radice stessa.
        Files.walkFileTree(legacy, object : SimpleFileVisitor<Path>() {
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
          }
          override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
            if (error != null) throw error
            Files.delete(dir)
            return FileVisitResult.CONTINUE
          }
        })
      }
    }.isSuccess
    val children = runCatching { cacheDir.listFiles() }.getOrNull() ?: return false
    for (child in children) {
      if (!child.name.startsWith(PREFIX) || !child.name.endsWith(".tmp")) continue
      val deleted = runCatching {
        val path = child.toPath()
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) Files.deleteIfExists(path)
      }
      if (deleted.isFailure) clean = false
    }
    return clean
  }

  suspend fun extract(
    cacheDir: File,
    store: NotebookStore,
    noteId: String,
    part: RecordingPart,
    barCount: Int = 64,
    decode: WaveformDecode = decodePcm,
    onDraft: ((WaveformDraft) -> Unit)? = null,
    cacheAllowed: () -> Boolean = { false },
  ): List<Float> = withContext(Dispatchers.IO) {
    val bars = waveformBarCount(barCount)
    val key = WaveformCache.Key(part.asset.sha256, bars, part.durationMs)
    WaveformCache.read(key, cacheAllowed)?.let { return@withContext it }
    decoder.withPermit {
      ensureActive()
      // Durante l'attesa un'altra parte con la stessa impronta può aver già prodotto le barre.
      WaveformCache.read(key, cacheAllowed)?.let { return@withPermit it }
      var temp: File? = null
      try {
        val file = File.createTempFile(PREFIX, ".tmp", cacheDir)
        temp = file
        // H6 · Scollega il nome prima di scrivere l'audio, anche in caso di SIGKILL.
        RandomAccessFile(file, "r").use { raf ->
          file.outputStream().use { out ->
            check(file.delete())
            store.copyAsset(noteId, part.asset, out) { ensureActive() }
          }
          ensureActive()
          val progress = if (onDraft != null && part.durationMs >= 600_000L &&
              part.durationMs >= bars * 5000L && decode === decodePcm && raf.length() >= 4) {
            val riff = raf.readInt() == 0x52494646
            raf.seek(0)
            if (riff) null else WaveformProgress(bars, part.durationMs).also { progress ->
              val sample = WaveformPreview.sample(raf, cacheDir, part.durationMs, bars) { ensureActive() }
              ensureActive()
              if (sample != null) progress.initial(sample)?.let(onDraft)
            }
          } else null
          extractFromRaf(
            raf, part.durationMs, bars, progress = progress, onDraft = onDraft,
            checkActive = { ensureActive() },
            onPeaks = { WaveformCache.write(key, it, cacheAllowed) },
            decode = decode,
          )
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        ensureActive()
        if (onDraft != null) emptyList() else List(bars) { 0.35f }
      } finally {
        temp?.delete()
      }
    }
  }

  internal fun extractFromFile(file: File, durationMs: Long, barCount: Int = 64): List<Float> {
    val bars = waveformBarCount(barCount)
    if (!file.isFile) return List(bars) { 0.25f }
    return RandomAccessFile(file, "r").use { raf ->
      extractFromRaf(raf, durationMs, bars)
    }
  }

  internal fun extractFromRaf(
    raf: RandomAccessFile,
    durationMs: Long,
    bars: Int,
    checkActive: () -> Unit = {},
    onPeaks: (List<Float>) -> Unit = {},
    nanoTime: () -> Long = System::nanoTime,
    progress: WaveformProgress? = null,
    onDraft: ((WaveformDraft) -> Unit)? = null,
    decode: WaveformDecode = decodePcm,
  ): List<Float> {
    if (raf.length() < 4L) return if (onDraft != null) emptyList() else List(bars) { 0.35f }
    raf.seek(0L)
    val head = ByteArray(4)
    raf.readFully(head)
    raf.seek(0L)
    var cacheable = true
    val peaks = if (String(head, Charsets.US_ASCII) == "RIFF") {
      extractWavePeaks(raf, bars)
    } else {
      try {
        val accumulator = WaveformPeaks()
        // Il primo checkpoint segue apertura e configurazione del codec. Continua anche dopo l'EOS in ingresso.
        var lastOutput: Long? = null
        fun checkpoint() {
          checkActive()
          val now = nanoTime()
          val since = lastOutput
          if (since == null) lastOutput = now
          else if (now - since >= IDLE_TIMEOUT_NS) {
            throw TranscriptionError.Decode("Decoder senza uscita PCM da 15 secondi")
          }
        }
        decode(raf.fd, ::checkpoint) { mono, rate ->
          checkActive()
          accumulator.add(mono, rate)
          if (mono.isNotEmpty()) {
            val now = nanoTime()
            if (lastOutput != null) lastOutput = now
            if (progress != null && onDraft != null) progress.update(accumulator, now)?.let(onDraft)
          }
        }
        // Entro la tolleranza usiamo la durata del PCM, incluso l'eventuale padding AAC.
        // Altrimenti allineiamo le barre allo slider della parte senza memorizzarle.
        cacheable = durationMs <= 0L || abs(accumulator.decodedDurationMs - durationMs) <= durationMs * 0.05 + 200
        accumulator.bars(bars, timelineMs = if (cacheable) 0L else durationMs)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Un codec temporaneamente indisponibile non deve lasciare una forma piatta in cache.
        checkActive()
        // Il ritaglio progressivo conferma solo ampiezze PCM. Le dimensioni dei pacchetti
        // possono essere costanti anche con un'ora di parlato a volume variabile.
        if (onDraft != null) return emptyList()
        return try {
          extractMp4Energy(raf, durationMs, bars, checkActive)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          List(bars) { 0.35f }
        }
      }
    }
    checkActive()
    if (cacheable) onPeaks(peaks)
    return peaks
  }

  private fun extractWavePeaks(raf: RandomAccessFile, bars: Int): List<Float> {
    if (raf.length() <= 44L) return List(bars) { 0.25f }
    // Trova chunk `fmt ` e `data` rapidamente
    raf.seek(12L)
    var bits = 16
    var channels = 1
    var dataStart = 44L
    var dataBytes = (raf.length() - 44L).coerceAtLeast(0L)
    var chunks = 0
    while (raf.filePointer + 8L <= raf.length() && ++chunks <= 128) {
      val idBytes = ByteArray(4).also { raf.readFully(it) }
      val type = String(idBytes, Charsets.US_ASCII)
      val len = Integer.reverseBytes(raf.readInt()).toUInt().toLong()
      val bodyStart = raf.filePointer
      if (type == "fmt " && len >= 16L && bodyStart + 16L <= raf.length()) {
        raf.readShort() // format tag
        channels = java.lang.Short.reverseBytes(raf.readShort()).toInt().coerceIn(1, 2)
        raf.readInt() // sampleRate
        raf.readInt() // byteRate
        raf.readShort() // blockAlign
        bits = java.lang.Short.reverseBytes(raf.readShort()).toInt()
      } else if (type == "data" && len > 0L) {
        dataStart = bodyStart
        dataBytes = minOf(len, raf.length() - bodyStart)
        break
      }
      val next = bodyStart + len + (len and 1L)
      if (next > raf.length() || next <= bodyStart) break
      raf.seek(next)
    }
    val bytesPerSample = (bits / 8).coerceIn(1, 4)
    val frameSize = (channels * bytesPerSample).coerceAtLeast(1)
    val totalFrames = dataBytes / frameSize
    if (totalFrames <= 0L) return List(bars) { 0.25f }

    val peaks = FloatArray(bars)
    val framesPerBar = maxOf(1L, totalFrames / bars)
    val sampleSteps = 24
    val sampleBuf = ByteArray(bytesPerSample)
    var maxPeak = MIN_NORMALIZATION_PEAK
    for (b in 0 until bars) {
      val barStartFrame = b * framesPerBar
      val barEndFrame = minOf(totalFrames, barStartFrame + framesPerBar)
      val step = maxOf(1L, (barEndFrame - barStartFrame) / sampleSteps)
      var peak = 0f
      var f = barStartFrame
      while (f < barEndFrame) {
        val pos = dataStart + f * frameSize
        if (pos + bytesPerSample <= raf.length()) {
          raf.seek(pos)
          raf.readFully(sampleBuf)
          val norm = when (bytesPerSample) {
            1 -> abs((sampleBuf[0].toInt() and 0xFF) - 128) / 128f
            2 -> {
              val s = (sampleBuf[0].toInt() and 0xFF) or (sampleBuf[1].toInt() shl 8)
              abs(s.toShort().toInt()) / 32768f
            }
            else -> {
              val s = (sampleBuf[bytesPerSample - 2].toInt() and 0xFF) or
                (sampleBuf[bytesPerSample - 1].toInt() shl 8)
              abs(s.toShort().toInt()) / 32768f
            }
          }
          if (norm > peak) peak = norm
        }
        f += step
      }
      peaks[b] = peak
      if (peak > maxPeak) maxPeak = peak
    }
    return peaks.map { (it / maxPeak).coerceIn(0.08f, 1f) }
  }

  private fun extractMp4Energy(raf: RandomAccessFile, durationMs: Long, bars: Int, checkActive: () -> Unit): List<Float> {
    val extractor = MediaExtractor()
    return try {
      raf.seek(0L)
      extractor.setDataSource(raf.fd)
      val track = (0 until extractor.trackCount).firstOrNull {
        extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
      } ?: return List(bars) { 0.35f }
      val format = extractor.getTrackFormat(track)
      val totalUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
        format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
      } else {
        (durationMs.coerceAtLeast(1L) * 1000L)
      }
      extractor.selectTrack(track)
      // MediaExtractor.getSampleSize esiste solo dall'API 28: prima la misura del pacchetto
      // la da' readSampleData, che lo copia in un buffer grande quanto il pacchetto piu' grande.
      var packetBuffer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        null
      } else {
        val maxInput = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
          format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else {
          0
        }
        ByteBuffer.allocate(maxInput.coerceIn(MIN_PACKET_BUFFER, MAX_PACKET_BUFFER))
      }
      val sums = FloatArray(bars)
      val counts = IntArray(bars)
      var packets = 0
      while (extractor.sampleTrackIndex >= 0 && ++packets <= 200_000) {
        checkActive()
        val timeUs = extractor.sampleTime.coerceAtLeast(0L)
        val size = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          extractor.sampleSize
        } else {
          // Un pacchetto più grande del buffer (metadato assente o sottostimato) fa lanciare
          // IllegalArgumentException senza avanzare: si raddoppia e si rilegge lo stesso pacchetto.
          var read = 0
          while (true) {
            val buffer = checkNotNull(packetBuffer)
            buffer.clear()
            read = try {
              extractor.readSampleData(buffer, 0)
            } catch (tooSmall: IllegalArgumentException) {
              if (buffer.capacity() >= MAX_PACKET_BUFFER) throw tooSmall
              packetBuffer = ByteBuffer.allocate((buffer.capacity() * 2).coerceAtMost(MAX_PACKET_BUFFER))
              continue
            }
            break
          }
          read.toLong()
        }
        // -1 vuol dire nessun campione (file troncato): non si conta un pacchetto da zero byte.
        if (size < 0L) break
        val bucket = ((timeUs * bars) / totalUs).toInt().coerceIn(0, bars - 1)
        sums[bucket] += size.toFloat()
        counts[bucket]++
        if (!extractor.advance()) break
      }
      if (counts.none { it > 0 }) return List(bars) { 0.35f }
      var maxAvg = 0.001f
      val avgs = FloatArray(bars) { i ->
        val v = if (counts[i] > 0) sums[i] / counts[i] else 0f
        if (v > maxAvg) maxAvg = v
        v
      }
      avgs.map { (it / maxAvg).coerceIn(0.10f, 1f) }
    } finally {
      extractor.release()
    }
  }
}
