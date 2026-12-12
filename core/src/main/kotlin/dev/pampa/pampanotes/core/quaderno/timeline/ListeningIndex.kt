package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.ink.clipDisk
import dev.pampa.pampanotes.core.quaderno.ink.forEachSegment
import dev.pampa.pampanotes.core.quaderno.model.*

data class WritingMoment(
  val pageId: String,
  val strokeId: String? = null,
  val textStart: Int? = null,
  val textEnd: Int? = null,
  val anchor: AudioAnchor,
)

class ListeningIndex(note: NotebookDocument) {
  private val pages = hashMapOf<String, PageHits>()
  private val parts = hashMapOf<String, PartTimeline>()

  init {
    for (recording in note.recordings) for (part in recording.parts) {
      parts[part.id] = PartTimeline(parts.size, part.durationMs)
    }
    for (page in note.pages) {
      val hits = PageHits()
      for (stroke in page.strokes) {
        val anchor = stroke.audio ?: continue
        val part = partFor(anchor) ?: continue
        part.moments.add(WritingMoment(page.id, strokeId = stroke.id, anchor = anchor))
        hits.add(stroke)
      }
      for (range in page.text.anchors) {
        val part = partFor(range.audio) ?: continue
        part.moments.add(WritingMoment(page.id, textStart = range.start, textEnd = range.end, anchor = range.audio))
        hits.text.add(range)
      }
      pages[page.id] = hits
    }
    for (part in parts.values) part.build()
  }

  private fun partFor(anchor: AudioAnchor) = parts[anchor.partId]?.takeIf {
    anchor.startMs >= 0 && anchor.startMs <= anchor.endMs && anchor.endMs <= it.durationMs
  }

  fun hit(pageId: String, x: Float, y: Float, radius: Float, textOffset: Int? = null): List<AudioAnchor> {
    val page = pages[pageId] ?: return emptyList()
    if (!x.isFinite() || !y.isFinite() || !radius.isFinite() || radius < 0f) return emptyList()
    val found = hashSetOf<AudioAnchor>()
    for (block in page.blocks) block.collect(x.toDouble(), y.toDouble(), radius.toDouble(), found)
    if (textOffset != null) for (range in page.text) {
      if (textOffset in range.start until range.end) found.add(range.audio)
    }
    return found.sortedWith(compareBy({ parts.getValue(it.partId).order }, { it.startMs }, { it.endMs }))
  }

  fun at(partId: String, positionMs: Long): WritingMoment? = parts[partId]?.at(positionMs)
}

private const val BLOCK_SIZE = 32
private const val HOLD_MS = 1000L

private class PageHits {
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

  fun collect(x: Double, y: Double, radius: Double, found: MutableSet<AudioAnchor>) {
    if (y + radius < top || y - radius > bottom) return
    for (stroke in strokes) {
      if (stroke.touches(x, y, radius)) found.add(requireNotNull(stroke.audio))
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

private class PartTimeline(val order: Int, val durationMs: Long) {
  val moments = ArrayList<WritingMoment>()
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
