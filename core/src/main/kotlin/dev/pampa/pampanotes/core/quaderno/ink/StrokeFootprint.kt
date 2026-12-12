package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sin

/** The same ink footprint is used by the vector renderer and by transfers between pages. */
fun PenStroke.tipRadius(i: Int): Float {
  val p = points
  val pressure = p.pressure(i) ?: 0.5f
  val incline = sin(p.tilt(i) ?: 0f)
  val gain = when (brush) {
    Brush.FOUNTAIN -> {
      val before = maxOf(0, i - 1)
      val after = minOf(p.size - 1, i + 1)
      val direction = atan2(p.y(after) - p.y(before), p.x(after) - p.x(before))
      val nib = p.orientation(i) ?: (-PI / 4).toFloat()
      val broadside = abs(sin(direction - nib))
      (0.5f + pressure) * (0.78f + 0.31f * broadside + 0.18f * incline)
    }
    Brush.PENCIL -> (0.75f + 0.5f * pressure) * (1f + 0.9f * incline)
    Brush.BRUSH -> (0.16f + 1.68f * pressure) * (1f + 0.24f * incline)
    else -> 1f
  }
  return width * 0.5f * gain
}

/** Square caps extend beyond the nominal radius on a diagonal. */
internal fun PenStroke.transferRadius(i: Int): Double {
  val p = points
  val r = width * .5
  return when (brush) {
    Brush.MONOLINE -> r
    Brush.HIGHLIGHTER, Brush.TAPE -> {
      if (p.size == 1 || i != 0 && i != p.size - 1) return r
      val step = if (i == 0) 1 else -1
      var adjacent = i + step
      while (adjacent in 0 until p.size && p.x(adjacent) == p.x(i) && p.y(adjacent) == p.y(i)) adjacent += step
      if (adjacent !in 0 until p.size) return r
      val dx = abs(p.x(adjacent).toDouble() - p.x(i))
      val dy = abs(p.y(adjacent).toDouble() - p.y(i))
      r * ((dx + dy) / hypot(dx, dy))
    }
    Brush.BRUSH -> maxOf(r, tipRadius(i).toDouble())
    Brush.PENCIL, Brush.FOUNTAIN -> tipRadius(i).toDouble()
  }
}
