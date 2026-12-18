package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor

/**
 * A keyboard can reconfirm part of a word beside a new, identical character. Match the old
 * audio to the characters the keyboard kept, using the same boundaries as their formatting.
 * Unanchored corrections in one batch still share a single recording interval.
 */
internal class ImeTiming {
  private class Kept(val start: Int, var end: Int, val next: Int) {
    val offset get() = next - start
  }

  private val kept = mutableListOf<Kept>()
  private var hasText = false
  // Only line breaks in common: keep the existing single time range over the paragraphs.
  fun useParts(size: Int) = kept.isEmpty() || hasText || preserved == size
  private var preserved = 0

  fun keep(text: String, start: Int, end: Int, next: Int) {
    if (start >= end) return
    preserved += end - start
    if (!hasText) hasText = (start until end).any { text[it] != '\n' }
    val last = kept.lastOrNull()
    if (last != null && start == last.end && next == start + last.offset) last.end = end
    else kept += Kept(start, end, next)
  }

  fun remap(
    original: List<TextAnchor>, start: Int, end: Int, nextEnd: Int, recordedAt: AudioAnchor?,
  ): List<TextAnchor> {
    val result = mutableListOf<TextAnchor>()
    for (anchor in original) {
      val first = result.size
      fun add(left: Int, right: Int, delta: Int) {
        if (right <= left) return
        val from = left + delta
        val to = right + delta
        if (result.size > first && result.last().end == from) {
          result[result.lastIndex] = result.last().copy(end = to)
        } else result += anchor.copy(start = from, end = to)
      }
      add(anchor.start, minOf(anchor.end, start), 0)
      if (anchor.start < end && anchor.end > start) {
        // Imported references can overlap. Visit only the pieces this one could touch.
        var i = kept.binarySearch { if (it.end <= anchor.start) -1 else 1 }.inv()
        while (i < kept.size && kept[i].start < anchor.end) {
          val piece = kept[i++]
          add(maxOf(anchor.start, piece.start), minOf(anchor.end, piece.end), piece.offset)
        }
      }
      add(maxOf(anchor.start, end), anchor.end, nextEnd - end)
    }
    result.sortBy { it.start }
    // Pure deletions can close several gaps but cannot introduce a new voice reference.
    if (recordedAt == null || preserved == nextEnd - start) return result

    var cursor = kept.firstOrNull()?.takeIf { it.start == start && it.next == start }?.end ?: start
    val until = kept.lastOrNull()?.takeIf { it.end == end && it.end + it.offset == nextEnd }?.next ?: nextEnd
    return buildList {
      for (anchor in result) {
        val gapEnd = minOf(until, anchor.start)
        if (gapEnd > cursor) add(TextAnchor(cursor, gapEnd, recordedAt))
        add(anchor)
        cursor = maxOf(cursor, anchor.end)
      }
      if (cursor < until) add(TextAnchor(cursor, until, recordedAt))
    }
  }
}
