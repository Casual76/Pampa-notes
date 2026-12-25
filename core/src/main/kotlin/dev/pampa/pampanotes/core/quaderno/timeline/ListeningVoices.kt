package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart

/** Something on the page [page] which leads to a moment of a voice. Without a [text] it was written by hand, in [strokes] strokes. */
data class ListeningPoint(val page: Int, val anchor: AudioAnchor, val text: String?, val strokes: Int = 0)

/**
 * What leads to one part of a recording, in the order in which it is heard. [number]: which part it is, from one. [sameName]: which one
 * it is among the recordings with the same title, or zero when there is only one. [recording] is null when the voice is not in the note.
 */
class ListeningVoice(val recording: Recording?, val part: RecordingPart?, val number: Int, val sameName: Int, val points: List<ListeningPoint>)

/** A word has many strokes, and they are one thing to listen to. Who writes without ever stopping still has a point every now and then. */
private const val PAUSE = 3_000L
private const val LONGEST = 20_000L

fun NotebookDocument.listeningVoices(): List<ListeningVoice> {
  val found = LinkedHashMap<String, ArrayList<ListeningPoint>>()
  fun of(part: String) = found.getOrPut(part) { ArrayList() }
  for ((index, page) in pages.withIndex()) {
    for ((part, links) in page.strokes.mapNotNull { it.audio }.groupBy { it.partId }) {
      var last: ListeningPoint? = null
      for (link in links.sortedBy { it.startMs }) {
        val before = last
        last = if (before != null && link.startMs - before.anchor.endMs <= PAUSE && link.startMs - before.anchor.startMs <= LONGEST) {
          before.copy(anchor = before.anchor.copy(endMs = maxOf(before.anchor.endMs, link.endMs)), strokes = before.strokes + 1)
        } else {
          before?.let { of(part) += it }
          ListeningPoint(index, link, null, 1)
        }
      }
      last?.let { of(part) += it }
    }
    for (range in page.text.anchors) {
      of(range.audio.partId) += ListeningPoint(index, range.audio, page.text.value.substring(range.start, minOf(range.start + 72, range.end)).trimEnd { it.isHighSurrogate() })
    }
  }
  fun points(part: String?) = found.remove(part).orEmpty().sortedWith(compareBy({ it.anchor.startMs }, { it.page }))
  val names = recordings.groupBy { it.title.trim() }
  return buildList {
    for (recording in recordings) for ((n, part) in recording.parts.withIndex()) {
      val points = points(part.id).ifEmpty { continue }
      val namesakes = names.getValue(recording.title.trim())
      add(ListeningVoice(recording, part, n + 1, if (namesakes.size > 1) namesakes.indexOf(recording) + 1 else 0, points))
    }
    // Their voice is not here: it is said, and nothing is played.
    val lost = found.keys.toList().flatMap { points(it) }
    if (lost.isNotEmpty()) add(ListeningVoice(null, null, 0, 0, lost))
  }
}
