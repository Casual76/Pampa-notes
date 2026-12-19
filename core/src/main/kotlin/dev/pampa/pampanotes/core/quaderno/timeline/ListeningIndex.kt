package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.ink.clipDisk
import dev.pampa.pampanotes.core.quaderno.ink.forEachSegment
import dev.pampa.pampanotes.core.quaderno.model.*
import java.lang.ref.WeakReference

data class WritingMoment(
  val pageId: String,
  val strokeId: String? = null,
  val textStart: Int? = null,
  val textEnd: Int? = null,
  val anchor: AudioAnchor,
)

class ListeningIndex private constructor(
  private val sources: List<Recording>,
  sheets: List<NotePage>,
) {
  constructor(note: NotebookDocument) : this(note.recordings, note.pages)

  private val pages = hashMapOf<String, PageHits>()
  private val parts = hashMapOf<String, PartTimeline>()

  init {
    for (recording in sources) for (part in recording.parts) {
      parts[part.id] = PartTimeline(parts.size, part)
    }
    for (page in sheets) {
      val hits = PageHits(page)
      for (stroke in page.strokes) {
        val anchor = stroke.audio ?: continue
        val part = partFor(anchor) ?: continue
        part.add(WritingMoment(page.id, strokeId = stroke.id, anchor = anchor))
        hits.add(stroke)
      }
      for (range in page.text.anchors) {
        val part = partFor(range.audio) ?: continue
        part.add(WritingMoment(page.id, textStart = range.start, textEnd = range.end, anchor = range.audio))
        hits.text.add(range)
      }
      pages[page.id] = hits
    }
    for (part in parts.values) part.build()
  }

  private fun partFor(anchor: AudioAnchor) = parts[anchor.partId]?.takeIf {
    anchor.startMs >= 0 && anchor.startMs <= anchor.endMs && anchor.endMs <= it.durationMs
  }

  fun hit(pageId: String, x: Float, y: Float, radius: Float, textOffset: Int? = null): List<AudioAnchor> =
    matches(pageId, x, y, radius, textOffset, preferCentre = false)

  private fun matches(
    pageId: String, x: Float, y: Float, radius: Float, textOffset: Int?, preferCentre: Boolean,
  ): List<AudioAnchor> {
    val page = pages[pageId] ?: return emptyList()
    if (!x.isFinite() || !y.isFinite() || !radius.isFinite() || radius < 0f) return emptyList()
    val found = hashSetOf<AudioAnchor>()
    // On a narrow display the finger target can reach the writing on both
    // adjacent lines. Prefer a direct hit within each part, keeping a generous
    // fallback between strokes and all independent recordings.
    val direct = if (preferCentre && radius > page.centre) hashSetOf<AudioAnchor>() else null
    for (block in page.blocks) {
      block.collect(x.toDouble(), y.toDouble(), radius.toDouble(), found, page.centre.toDouble(), direct)
    }
    if (textOffset != null) for (range in page.text) {
      if (textOffset in range.start until range.end) {
        found.add(range.audio)
        direct?.add(range.audio)
      }
    }
    if (!direct.isNullOrEmpty() && direct.size < found.size) {
      val partsAtCentre = direct.mapTo(hashSetOf()) { it.partId }
      found.removeAll { it.partId in partsAtCentre && it !in direct }
    }
    return found.sortedWith(compareBy({ parts.getValue(it.partId).order }, { it.startMs }, { it.endMs }))
  }

  companion object {
    /** A pen or text edit can reach the canvas before its background index is ready.
     * In that interval, query just the visible neighbourhood and the current audio ranges. */
    fun tapOnSheet(
      index: ListeningIndex?, page: NotePage, recordings: List<Recording>?,
      x: Float, y: Float, radius: Float, textOffset: Int?,
      nearby: () -> List<PenStroke>,
    ): List<AudioAnchor> {
      val current = recordings ?: index?.sources ?: return emptyList()
      if (index != null && current === index.sources && index.pages[page.id]?.matches(page) == true) {
        return index.tap(page.id, x, y, radius, textOffset)
      }
      val words = if (textOffset == null) emptyList() else page.text.anchors.filter {
        textOffset in it.start until it.end
      }
      val sample = page.copy(strokes = nearby().filter { it.audio != null }, text = page.text.copy(anchors = words))
      return ListeningIndex(current, listOf(sample)).tap(page.id, x, y, radius, textOffset)
    }
  }

  /** D70. Offer one start for nearby pen strokes at the same spot. Compare every
   * candidate with the first in the group so a chain cannot swallow a later thought.
   * Keep [hit] lossless for precise inspection and for edits. */
  fun tap(pageId: String, x: Float, y: Float, radius: Float, textOffset: Int? = null): List<AudioAnchor> {
    val matches = matches(pageId, x, y, radius, textOffset, preferCentre = true)
    if (matches.isEmpty()) return matches
    val choices = ArrayList<AudioAnchor>()
    var firstMs = 0L
    var retained = false
    for (anchor in matches) {
      val part = parts.getValue(anchor.partId)
      val point = part.nearest(anchor)
      val kept = part.includes(anchor)
      if (choices.lastOrNull()?.partId != anchor.partId || point - firstMs > WORD_MS) {
        choices.add(anchor)
        firstMs = point
        retained = kept
      } else if (kept && !retained) {
        // A projected edge must not hide a word that can still be heard.
        choices[choices.lastIndex] = anchor
        firstMs = point
        retained = true
      }
    }
    return choices
  }

  fun at(partId: String, positionMs: Long): WritingMoment? = parts[partId]?.at(positionMs)
}

private const val WORD_MS = 2_000L
private const val BLOCK_SIZE = 32
private const val HOLD_MS = 1000L

private class PageHits(page: NotePage) {
  val centre = page.rulingPitch / 6f
  private val strokes = WeakReference(page.strokes)
  private val words = WeakReference(page.text.anchors)
  fun matches(page: NotePage): Boolean = strokes.get() === page.strokes &&
    words.get() === page.text.anchors && centre == page.rulingPitch / 6f

  val text = ArrayList<TextAnchor>()
  val blocks = ArrayList<InkBlock>()

  fun add(stroke: PenStroke) {
    if (blocks.isEmpty() || blocks.last().full) blocks.add(InkBlock())
    blocks.last().add(stroke)
  }
}

private class InkBlock {
  private val strokes = ArrayList<PenStroke>(BLOCK_SIZE)
  private var top = Double.POSITIVE_INFINITY
  private var bottom = Double.NEGATIVE_INFINITY
  val full get() = strokes.size == BLOCK_SIZE

  fun add(stroke: PenStroke) {
    strokes.add(stroke)
    val half = stroke.width * 0.5
    val points = stroke.points
    for (i in 0 until points.size) {
      val y = points.y(i)
      top = minOf(top, y - half)
      bottom = maxOf(bottom, y + half)
    }
  }

  fun collect(
    x: Double, y: Double, radius: Double, found: MutableSet<AudioAnchor>,
    centre: Double, direct: MutableSet<AudioAnchor>?,
  ) {
    if (y + radius < top || y - radius > bottom) return
    for (stroke in strokes) {
      if (!stroke.touches(x, y, radius)) continue
      val anchor = requireNotNull(stroke.audio)
      found.add(anchor)
      if (direct != null && stroke.touches(x, y, centre)) direct.add(anchor)
    }
  }

  private fun PenStroke.touches(x: Double, y: Double, radius: Double): Boolean {
    val reach = radius + width * 0.5
    points.forEachSegment { _, x0, y0, x1, y1 ->
      if (clipDisk(x0 - x, y0 - y, x1 - x0, y1 - y0, reach) { _, _ -> true }) return true
    }
    return false
  }
}

private class PartTimeline(val order: Int, private val part: RecordingPart) {
  val durationMs = part.durationMs
  private val moments = ArrayList<WritingMoment>()

  fun includes(anchor: AudioAnchor): Boolean = !part.isTrimmed ||
    anchor.endMs >= part.effectiveStartMs && anchor.startMs < part.effectiveEndMs

  fun nearest(anchor: AudioAnchor): Long = if (part.isTrimmed) {
    anchor.startMs.coerceIn(part.effectiveStartMs, part.effectiveEndMs)
  } else anchor.startMs

  fun add(moment: WritingMoment) {
    // Words removed by trimming remain tappable but do not participate in Follow.
    if (includes(moment.anchor)) moments.add(moment)
  }

  private lateinit var latestEnd: IntArray

  fun build() {
    moments.sortWith { a, b -> b.anchor.startMs.compareTo(a.anchor.startMs) }
    latestEnd = IntArray(moments.size)
    index(0, moments.size)
  }

  private fun index(from: Int, until: Int): Int {
    if (from == until) return -1
    val mid = (from + until) ushr 1
    val left = index(from, mid)
    val right = index(mid + 1, until)
    latestEnd[mid] = laterEnd(laterEnd(left, mid), right)
    return latestEnd[mid]
  }

  private fun laterEnd(a: Int, b: Int): Int = when {
    a < 0 -> b
    b < 0 -> a
    moments[a].anchor.endMs >= moments[b].anchor.endMs -> a
    else -> b
  }

  fun at(positionMs: Long): WritingMoment? {
    if (positionMs !in 0L..durationMs) return null
    if (part.isTrimmed && positionMs !in part.effectiveStartMs until part.effectiveEndMs) return null
    val moment = moments.getOrNull(find(positionMs, 0, moments.size)) ?: return null
    return moment.takeIf { positionMs - it.anchor.endMs <= HOLD_MS }
  }

  private fun find(position: Long, from: Int, until: Int): Int {
    if (from == until) return -1
    val mid = (from + until) ushr 1
    val last = latestEnd[mid]
    if (moments[last].anchor.endMs <= position) return last
    val current = moments[mid].anchor
    if (current.startMs > position) return find(position, mid + 1, until)
    val recent = find(position, from, mid)
    if (recent >= 0 && moments[recent].anchor.endMs >= position) return recent
    if (current.endMs >= position) return mid
    return laterEnd(laterEnd(recent, mid), find(position, mid + 1, until))
  }
}
