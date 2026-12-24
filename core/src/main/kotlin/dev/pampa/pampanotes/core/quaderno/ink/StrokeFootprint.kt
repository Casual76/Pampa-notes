package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin

/** The same ink footprint is used by the vector renderer and by transfers between pages. */
fun PenStroke.tipRadius(i: Int): Float = tipRadius(i, width)

internal fun PenStroke.tipRadius(i: Int, size: Float): Float {
  cutRadii?.at(i, size)?.let { return it }
  val p = points
  val pressure = p.pressureOrHalf(i)
  val incline = sin(p.tiltOrZero(i))
  val direction = if (brush == Brush.FOUNTAIN) {
    val before = maxOf(0, i - 1)
    val after = minOf(p.size - 1, i + 1)
    atan2(p.y(after) - p.y(before), p.x(after) - p.x(before))
  } else 0f
  return scaledRadius(size, pressure, incline, p.orientationOr(i, DEFAULT_NIB), direction)
}

internal fun PenStroke.nibRadius(force: Float?, tilt: Float?, orientation: Float?, direction: Float): Float =
  scaledRadius(width, force ?: 0.5f, sin(tilt ?: 0f), orientation ?: DEFAULT_NIB, direction)

private fun PenStroke.scaledRadius(size: Float, pressure: Float, incline: Float, nib: Float, direction: Float): Float {
  val gain = when (brush) {
    Brush.FOUNTAIN -> fountainGain(pressure, incline, nib, direction)
    Brush.PENCIL -> (0.75f + 0.5f * pressure) * (1f + 0.9f * incline)
    Brush.BRUSH -> (0.16f + 1.68f * pressure) * (1f + 0.24f * incline)
    else -> 1f
  }
  return size * 0.5f * gain
}

/** The side of a fountain pen when no sensor tells it. */
internal val DEFAULT_NIB = (-PI / 4).toFloat()

private fun fountainGain(pressure: Float, incline: Float, nib: Float, direction: Float): Float {
  val broadside = abs(sin(direction - nib))
  return (0.5f + pressure) * (0.78f + 0.31f * broadside + 0.18f * incline)
}

/** The nib keeps its original angle when the handwriting turns.
 * Adjacent samples with the same readings and direction share a radius.
 * Straight edges have the same direction even with uneven sampling. */
internal class FountainPreview {
  private var width = Float.NaN
  private var pressure = 0f
  private var tilt = 0f
  private var nib = 0f
  private var vx = 0f
  private var vy = 0f
  private var result = 0.0

  fun radius(stroke: PenStroke, i: Int, dx: Float, dy: Float, size: Float): Double {
    stroke.cutRadii?.at(i, size)?.let { return it.toDouble() }
    val p = stroke.points
    val current = p.pressureOrHalf(i)
    val lean = p.tiltOrZero(i)
    val orientation = p.orientationOr(i, DEFAULT_NIB)
    val x = if (dy == 0f) kotlin.math.sign(dx) else dx
    val y = if (dx == 0f) kotlin.math.sign(dy) else dy
    if (size != width || current != pressure || lean != tilt || orientation != nib ||
      x.toRawBits() != vx.toRawBits() || y.toRawBits() != vy.toRawBits()) {
      result = (size * .5f * fountainGain(current, sin(lean), orientation, atan2(dy, dx))).toDouble()
      width = size
      pressure = current
      tilt = lean
      nib = orientation
      vx = x
      vy = y
    }
    return result
  }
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
