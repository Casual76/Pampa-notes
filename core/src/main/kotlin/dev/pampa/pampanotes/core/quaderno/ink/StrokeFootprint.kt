package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin

/** The same ink footprint is used by the vector renderer and by transfers between pages. */
fun PenStroke.tipRadius(i: Int): Float {
  cutRadii?.at(i, width)?.let { return it }
  val p = points
  val direction = if (brush == Brush.FOUNTAIN) {
    val before = maxOf(0, i - 1)
    val after = minOf(p.size - 1, i + 1)
    atan2(p.y(after) - p.y(before), p.x(after) - p.x(before))
  } else 0f
  return nibRadius(p.pressure(i), p.tilt(i), if (brush == Brush.FOUNTAIN) p.orientation(i) else null, direction)
}

internal fun PenStroke.nibRadius(force: Float?, tilt: Float?, orientation: Float?, direction: Float): Float {
  val pressure = force ?: 0.5f
  val incline = sin(tilt ?: 0f)
  val gain = when (brush) {
    Brush.FOUNTAIN -> {
      val nib = orientation ?: (-PI / 4).toFloat()
      val broadside = abs(sin(direction - nib))
      (0.5f + pressure) * (0.78f + 0.31f * broadside + 0.18f * incline)
    }
    Brush.PENCIL -> (0.75f + 0.5f * pressure) * (1f + 0.9f * incline)
    Brush.BRUSH -> (0.16f + 1.68f * pressure) * (1f + 0.24f * incline)
    else -> 1f
  }
  return width * 0.5f * gain
}

/** Axis-aligned half-extent at sample [i]: upright squares (`HIGHLIGHTER`, `TAPE`) always extend by `width / 2`. */
fun PenStroke.transferRadius(i: Int): Double {
  val r = width * .5
  return when (brush) {
    Brush.MONOLINE, Brush.HIGHLIGHTER, Brush.TAPE -> r
    Brush.BRUSH -> maxOf(r, tipRadius(i).toDouble())
    Brush.PENCIL, Brush.FOUNTAIN -> tipRadius(i).toDouble()
  }
}
