package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart

/** Something on the page [page] which leads to a moment of a voice. Without a [text] it was written by hand, in [strokes] strokes. */
data class ListeningPoint(val page: Int, val anchor: AudioAnchor, val text: String?, val strokes: Int = 0)

/**
 * What leads to one part of a recording, in the order in which it is heard. [order]: which recording of the note it is, and [number]
 * which part of it, from one. [sameName]: which one it is among the recordings with the same title, or zero when there is only one.
 * [recording] is null when the voice is not in the note.
 */
class ListeningVoice(val recording: Recording?, val part: RecordingPart?, val order: Int, val number: Int, val sameName: Int, val points: List<ListeningPoint>)

/** A word has many strokes, and they are one thing to listen to. Who writes without ever stopping still has a point every now and then. */
private const val PAUSE = 3_000L
private const val LONGEST = 20_000L

fun NotebookDocument.listeningVoices(): List<ListeningVoice> {
  val parts = recordings.flatMap { it.parts }.associateBy { it.id }
  val found = LinkedHashMap<String, ArrayList<ListeningPoint>>()
  for ((index, page) in pages.withIndex()) {
    for ((id, links) in page.strokes.mapNotNull { it.audio }.groupBy { it.partId }) {
      val part = parts[id]
      // What was written while the voice which has been cut away was speaking is heard from the same point: it is one.
      fun heard(ms: Long) = if (part == null) ms else ms.coerceIn(part.effectiveStartMs, part.effectiveEndMs)
      val points = found.getOrPut(id) { ArrayList() }
      val sorted = links.sortedBy { it.startMs }
      var from = 0
      var end = 0L
      for (i in 0..sorted.size) {
        val next = sorted.getOrNull(i)
        if (i > from && (next == null || heard(next.startMs) - heard(end) > PAUSE || heard(next.startMs) - heard(sorted[from].startMs) > LONGEST)) {
          points += ListeningPoint(index, sorted[from].copy(endMs = end), null, i - from)
          from = i
        }
        if (next != null) end = if (i == from) next.endMs else maxOf(end, next.endMs)
      }
    }
    for (range in page.text.anchors) found.getOrPut(range.audio.partId) { ArrayList() } +=
      ListeningPoint(index, range.audio, page.text.value.substring(range.start, minOf(range.start + 72, range.end)).trimEnd { it.isHighSurrogate() })
  }
  val inOrder = compareBy<ListeningPoint>({ it.anchor.startMs }, { it.page })
  val names = recordings.groupingBy { it.title.trim() }.eachCount()
  val seen = HashMap<String, Int>()
  return buildList {
    for ((order, recording) in recordings.withIndex()) {
      val name = recording.title.trim()
      val among = (seen[name] ?: 0) + 1
      seen[name] = among
      for ((n, part) in recording.parts.withIndex()) {
        val points = found.remove(part.id)?.sortedWith(inOrder) ?: continue
        add(ListeningVoice(recording, part, order + 1, n + 1, if (name.isNotEmpty() && names.getValue(name) > 1) among else 0, points))
      }
    }
    // Their voice is not here: it is said, and nothing is played.
    val lost = found.values.flatten().sortedWith(inOrder)
    if (lost.isNotEmpty()) add(ListeningVoice(null, null, 0, 0, 0, lost))
  }
}
