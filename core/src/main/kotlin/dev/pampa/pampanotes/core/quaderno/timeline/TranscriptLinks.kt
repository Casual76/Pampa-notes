package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.model.*
import java.text.BreakIterator
import java.util.BitSet
import java.util.Locale
import java.util.TreeMap
import java.util.TreeSet

/** Immutable lookup for one current transcript. All offsets are absolute UTF-16 indices. */
class TranscriptLinks(
  recording: Recording,
  version: RecordingVersion,
  checkCancelled: () -> Unit = {},
) {
  private val order = hashMapOf<String, Int>()
  private val byJump = compareBy<AudioAnchor>({ order.getValue(it.partId) }, { it.startMs })
  private val boundaries = BitSet()
  private val anchors = ArrayList<TextAnchor>()
  private val maxEnd: IntArray
  private val segments: List<IntRange>
  private val byPart: Map<String, PartPlayback>

  val hasTimings: Boolean get() = byPart.isNotEmpty()

  fun hasTimingsFor(partId: String): Boolean = partId in byPart

  init {
    checkCancelled()
    if (recording.currentVersion == version.id &&
      recording.versions.singleOrNull { it.id == version.id } == version) {
      recording.parts.forEachIndexed { index, part ->
        if (!part.needsReview) order[part.id] = index
      }
      for (anchor in version.anchors) {
        checkCancelled()
        val audio = anchor.audio
        val part = recording.parts[order[audio.partId] ?: continue]
        if (audio.startMs < 0 || audio.endMs < audio.startMs || audio.endMs > part.durationMs) continue
        if (anchor.start < 0 || anchor.start >= anchor.end || anchor.end > version.text.length) continue

        if (boundaries.isEmpty) indexCharacters(version.text, checkCancelled)
        val start = boundaries.nextSetBit(anchor.start)
        val end = boundaries.previousSetBit(anchor.end)
        if (start >= end) continue
        anchors.add(if (start == anchor.start && end == anchor.end) anchor else anchor.copy(start = start, end = end))
      }
    }
    anchors.sortBy { it.start }
    maxEnd = IntArray(anchors.size)
    index(0, anchors.size)
    segments = buildSegments(checkCancelled)
    byPart = buildPlayback(recording, checkCancelled)
  }

  /** Inclusive runs with the same jump choices, clipped inward to whole characters in [start, end). */
  fun ranges(start: Int, end: Int): List<IntRange> {
    if (segments.isEmpty() || start >= end || end <= segments.first().first || start > segments.last().last) {
      return emptyList()
    }
    val from = boundaries.nextSetBit(maxOf(segments.first().first, start))
    val until = boundaries.previousSetBit(minOf(segments.last().last + 1, end))
    if (from >= until) return emptyList()
    val found = segments.binarySearchBy(from) { it.last }
    var i = if (found < 0) found.inv() else found
    return buildList {
      while (i < segments.size) {
        val segment = segments[i++]
        if (segment.first >= until) break
        add(maxOf(from, segment.first)..minOf(until - 1, segment.last))
      }
    }
  }

  /** Retain the source audio interval for each distinct (part, start time) covering [offset]. */
  fun at(offset: Int): List<AudioAnchor> {
    val hits = TreeSet(byJump)
    collect(offset, 0, anchors.size, hits)
    return hits.toList()
  }

  /** Spoken word or phrase at [positionMs] in [partId], preferring a word over an enclosing phrase. */
  fun activeRangeAt(partId: String, positionMs: Long): IntRange? = byPart[partId]?.at(positionMs)

  /** Earliest audio moment covering or intersecting [range], in recording order. */
  fun earliestIn(range: IntRange): AudioAnchor? {
    if (anchors.isEmpty() || range.isEmpty()) return null
    var best: AudioAnchor? = null
    collectRange(range.first, range.last + 1, 0, anchors.size) { audio ->
      if (best == null || byJump.compare(audio, best!!) < 0) best = audio
    }
    return best
  }

  // A balanced interval tree over the start-sorted list. Only a tap materialises its alternatives.
  private fun index(from: Int, until: Int): Int {
    if (from == until) return 0
    val mid = (from + until) ushr 1
    maxEnd[mid] = maxOf(anchors[mid].end, index(from, mid), index(mid + 1, until))
    return maxEnd[mid]
  }

  private fun collect(offset: Int, from: Int, until: Int, hits: MutableSet<AudioAnchor>) {
    if (from == until || anchors[from].start > offset) return
    val mid = (from + until) ushr 1
    if (maxEnd[mid] <= offset) return
    collect(offset, from, mid, hits)
    val anchor = anchors[mid]
    if (offset >= anchor.start && offset < anchor.end) hits.add(anchor.audio)
    collect(offset, mid + 1, until, hits)
  }

  private fun collectRange(fromOffset: Int, untilOffset: Int, from: Int, until: Int, visit: (AudioAnchor) -> Unit) {
    if (from == until || anchors[from].start >= untilOffset) return
    val mid = (from + until) ushr 1
    if (maxEnd[mid] <= fromOffset) return
    collectRange(fromOffset, untilOffset, from, mid, visit)
    val anchor = anchors[mid]
    if (anchor.start < untilOffset && anchor.end > fromOffset) visit(anchor.audio)
    collectRange(fromOffset, untilOffset, mid + 1, until, visit)
  }

  private fun buildPlayback(recording: Recording, checkCancelled: () -> Unit): Map<String, PartPlayback> {
    if (anchors.isEmpty()) return emptyMap()
    val grouped = hashMapOf<String, ArrayList<TextAnchor>>()
    for (anchor in anchors) {
      checkCancelled()
      val part = recording.parts[order[anchor.audio.partId] ?: continue]
      val audio = anchor.audio
      val kept = !part.isTrimmed ||
        audio.endMs > part.effectiveStartMs && audio.startMs < part.effectiveEndMs ||
        audio.startMs == audio.endMs && audio.startMs in part.effectiveStartMs until part.effectiveEndMs
      if (kept) grouped.getOrPut(part.id, ::ArrayList).add(anchor)
    }
    return buildMap(grouped.size) {
      for ((partId, items) in grouped) {
        checkCancelled()
        put(partId, PartPlayback(recording.parts[order.getValue(partId)], items))
      }
    }
  }

  private fun buildSegments(checkCancelled: () -> Unit): List<IntRange> {
    val ends = TreeMap<AudioAnchor, Int>(byJump)
    val changes = TreeMap<Int, Int>()
    fun change(at: Int, delta: Int) {
      changes[at] = (changes[at] ?: 0) + delta
    }

    // Union touching or overlapping spans of the same jump before emitting its endpoints.
    for (anchor in anchors) {
      checkCancelled()
      val previous = ends[anchor.audio]
      if (previous == null || previous < anchor.start) {
        if (previous != null) change(previous, -1)
        change(anchor.start, 1)
      }
      if (previous == null || previous < anchor.end) ends[anchor.audio] = anchor.end
    }
    for (end in ends.values) {
      checkCancelled()
      change(end, -1)
    }

    // Even a zero net change denotes a handover between different jumps.
    return buildList {
      var active = 0
      var left = 0
      for ((right, delta) in changes) {
        checkCancelled()
        if (active > 0) add(left until right)
        active += delta
        left = right
      }
    }
  }

  private fun indexCharacters(text: String, checkCancelled: () -> Unit) {
    val iterator = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
    boundaries.set(0)
    var last = 0
    var count = 0
    var i = iterator.next()
    while (i < text.length && i != BreakIterator.DONE) {
      if (count++ % 1024 == 0) checkCancelled()
      // Older iterators split emoji joiners, modifiers, tags and regional indicator pairs.
      val next = text.codePointAt(i)
      val before = text.codePointBefore(i)
      val flag = next in 0x1F1E6..0x1F1FF && before in 0x1F1E6..0x1F1FF && i - last == 2
      // A ZWJ before ordinary letters is not an emoji sequence. Respect
      // the native break there while protecting older emoji iterators.
      val joiningEmoji = before == 0x200D && (next in 0x1F000..0x1FAFF || next in 0x2300..0x2BFF ||
        next == 0x00A9 || next == 0x00AE || next == 0x3030 || next == 0x303D || next in 0x3297..0x3299)
      if (!flag && !joiningEmoji && next != 0x200D && next !in 0x1F3FB..0x1F3FF &&
        next !in 0xE0020..0xE007F && !text[i].isLowSurrogate()) {
        boundaries.set(i)
        last = i
      }
      i = iterator.next()
    }
    boundaries.set(text.length)
  }

  private class PartPlayback(private val part: RecordingPart, items: List<TextAnchor>) {
    private val anchors = items.sortedWith(byTime)
    private val maxEndMs = LongArray(anchors.size)
    private val latestEnded = IntArray(anchors.size)

    init {
      index(0, anchors.size)
      var best = 0
      for (i in anchors.indices) {
        if (i == 0 || endsLater(i, best)) best = i
        latestEnded[i] = best
      }
    }

    private fun index(from: Int, until: Int): Long {
      if (from == until) return Long.MIN_VALUE
      val mid = (from + until) ushr 1
      maxEndMs[mid] = maxOf(anchors[mid].audio.endMs, index(from, mid), index(mid + 1, until))
      return maxEndMs[mid]
    }

    fun at(positionMs: Long): IntRange? {
      if (anchors.isEmpty() || positionMs !in 0L..part.durationMs) return null
      if (part.isTrimmed && positionMs !in part.effectiveStartMs until part.effectiveEndMs) return null
      var best = -1
      findCovering(positionMs, 0, anchors.size) { i ->
        if (best < 0 || moreSpecific(anchors[i], anchors[best])) best = i
      }
      if (best >= 0) return anchors[best].start until anchors[best].end
      val last = lastStartingAtOrBefore(positionMs)
      if (last < 0) return null
      val recent = anchors[latestEnded[last]]
      return if (positionMs - recent.audio.endMs <= HOLD_MS) recent.start until recent.end else null
    }

    private fun findCovering(positionMs: Long, from: Int, until: Int, visit: (Int) -> Unit) {
      if (from == until || anchors[from].audio.startMs > positionMs) return
      val mid = (from + until) ushr 1
      if (maxEndMs[mid] < positionMs) return
      findCovering(positionMs, from, mid, visit)
      val audio = anchors[mid].audio
      if (audio.startMs <= positionMs &&
        (positionMs < audio.endMs || audio.startMs == audio.endMs && positionMs == audio.startMs)) {
        visit(mid)
      }
      findCovering(positionMs, mid + 1, until, visit)
    }

    private fun lastStartingAtOrBefore(positionMs: Long): Int {
      var low = 0
      var high = anchors.size - 1
      var found = -1
      while (low <= high) {
        val mid = (low + high) ushr 1
        if (anchors[mid].audio.startMs <= positionMs) {
          found = mid
          low = mid + 1
        } else {
          high = mid - 1
        }
      }
      return found
    }

    private fun endsLater(a: Int, b: Int): Boolean {
      val left = anchors[a]
      val right = anchors[b]
      if (left.audio.endMs != right.audio.endMs) return left.audio.endMs > right.audio.endMs
      return moreSpecific(left, right)
    }

    companion object {
      private const val HOLD_MS = 1_000L
      private val byTime = compareBy<TextAnchor>(
        { it.audio.startMs }, { it.audio.endMs - it.audio.startMs }, { it.end - it.start }, { it.start },
      )

      private fun moreSpecific(a: TextAnchor, b: TextAnchor): Boolean {
        val da = a.audio.endMs - a.audio.startMs
        val db = b.audio.endMs - b.audio.startMs
        if (da != db) return da < db
        val la = a.end - a.start
        val lb = b.end - b.start
        if (la != lb) return la < lb
        if (a.audio.startMs != b.audio.startMs) return a.audio.startMs > b.audio.startMs
        return a.start < b.start
      }
    }
  }
}
