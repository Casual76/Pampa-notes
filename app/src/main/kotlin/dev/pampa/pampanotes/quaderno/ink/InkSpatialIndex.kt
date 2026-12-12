package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Rect

/**
 * Vertical intervals in a complete binary tree. Each occurrence goes in the smallest
 * node containing its padded bounds, so even a page-spanning stroke costs one slot.
 * The backing arrays are reused on edits and independent of the height in sheet units.
 */
internal class InkSpatialIndex {
  private val ordered = ArrayList<InkIndex.Entry>()
  private var heads = IntArray(0)
  private var next = IntArray(0)
  private var candidates = IntArray(0)
  private var top = Float.POSITIVE_INFINITY
  private var bottom = Float.NEGATIVE_INFINITY
  private var scale = 0f
  private var origin = 0f

  fun reset() {
    ordered.clear()
    top = Float.POSITIVE_INFINITY
    bottom = Float.NEGATIVE_INFINITY
  }

  fun add(entry: InkIndex.Entry) {
    ordered.add(entry)
    top = minOf(top, entry.top)
    bottom = maxOf(bottom, entry.bottom)
  }

  fun build() {
    val size = ordered.size
    if (next.size < size) {
      next = IntArray(size + size / 4)
      candidates = IntArray(next.size / 2)
    }
    // At most 32 KiB of bucket heads, even on a ten-million-unit sheet.
    val leaves = Integer.highestOneBit((size / 4).coerceIn(1, 4096))
    if (heads.size != 2 * leaves) heads = IntArray(2 * leaves)
    heads.fill(-1)
    scale = if (bottom > top) leaves / (bottom - top) else 0f
    origin = top
    for (i in ordered.indices) insert(i)
  }

  fun append(entry: InkIndex.Entry) {
    add(entry)
    if (next.size < ordered.size) {
      next = next.copyOf(ordered.size + ordered.size / 4)
      candidates = IntArray(next.size / 2)
    }
    // Keep the original bucket boundaries. Outliers go to the edge buckets until
    // the next rebuild. The separate top/bottom bounds still cover all strokes.
    insert(ordered.lastIndex)
  }

  private fun insert(i: Int) {
    val entry = ordered[i]
    var first = leaf(entry.top)
    var last = leaf(entry.bottom)
    while (first != last) {
      first = first shr 1
      last = last shr 1
    }
    next[i] = heads[first]
    heads[first] = i
  }

  private fun leaf(y: Float): Int {
    val leaves = heads.size / 2
    return leaves + ((y - origin) * scale).toInt().coerceIn(0, leaves - 1)
  }

  fun visit(clip: Rect, check: (InkIndex.Entry) -> Unit): Int {
    if (clip.bottom < top || clip.top > bottom) return 0
    var first = leaf(clip.top.toFloat())
    var last = leaf(clip.bottom.toFloat())
    if (first == heads.size / 2 && last == heads.lastIndex) return visitAll(check)
    // Visit overlapping nodes at every level, including the ancestors of both edges.
    var count = 0
    while (first > 0) {
      for (node in first..last) {
        var i = heads[node]
        while (i >= 0) {
          // A dense view is cheaper to scan in place than to sort in sheet order.
          if (count == candidates.size) return visitAll(check)
          candidates[count++] = i
          i = next[i]
        }
      }
      first = first shr 1
      last = last shr 1
    }
    // Sheet order within each brush layer matters, even for repeated references.
    candidates.sort(0, count)
    for (i in 0 until count) check(ordered[candidates[i]])
    return count
  }

  private fun visitAll(check: (InkIndex.Entry) -> Unit): Int {
    ordered.forEach(check)
    return ordered.size
  }
}
