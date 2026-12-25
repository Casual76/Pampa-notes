package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.VoiceSpan
import dev.pampa.pampanotes.core.quaderno.model.newId
import dev.pampa.pampanotes.core.transcription.RawSegment
import dev.pampa.pampanotes.core.transcription.RawWord

/** What has been heard in one part of a recording, in the time of its file. */
class HeardPart(val part: RecordingPart, val segments: List<RawSegment>)

/**
 * The words which have been heard, as a version of the recording: a new paragraph after a pause, with another voice and in another part,
 * and every word tied to its moment when whoever has heard it knows it. What was cut away from a part is not there. Null without any word.
 * [voiceName] is how the first voice is called, and the second: a voice alone has no name.
 */
fun heardVersion(heard: List<HeardPart>, model: String, voiceName: (Int) -> String, id: String = newId()): RecordingVersion? {
  val numbers = voiceNumbers(heard)
  val text = StringBuilder()
  val anchors = ArrayList<TextAnchor>()
  val voices = ArrayList<VoiceSpan>()
  var part: RecordingPart? = null
  var ended = 0L
  var voice: Int? = null
  var sentences = 0
  for (one in heard) for (segment in one.segments) {
    val said = one.part.keep(segment) ?: continue
    val number = segment.speaker?.let { numbers[one.part.id to it] }
    if (text.isNotEmpty()) {
      val apart = part != one.part || said.startMs - ended >= PAUSE_MS || number != voice || sentences >= LONG && text.last() in SENTENCE_ENDS
      text.append(if (apart) "\n\n" else " ")
      if (apart) sentences = 0
    }
    val start = text.length
    text.append(said.text)
    sentences++
    val last = voices.lastOrNull()
    if (number != null) {
      if (last != null && number == voice && last.partId == one.part.id) voices[voices.lastIndex] = last.copy(end = text.length)
      else voices += VoiceSpan(start, text.length, one.part.id, voiceName(number))
    }
    val words = wordAnchors(said, start, one.part)
    if (words != null) anchors += words
    else if (said.startMs < said.endMs) anchors += TextAnchor(start, text.length, AudioAnchor(one.part.id, said.startMs, said.endMs))
    part = one.part
    ended = said.endMs
    voice = number
  }
  return if (text.isEmpty()) null else RecordingVersion(id, text.toString(), model, anchors, voices)
}

/** Its text in one line, in the time of the file, without what was cut away. */
private fun RecordingPart.keep(segment: RawSegment): RawSegment? {
  fun time(at: Long) = at.coerceIn(effectiveStartMs, effectiveEndMs)
  val inside = effectiveStartMs..effectiveEndMs
  val crossing = isTrimmed && (segment.startMs < effectiveStartMs || segment.endMs > effectiveEndMs)
  val words = if (crossing) segment.words.filter { (it.startMs + it.endMs) / 2 in inside } else segment.words
  if (crossing && words.isEmpty() && (segment.words.isNotEmpty() || (segment.startMs + segment.endMs) / 2 !in inside)) return null
  val text = (if (crossing && words.isNotEmpty()) words.joinToString(" ") { it.text } else segment.text).replace(BLANKS, " ").trim()
  if (text.isEmpty()) return null
  return segment.copy(startMs = time(segment.startMs), endMs = time(segment.endMs), text = text,
    words = words.map { RawWord(time(it.startMs), time(it.endMs), it.text.replace(BLANKS, " ").trim()) })
}

/** A place in the text for every word, or null when the words are not the ones of the text: then the whole sentence has one. */
private fun wordAnchors(said: RawSegment, start: Int, part: RecordingPart): List<TextAnchor>? {
  if (said.words.isEmpty()) return null
  val anchors = ArrayList<TextAnchor>(said.words.size)
  var at = 0
  for (word in said.words) {
    if (word.text.isEmpty()) continue
    while (at < said.text.length && said.text[at] == ' ') at++
    if (!said.text.startsWith(word.text, at)) return null
    val end = at + word.text.length
    if (end < said.text.length && said.text[end] != ' ') return null
    if (word.startMs < word.endMs) anchors += TextAnchor(start + at, start + end, AudioAnchor(part.id, word.startMs, word.endMs))
    at = end
  }
  return anchors.takeIf { at == said.text.length && it.isNotEmpty() }
}

/** Every part has been listened to by itself, and the first voice of one is not the first of another. With one voice only, nobody is named. */
private fun voiceNumbers(heard: List<HeardPart>): Map<Pair<String, String>, Int> {
  val found = LinkedHashSet<Pair<String, String>>()
  for (one in heard) for (segment in one.segments) segment.speaker?.takeIf { it.isNotBlank() }?.let { found += one.part.id to it }
  if (found.groupingBy { it.first }.eachCount().values.none { it > 1 }) return emptyMap()
  return found.withIndex().associate { (at, key) -> key to at + 1 }
}

private const val PAUSE_MS = 2_000L
private const val LONG = 8
private const val SENTENCE_ENDS = ".!?…"
private val BLANKS = Regex("[\\s\\p{Cntrl}]+")
