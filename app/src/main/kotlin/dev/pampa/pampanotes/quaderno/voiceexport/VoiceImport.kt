package dev.pampa.pampanotes.quaderno.voiceexport

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import java.io.File
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest

internal data class PreparedVoice(val document: NotebookDocument, val files: Map<String, File>)

internal object VoiceImport {
  fun recognizes(source: File): Boolean = RandomAccessFile(source, "r").use { input ->
    if (input.length() < 12L) return false
    val size = input.readInt().toUInt().toLong()
    val type = input.fourCC()
    if (size == 0x52494646L) return input.fourCC() == "WAVE"
    if (type != "ftyp") return false
    val end = when (size) {
      0L -> input.length()
      1L -> if (input.length() >= 16) input.readLong() else return false
      else -> size
    }
    input.hasAudioBrand(input.filePointer, end)
  }

  /** Verify once per distinct attachment. A note may reference it at more than one declared duration. */
  fun acceptableTimes(asset: Asset, file: File, scratch: File, checkCancelled: () -> Unit): LongRange? {
    try {
      return RandomAccessFile(file, "r").use { input ->
        if (input.fourCC() == "RIFF") {
          val wave = inspectWave(input, checkCancelled = checkCancelled)
          if (asset.mime != "audio/wav" || !wave.isClean(input)) return null
          wave.durationMs..wave.maxDurationMs
        } else {
          if (asset.mime != "audio/mp4") return null
          val timeline = inspectM4a(input, forImport = true, checkCancelled = checkCancelled)
          val temp = File.createTempFile("confirm-", ".m4a", scratch)
          try {
            projectAac(input, temp, timeline, 0, forImport = true, checkCancelled = checkCancelled)
          } finally {
            temp.delete()
          }
          val tolerance = 2L * timeline.durationUs / timeline.samples / 1000 + 1
          val duration = timeline.durationUs / 1000
          maxOf(1L, duration - tolerance)..(duration + tolerance)
        }
      }
    } catch (cancelled: java.util.concurrent.CancellationException) {
      throw cancelled
    } catch (_: IllegalArgumentException) {
      return null
    } catch (_: java.io.EOFException) {
      return null
    }
  }

  /** The caller keeps both the staged source and scratch alive until publication. */
  fun prepare(
    source: File,
    scratch: File,
    title: String,
    folderId: String,
    checkCancelled: () -> Unit = {},
  ): PreparedVoice {
    checkCancelled()
    require(source.isFile && source.length() in 12..NotebookDocument.MAX_ASSET) { "Invalid audio size" }
    val note = NotebookDocument(info = NoteInfo(title = title, folderId = folderId))
    note.validate()
    val digest = MessageDigest.getInstance("SHA-256")
    var created: File? = null
    fun target() = File.createTempFile("voice-", ".audio", scratch).also { created = it }
    fun hash(file: File) {
      require(file.length() in 1..NotebookDocument.MAX_ASSET)
      file.forEachBlock(65536) { buffer, count ->
        checkCancelled()
        digest.update(buffer, 0, count)
      }
    }

    try {
      val (mime, durationMs) = RandomAccessFile(source, "r").use { input ->
        if (input.fourCC() == "RIFF") {
          val wave = inspectWave(input, checkCancelled = checkCancelled)
          if (wave.isClean(input)) {
            hash(source)
          } else {
            DigestOutputStream(target().outputStream(), digest).use { wave.write(input, it, checkCancelled) }
          }
          "audio/wav" to wave.durationMs
        } else {
          val timeline = inspectM4a(input, forImport = true, checkCancelled = checkCancelled)
          val file = target()
          val written = projectAac(input, file, timeline, 0, forImport = true, checkCancelled = checkCancelled)
          // MediaMuxer rewrites offsets and lengths when finalizing the container.
          hash(file)
          "audio/mp4" to written.durationUs / 1000
        }
      }
      checkCancelled()
      val file = created ?: source
      val asset = Asset(digest.digest().toHexString(), file.length(), mime)
      val part = RecordingPart(asset = asset, durationMs = durationMs)
      val recording = Recording(title = title, parts = listOf(part))
      val document = note.copy(recordings = listOf(recording))
      document.validate()
      return PreparedVoice(document, mapOf(asset.sha256 to file))
    } catch (failure: Throwable) {
      created?.delete()
      if (failure is IllegalArgumentException) {
        throw IllegalArgumentException("Invalid or unsupported audio import", failure)
      }
      throw failure
    }
  }
}
