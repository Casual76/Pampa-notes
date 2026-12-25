package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.VoiceSpan
import dev.pampa.pampanotes.core.transcription.VoiceNames
import dev.pampa.pampanotes.core.transcription.WordTimings

internal fun legacyAnchors(
  text: String,
  observations: List<SegmentEntity>,
  parts: Map<String, RecordingPart>,
  names: Map<String, String>,
  voices: MutableList<VoiceSpan>,
  warnings: MutableSet<LegacyWarning>,
  checkpoint: () -> Unit,
): List<TextAnchor> {
  if (observations.isEmpty()) return emptyList()
  val order = parts.keys.withIndex().associate { it.value to it.index }
  val segments = observations.sortedWith(compareBy({ order.getValue(it.partId) }, { it.indexInPart }))
  val phrases = segments.map { it.text.trim() }
  val ranges = joinedOffsets(text, phrases, checkpoint) ?: uniqueOffsets(text, phrases, checkpoint)
  if (ranges == null) {
    warnings.add(LegacyWarning.TIMINGS_PRIVATE_ONLY)
    return emptyList()
  }
  return buildList {
    for ((index, segment) in segments.withIndex()) {
      checkpoint()
      val start = ranges[index]
      if (start < 0) {
        warnings.add(LegacyWarning.TIMINGS_PRIVATE_ONLY)
        continue
      }
      val part = parts.getValue(segment.partId)
      val phrase = phrases[index]
      segment.speaker?.takeIf { it.isNotBlank() }?.let { speaker ->
        val label = names[VoiceNames.key(segment.partId, speaker)] ?: speaker
        if (label.length <= 256) voices.add(VoiceSpan(start, start + phrase.length, part.id, label))
        else warnings.add(LegacyWarning.TIMINGS_PRIVATE_ONLY)
      }
      val valid = segment.partStartMs in 0 until segment.partEndMs && segment.partEndMs <= part.durationMs
      if (!valid) warnings.add(LegacyWarning.TIMINGS_PRIVATE_ONLY)
      if (!segment.wordsJson.isNullOrBlank()) {
        val words = if (segment.wordsEstimated) null else wordAnchors(segment, phrase, start, part, checkpoint)
        if (words != null) {
          addAll(words)
          continue
        }
        warnings.add(LegacyWarning.TIMINGS_PRIVATE_ONLY)
      }
      if (valid) add(TextAnchor(start, start + phrase.length, AudioAnchor(part.id, segment.partStartMs, segment.partEndMs)))
    }
  }
}

/** A text nobody has touched is its phrases, one after the other: then each one is where it is, also when it was said twice. */
private fun joinedOffsets(text: String, phrases: List<String>, checkpoint: () -> Unit): IntArray? {
  val starts = IntArray(phrases.size)
  var cursor = 0
  for ((index, phrase) in phrases.withIndex()) {
    checkpoint()
    while (cursor < text.length && text[cursor].isWhitespace()) cursor++
    if (phrase.isEmpty() || !text.startsWith(phrase, cursor)) return null
    starts[index] = cursor
    cursor += phrase.length
    if (cursor < text.length && !text[cursor].isWhitespace()) return null
  }
  // Something comes after them: then it is not only them, and one of them could be somewhere else.
  return starts.takeIf { (cursor until text.length).all { text[it].isWhitespace() } }
}

private fun uniqueOffsets(text: String, phrases: List<String>, checkpoint: () -> Unit): IntArray? {
  fun bounded(position: Int, length: Int): Boolean =
    (position == 0 || text[position - 1].isWhitespace()) &&
      (position + length == text.length || text[position + length].isWhitespace())

  val starts = IntArray(phrases.size)
  var cursor = 0
  for ((index, phrase) in phrases.withIndex()) {
    checkpoint()
    if (phrase.isEmpty()) return null
    var match = text.indexOf(phrase, cursor)
    while (match >= 0 && !bounded(match, phrase.length)) {
      checkpoint()
      match = text.indexOf(phrase, match + 1)
    }
    if (match < 0) return null
    starts[index] = match
    cursor = match + phrase.length
  }
  cursor = text.length
  for (index in phrases.indices.reversed()) {
    checkpoint()
    val phrase = phrases[index]
    var match = text.lastIndexOf(phrase, cursor - phrase.length)
    while (match >= 0 && !bounded(match, phrase.length)) {
      checkpoint()
      match = text.lastIndexOf(phrase, match - 1)
    }
    if (match < 0) return null
    if (match != starts[index]) starts[index] = -1
    cursor = match
  }
  return starts
}

private fun wordAnchors(
  segment: SegmentEntity,
  phrase: String,
  start: Int,
  part: RecordingPart,
  checkpoint: () -> Unit,
): List<TextAnchor>? {
  val words = WordTimings.decode(segment.wordsJson, segment.partStartMs)
  val anchors = ArrayList<TextAnchor>(words.size)
  var cursor = 0
  for (word in words) {
    checkpoint()
    while (cursor < phrase.length && phrase[cursor].isWhitespace()) cursor++
    val token = word.text.trim()
    if (word.startMs < 0 || word.startMs >= word.endMs || word.endMs > part.durationMs || !phrase.startsWith(token, cursor)) return null
    val end = cursor + token.length
    if (end < phrase.length && !phrase[end].isWhitespace()) return null
    anchors.add(TextAnchor(start + cursor, start + end, AudioAnchor(part.id, word.startMs, word.endMs)))
    cursor = end
  }
  return anchors.takeIf { cursor == phrase.length }
}
