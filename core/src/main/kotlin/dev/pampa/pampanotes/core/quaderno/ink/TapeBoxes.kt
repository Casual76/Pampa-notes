package dev.pampa.pampanotes.core.quaderno.ink

/**
 * The boxes of a page sorted by height, so that the strip under the pen only looks at the few
 * near its centreline at every sample, not at every stroke of the page.
 */
class TapeBoxes(boxes: List<TextBox>) {
  private val sorted = boxes.sortedBy { it.center }
  private val centers = FloatArray(sorted.size) { sorted[it].center }

  /** The boxes whose centre is within [reach] of [y]. */
  fun near(y: Float, reach: Float): List<TextBox> {
    val from = firstAtLeast(y - reach)
    var to = from
    while (to < centers.size && centers[to] <= y + reach) to++
    return sorted.subList(from, to)
  }

  private fun firstAtLeast(value: Float): Int {
    var low = 0
    var high = centers.size
    while (low < high) {
      val mid = (low + high) ushr 1
      if (centers[mid] < value) low = mid + 1 else high = mid
    }
    return low
  }
}
