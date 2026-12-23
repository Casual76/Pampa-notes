package dev.pampa.pampanotes.quaderno.voiceexport

import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

internal object CurrentAudio {
  /** AAC is cut between two packets: what was written can be a little shorter than what was asked. */
  fun lasting(written: File): Long = RandomAccessFile(written, "r").use { input ->
    if (input.fourCC() == "RIFF") inspectWave(input).durationMs else inspectM4a(input).durationUs / 1000
  }

  fun project(part: RecordingPart, source: File, target: File): String {
    require(source.isFile)
    if (target.exists()) require(target.isFile && !Files.isSameFile(source.toPath(), target.toPath()))
    try {
      return RandomAccessFile(source, "r").use { input ->
        require(input.length() == part.asset.bytes && part.durationMs >= 0)
        require(part.asset.mime.startsWith("audio/"))
        if (input.fourCC() == "RIFF") {
          projectWave(input, target, part.durationMs, part.effectiveStartMs, part.trimEndMs)
          "audio/wav"
        } else {
          val timeline = inspectM4a(input)
          if (part.isTrimmed) {
            projectAacTrimmed(input, target, timeline, part.durationMs, part.effectiveStartMs, part.effectiveEndMs)
          } else {
            projectAac(input, target, timeline, part.durationMs)
          }
          "audio/mp4"
        }
      }
    } catch (failure: Throwable) {
      target.delete()
      throw failure
    }
  }
}

internal fun RandomAccessFile.fourCC() = String(ByteArray(4).also { readFully(it) }, Charsets.US_ASCII)
