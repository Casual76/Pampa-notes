package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.playback.SilenceSkipper
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.transcription.Chapters

/**
 * The long silences of each part, in the time of its file. They are known from its words: where nobody has said anything in any version of
 * the transcript, because one which was corrected has lost some of its times. A part without words is not silent, it is unknown.
 */
fun Recording.silences(): Map<String, List<SilenceSkipper.Gap>> {
  val speech = HashMap<String, MutableList<SilenceSkipper.Gap>>()
  for (version in versions) for (anchor in version.anchors) with(anchor.audio) {
    speech.getOrPut(partId, ::ArrayList) += SilenceSkipper.Gap(startMs, maxOf(startMs + 1, endMs))
  }
  return parts.filter { it.effectiveDurationMs > 0 }.associate { part ->
    part.id to speech[part.id]?.let { SilenceSkipper.gaps(it, listOf(SilenceSkipper.Gap(part.effectiveStartMs, part.effectiveEndMs))) }.orEmpty()
  }
}

/** A stretch of a long recording in which somebody speaks, between two long silences. [quote] is how it begins, as it was said. */
class SpokenChapter(val at: AudioAnchor, val speechMs: Long, val quote: String)

/** Empty for a recording which is one stretch, or two: an index of two lines is only noise. And for one of which a part is unknown. */
fun Recording.chapters(): List<SpokenChapter> {
  val version = versions.firstOrNull { it.id == currentVersion } ?: return emptyList()
  val known = version.anchors.mapTo(hashSetOf()) { it.audio.partId }
  if (parts.any { it.effectiveDurationMs > 0 && it.id !in known }) return emptyList()
  val said = version.sentences(this)
  return Chapters.index(said, parts.sumOf { it.effectiveDurationMs }).map { chapter ->
    val first = said[chapter.firstSegment]
    SpokenChapter(AudioAnchor(first.partId, first.partStartMs, first.partEndMs), chapter.speechMs, chapter.quote)
  }
}

/** The words of a version put together where one follows the other, in the time of the whole recording as it is heard. */
private fun RecordingVersion.sentences(recording: Recording): List<SegmentEntity> {
  val begins = HashMap<String, Long>()
  var before = 0L
  for (part in recording.parts) { begins[part.id] = before - part.effectiveStartMs; before += part.effectiveDurationMs }
  val order = recording.parts.withIndex().associate { it.value.id to it.index }
  val parts = recording.parts.associateBy { it.id }
  // A word inside of a sentence of the same part which has its own time says nothing more: the sentence is already there.
  val said = HashMap<String, Int>()
  val timed = anchors.sortedWith(outermostFirst).mapNotNull { anchor ->
    val part = parts[anchor.audio.partId] ?: return@mapNotNull null
    // A sentence can begin before a cut, and end after it.
    val from = maxOf(anchor.audio.startMs, part.effectiveStartMs)
    val to = minOf(anchor.audio.endMs, part.effectiveEndMs)
    if (from >= to || anchor.start !in 0 until anchor.end || anchor.end > text.length) null else anchor.copy(audio = anchor.audio.copy(startMs = from, endMs = to))
  }.filter { anchor -> (anchor.end > (said[anchor.audio.partId] ?: 0)).also { if (it) said[anchor.audio.partId] = anchor.end } }.sortedWith(compareBy({ order.getValue(it.audio.partId) }, { it.audio.startMs }))
  val found = ArrayList<SegmentEntity>()
  var from = 0
  for (i in 1..timed.size) {
    val last = timed[i - 1]
    val next = timed.getOrNull(i)
    val goesOn = next != null && next.audio.partId == last.audio.partId && next.audio.startMs - last.audio.endMs < PAUSE_MS && next.start >= last.end && i - from < WORDS
    if (goesOn) continue
    val group = timed.subList(from, i)
    val part = group[0].audio.partId
    val shift = begins.getValue(part)
    val start = group[0].audio.startMs
    val end = group.maxOf { it.audio.endMs }
    found += SegmentEntity(transcriptId = id, partId = part, indexInPart = found.size, partStartMs = start, partEndMs = end,
      sessionStartMs = start + shift, sessionEndMs = end + shift, text = text.substring(group[0].start, group.maxOf { it.end }))
    from = i
  }
  return found
}

/** When each word was said. Whoever asks for many words of the same transcript keeps it. */
class SpokenMoments(version: RecordingVersion) {
  private val anchors = version.anchors.sortedWith(outermostFirst)
  /** Among the words up to each one, which goes furthest: where not even that one goes there is no need to look. */
  private val furthest = IntArray(anchors.size).also { all -> for (i in 1 until anchors.size) all[i] = if (anchors[i].end >= anchors[all[i - 1]].end) i else all[i - 1] }

  /** The words which were corrected have no time of their own: then it is the one of what comes just before. */
  fun at(offset: Int): AudioAnchor? {
    val found = anchors.binarySearchBy(offset + 1) { it.start }
    var last = (if (found < 0) found.inv() else found) - 1
    while (last >= 0 && anchors[last].start > offset) last--
    if (last < 0) return null
    // A sentence can have a word inside of it which has a time too: the nearest one which holds the place counts.
    var i = last
    while (i >= 0 && anchors[furthest[i]].end > offset) if (offset < anchors[i].end) return anchors[i].audio else i--
    return anchors[furthest[last]].audio
  }
}

private val outermostFirst = compareBy<TextAnchor>({ it.start }, { -it.end })
private const val PAUSE_MS = 2_000L
private const val WORDS = 40
