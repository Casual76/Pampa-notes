package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.PenStroke

/**
 * Upright axis-aligned square footprint of a tape endpoint (`[x - r, x + r] × [y - r, y + r]`):
 * never rotates with the stroke direction, matching `InkPaths.addSquareSweep` and `TapeShape`.
 */
internal class TapeCap(stroke: PenStroke, val atStart: Boolean) {
  private val endpoint = if (atStart) 0 else stroke.points.size - 1
  private val r = stroke.width * .5
  private val x = stroke.points.x(endpoint).toDouble()
  private val y = stroke.points.y(endpoint).toDouble()

  val left get() = x - r
  val right get() = x + r
  val top get() = y - r
  val bottom get() = y + r
}
