package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.tan

/** Come il gesto diventa una striscia: diritta con «Raddrizza le righe», altrimenti senza tremolio. */
object TapePlacement {
  // Sotto i sei gradi una striscia voleva essere orizzontale: la si mette in bolla.
  private val LEVEL = tan(Math.toRadians(6.0)).toFloat()
  private const val TREMOR = .05f
  private const val MIN_TREMOR = .75f

  /** A straight strip from the first to the last sample. */
  fun straighten(points: InkPoints): InkPoints {
    if (points.size < 2) return points
    val last = points.size - 1
    val dx = points.x(last) - points.x(0)
    val dy = points.y(last) - points.y(0)
    val level = dx != 0f && abs(dy) <= abs(dx) * LEVEL
    val middle = (points.y(0) + points.y(last)) / 2
    val strip = InkPoints.Builder(2)
    for (i in listOf(0, last)) {
      strip.add(points.x(i), if (level) middle else points.y(i), points.timeMs(i),
        points.pressure(i), points.tilt(i), points.orientation(i))
    }
    return strip.build()
  }

  /**
   * Keep the turns of a free strip and drop the tremor of the hand: samples closer than a
   * small fraction of the width to the simplified path go (Ramer-Douglas-Peucker). The kept
   * samples are the original ones, so a deliberate path is never moved.
   */
  fun smooth(points: InkPoints, width: Float): InkPoints {
    if (points.size < 3) return points
    val epsilon = maxOf(MIN_TREMOR, width * TREMOR)
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.size - 1] = true
    val stack = ArrayDeque<IntArray>()
    stack.addLast(intArrayOf(0, points.size - 1))
    while (stack.isNotEmpty()) {
      val (from, to) = stack.removeLast()
      var farthest = -1
      var distance = epsilon
      for (i in from + 1 until to) {
        val d = deviation(points, i, from, to)
        if (d > distance) {
          distance = d
          farthest = i
        }
      }
      if (farthest < 0) continue
      keep[farthest] = true
      stack.addLast(intArrayOf(from, farthest))
      stack.addLast(intArrayOf(farthest, to))
    }
    val kept = keep.count { it }
    if (kept == points.size) return points
    val result = InkPoints.Builder(kept)
    for (i in 0 until points.size) if (keep[i]) {
      result.add(points.x(i), points.y(i), points.timeMs(i), points.pressure(i), points.tilt(i), points.orientation(i))
    }
    return result.build()
  }

  private fun deviation(p: InkPoints, i: Int, from: Int, to: Int): Float {
    val ax = p.x(from)
    val ay = p.y(from)
    val dx = p.x(to) - ax
    val dy = p.y(to) - ay
    val length = hypot(dx, dy)
    if (length == 0f) return hypot(p.x(i) - ax, p.y(i) - ay)
    return abs((p.x(i) - ax) * dy - (p.y(i) - ay) * dx) / length
  }
}
