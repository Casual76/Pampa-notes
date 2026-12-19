package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.ui.unit.IntOffset
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Coordinates are physical screen pixels local to the sheet. RTL changes the order of the buttons, never the tip. */
internal class WheelBounds(
  placement: WheelPlacement,
  private val width: Int,
  private val height: Int,
  density: Float,
  target: Int,
  stripHeight: Int,
  accessible: Boolean,
  slots: Int,
) {
  private val x = placement.anchor.x.roundToInt().coerceIn(0, width)
  private val y = placement.anchor.y.roundToInt().coerceIn(0, height)
  private val gap = (8 * density).roundToInt()
  // Keep the square touch targets apart at the tightest angle along the orbit.
  // Eight evenly spaced actions use the old 232 dp circle. A full palette can have thirteen.
  val diameter = ceil(density * when {
    slots <= 8 -> 232.0
    slots <= 9 -> 272.0
    else -> 360.0
  }).toInt()
  private val radius = (diameter + 1) / 2
  private val cx = placement.center.x.roundToInt().coerceAtLeast(radius).coerceAtMost(width - radius)
  private val cy = placement.center.y.roundToInt().coerceAtLeast(radius).coerceAtMost(height - radius)
  val compact = accessible || width < diameter || height < diameter ||
    placement.radiusPx < density * 110.0 || abs(x - cx) > 20 * density || abs(y - cy) > 20 * density

  // Keep a gap beside the release. On very low split screens there may be room only on the left or right.
  private val verticalRoom = maxOf(y, height - y)
  private val beside = verticalRoom < stripHeight + gap && maxOf(x, width - x) >= target + gap
  val availableWidth = if (beside) maxOf(x, width - x) - gap else width
  private val room = if (beside) height else verticalRoom - gap
  val rows = (1 + (room - stripHeight) / target).coerceIn(1, 3)

  fun position(w: Int, h: Int): IntOffset {
    val left = when {
      !compact -> cx - w / 2
      !beside -> x - w / 2
      x >= width - x -> x - gap - w
      else -> x + gap
    }
    val top = when {
      !compact -> cy - h / 2
      beside -> y - h / 2
      y >= height - y -> y - gap - h
      else -> y + gap
    }
    return IntOffset(left.coerceIn(0, width - w), top.coerceIn(0, height - h))
  }
}
