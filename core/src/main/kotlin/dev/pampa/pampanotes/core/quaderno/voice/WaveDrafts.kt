package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class WaveDrafts(private val directory: File) {
  fun target(partId: String): File {
    require(NotebookDocument.validId(partId))
    require(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
    return File(directory, "$partId.wav").also { require(!Files.isSymbolicLink(it.toPath())) }
  }

  fun inspect(partId: String): RecordingPart? {
    val wave = target(partId)
    if (!wave.exists() || wave.length() == 0L) return null
    // Cut off in the middle of its own heading: there is no voice in it, and the note must not wait for one.
    if (wave.length() < 44L && wave.readBytes().let { "RIFF".startsWith(it.decodeToString(0, minOf(it.size, 4))) }) return null
    val duration = RandomAccessFile(wave, "rw").use { file ->
      require(file.length() in 44..(0xffffffffL + 8L))
      val bytes = ByteArray(44).also { file.readFully(it) }
      val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      require(bytes.decodeToString(0, 4) == "RIFF" && bytes.decodeToString(8, 16) == "WAVEfmt " &&
        bytes.decodeToString(36, 40) == "data")
      require(header.getInt(16) == 16 && header.getShort(20).toInt() == 1 && header.getShort(22).toInt() == 1 &&
        header.getInt(24) == SAMPLE_RATE && header.getInt(28) == SAMPLE_RATE * 2 &&
        header.getShort(32).toInt() == 2 && header.getShort(34).toInt() == 16)
      val payload = (file.length() - 44L) and -2L
      if (payload == 0L) return null
      if (payload + 44 != file.length()) file.setLength(payload + 44)
      header.putInt(4, (payload + 36).toInt())
      header.putInt(40, payload.toInt())
      file.seek(4)
      file.write(bytes, 4, 4)
      file.seek(40)
      file.write(bytes, 40, 4)
      file.fd.sync()
      (payload * 500 / SAMPLE_RATE).coerceAtLeast(1)
    }
    val asset = Asset(NotebookArchive.sha256(wave), wave.length(), "audio/wav")
    return RecordingPart(partId, asset, duration)
  }

  companion object {
    const val SAMPLE_RATE = 16_000
  }
}
