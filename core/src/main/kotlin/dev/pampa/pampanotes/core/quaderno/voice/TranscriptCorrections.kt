package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.isValidUtf16
import java.text.BreakIterator
import java.util.Locale

/** Edits a single transcript. Selection and retention of versions belong to the recording. */
object TranscriptCorrections {
  /** [start] is inclusive and [end] exclusive, in UTF-16 units of the original text. */
  fun replace(version: RecordingVersion, start: Int, end: Int, replacement: String): RecordingVersion? {
    val old = version.text
    if (start !in 0..end || end > old.length) return null
    if (replacement.length == end - start && old.regionMatches(start, replacement, 0, replacement.length)) return null
    if (old.length - (end - start) > Int.MAX_VALUE - replacement.length) return null
    if (!replacement.isValidUtf16() || !version.valid() || !old.wholeCharacters(start, end)) return null

    val text = old.replaceRange(start, end, replacement)
    val newEnd = start + replacement.length
    if (!text.wholeCharacters(start, newEnd)) return null

    // A phrase may have word-level times but a single speaker, or no known times at all.
    return version.copy(
      id = newId(),
      text = text,
      anchors = version.anchors.remap(start, end, newEnd, TextAnchor::start, TextAnchor::end) { a, b ->
        copy(start = a, end = b)
      },
      voices = version.voices.remap(start, end, newEnd, VoiceSpan::start, VoiceSpan::end) { a, b ->
        copy(start = a, end = b)
      },
    )
  }

  /** A bare label is usable only if it identifies one part unambiguously. */
  fun renameSpeaker(version: RecordingVersion, from: String, to: String): RecordingVersion? {
    val part = version.voices.firstOrNull { it.label == from }?.partId ?: return null
    if (version.voices.any { it.label == from && it.partId != part }) return null
    return renameSpeaker(version, part, from, to)
  }

  fun renameSpeaker(version: RecordingVersion, partId: String, from: String, to: String): RecordingVersion? {
    if (from == to || !from.validLabel() || !to.validLabel()) return null
    val name = to.trim()
    val target = partId
    fun VoiceSpan.matches() = this.partId == target && label == from
    if (name == from || version.voices.none { it.matches() } || !version.valid()) return null
    return version.copy(
      id = newId(),
      anchors = version.anchors.toList(),
      voices = version.voices.map { if (it.matches()) it.copy(label = name) else it },
    )
  }

  private inline fun <T> List<T>.remap(
    start: Int,
    end: Int,
    newEnd: Int,
    left: (T) -> Int,
    right: (T) -> Int,
    resized: T.(Int, Int) -> T,
  ): List<T> {
    // At an insertion point only strict interiors intersect. Even a partial second
    // intersection rules out extending an enclosing span over the new words.
    val delta = newEnd - end
    val deletion = newEnd == start
    val unique = !deletion && singleOrNull { left(it) < end && right(it) > start } != null
    return buildList(this.size) {
      val tails = mutableListOf<T>()
      for (span in this@remap) {
        val a = left(span)
        val b = right(span)
        when {
          b <= start -> add(span)
          a >= end -> {
            if (tails.isNotEmpty()) {
              addAll(tails)
              tails.clear()
            }
            add(if (delta == 0) span else span.resized(a + delta, b + delta))
          }
          a <= start && b >= end && (unique || deletion) -> {
            if (a < b + delta) add(span.resized(a, b + delta))
          }
          else -> {
            if (a < start) add(span.resized(a, start))
            // Emit all left fragments first to preserve start order for overlapping runs.
            if (b > end) tails.add(span.resized(newEnd, b + delta))
          }
        }
      }
      addAll(tails)
    }
  }

  private fun String.validLabel() = length in 1..256 && isNotBlank() && isValidUtf16()

  private fun RecordingVersion.valid(): Boolean {
    fun range(a: Int, b: Int) = a >= 0 && a < b && b <= text.length &&
      !text[a].isLowSurrogate() && (b == text.length || !text[b].isLowSurrogate())
    return NotebookDocument.validId(id) && text.isValidUtf16() && model.isValidUtf16() &&
      anchors.all { range(it.start, it.end) && NotebookDocument.validId(it.audio.partId) &&
        it.audio.startMs >= 0 && it.audio.endMs >= it.audio.startMs } &&
      voices.all { range(it.start, it.end) && NotebookDocument.validId(it.partId) && it.label.validLabel() }
  }

  private fun String.wholeCharacters(start: Int, end: Int): Boolean {
    val breaks by lazy(LazyThreadSafetyMode.NONE) {
      BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(this@wholeCharacters) }
    }
    fun boundary(at: Int): Boolean {
      if (at == 0 || at == length) return true
      // Avoid indexing an entire long transcript when both neighbours are ASCII.
      if (this[at - 1].code < 128 && this[at].code < 128) return this[at - 1] != '\r' || this[at] != '\n'
      if (this[at].isLowSurrogate() || !breaks.isBoundary(at)) return false
      // Older character iterators can split joined emoji, modifiers, tags and flag pairs.
      val next = codePointAt(at)
      if (codePointBefore(at) == 0x200D || next == 0x200D) return false
      if (next in 0x1F3FB..0x1F3FF || next in 0xE0020..0xE007F) return false
      if (next in 0x1F1E6..0x1F1FF) {
        var i = at
        while (i > 0 && codePointBefore(i) in 0x1F1E6..0x1F1FF) i -= 2
        if ((at - i) % 4 != 0) return false
      }
      return true
    }
    return boundary(start) && (start == end || boundary(end))
  }
}
