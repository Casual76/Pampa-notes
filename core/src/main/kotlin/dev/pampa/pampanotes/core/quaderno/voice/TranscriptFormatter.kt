package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import java.util.Locale

/** Lotto F · Formati portabili per esportazione/condivisione della trascrizione corrente. */
enum class TranscriptExportFormat(val ext: String, val mime: String) {
  PLAIN_TEXT("txt", "text/plain"),
  MARKDOWN("md", "text/markdown"),
}

/**
 * Lotto F (Q7) · Formatta in testo semplice (`.txt`) o Markdown (`.md`) la trascrizione corrente di una registrazione,
 * includendo titolo, modello, etichette parlanti (`VoiceSpan`) e marcatori temporali coerenti con i ritagli attivi.
 */
object TranscriptFormatter {
  fun format(
    recording: Recording,
    version: RecordingVersion,
    format: TranscriptExportFormat,
    fallbackTitle: String = "Registrazione",
  ): String {
    val sb = StringBuilder()
    val title = recording.title.trim().ifEmpty { fallbackTitle }
    val model = version.model.trim()
    when (format) {
      TranscriptExportFormat.MARKDOWN -> {
        sb.append("# ").append(escapeMarkdownHeading(title)).append('\n')
        if (model.isNotEmpty()) sb.append('_').append(model).append("_\n")
        sb.append('\n')
      }
      TranscriptExportFormat.PLAIN_TEXT -> {
        sb.append(title)
        if (model.isNotEmpty()) sb.append(" (").append(model).append(')')
        sb.append("\n\n")
      }
    }

    val text = version.text
    if (text.isBlank()) return sb.toString().trimEnd() + "\n"

    // Offset cumulativo in millisecondi per ogni parte (rispettando eventuali ritagli non distruttivi).
    val partOffsets = HashMap<String, Triple<Long, Long, Long>>() // partId -> (cumulativeOffsetMs, trimStartMs, effectiveDurationMs)
    var cumulative = 0L
    for (part in recording.parts) {
      partOffsets[part.id] = Triple(cumulative, part.effectiveStartMs, part.effectiveDurationMs)
      cumulative += part.effectiveDurationMs
    }

    // The passages are asked for from the first to the last: what ended before one of them is never looked at again. A
    // lesson of four hours has forty thousand words and two thousand turns, and going back to the first word at each of
    // them stopped the app for seconds.
    val written = version.anchors
    val anchors = if ((1 until written.size).all { written[it - 1].start <= written[it].start }) written else written.sortedBy { it.start }
    var past = 0
    fun earliestTimestampMs(start: Int, end: Int): Long? {
      while (past < anchors.size && anchors[past].end <= start) past++
      var best: Long? = null
      var next = past
      while (next < anchors.size && anchors[next].start < end) {
        val anchor = anchors[next++]
        if (anchor.end <= start) continue
        val offset = partOffsets[anchor.audio.partId]
        val ms = if (offset != null) {
          offset.first + (anchor.audio.startMs - offset.second).coerceIn(0L, offset.third)
        } else {
          anchor.audio.startMs.coerceAtLeast(0L)
        }
        if (best == null || ms < best) best = ms
      }
      return best
    }

    val sortedVoices = version.voices
      .filter { it.start < it.end && it.start in 0..text.length && it.end in 0..text.length }
      .sortedWith(compareBy({ it.start }, { it.end }))

    if (sortedVoices.isNotEmpty()) {
      var cursor = 0
      for (span in sortedVoices) {
        if (span.start > cursor) {
          val gap = text.substring(cursor, span.start).trim()
          if (gap.isNotEmpty()) {
            sb.append(gap).append("\n\n")
          }
        }
        val segmentStart = maxOf(cursor, span.start)
        if (segmentStart >= span.end) continue
        val chunk = text.substring(segmentStart, span.end).trim()
        cursor = span.end
        if (chunk.isEmpty()) continue
        val ts = earliestTimestampMs(segmentStart, span.end)?.let(::formatTimestamp)
        val speaker = span.label.trim()
        when (format) {
          TranscriptExportFormat.MARKDOWN -> {
            sb.append("**").append(speaker).append("**")
            if (ts != null) sb.append(" `[").append(ts).append("]`")
            sb.append(": ").append(chunk).append("\n\n")
          }
          TranscriptExportFormat.PLAIN_TEXT -> {
            if (ts != null) sb.append('[').append(ts).append("] ")
            sb.append(speaker).append(": ").append(chunk).append("\n\n")
          }
        }
      }
      if (cursor < text.length) {
        val tail = text.substring(cursor).trim()
        if (tail.isNotEmpty()) sb.append(tail).append("\n\n")
      }
    } else if (version.anchors.isNotEmpty()) {
      // Nessun parlante ma ancore presenti: emette timestamp per paragrafo.
      var offset = 0
      val lines = text.split('\n')
      for (line in lines) {
        val end = offset + line.length
        val trimmed = line.trim()
        if (trimmed.isNotEmpty()) {
          val ts = earliestTimestampMs(offset, end)?.let(::formatTimestamp)
          when (format) {
            TranscriptExportFormat.MARKDOWN -> {
              if (ts != null) sb.append("`[").append(ts).append("]` ")
              sb.append(trimmed).append("\n\n")
            }
            TranscriptExportFormat.PLAIN_TEXT -> {
              if (ts != null) sb.append('[').append(ts).append("] ")
              sb.append(trimmed).append("\n\n")
            }
          }
        }
        offset = end + 1
      }
    } else {
      sb.append(text.trim()).append('\n')
    }

    return sb.toString().trimEnd() + "\n"
  }

  fun formatTimestamp(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L)) / 1_000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
      String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
      String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
  }

  private fun escapeMarkdownHeading(raw: String): String =
    raw.replace('\r', ' ').replace('\n', ' ').trim()
}
