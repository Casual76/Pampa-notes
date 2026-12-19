package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.CutRadii
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.hypot

/**
 * A cut keeps a piece of the painted stroke. Between two round nibs the painted radius
 * is linear, even when pressure is missing or the nib's response is nonlinear. The cut
 * can also change the direction used to draw the sample next to a fountain pen's end.
 * Preserve these radii without inventing sensor readings or retaining the erased path.
 */
private fun Brush.roundPen() = this == Brush.FOUNTAIN || this == Brush.PENCIL || this == Brush.BRUSH

internal fun PenStroke.withCutNibs(source: PenStroke, from: Double, to: Double): PenStroke {
  if (points == source.points) return this
  // A cut with a monoline or a different pen must retire the old profile too.
  val clean = if (storedAttributes.none(CutRadii::known)) this else
    copy(storedAttributes = storedAttributes.filterNot(CutRadii::known))
  if (!brush.roundPen() || clean.storedAttributes.size >= 32) return clean
  val count = minOf(4, points.size)
  var radii: DoubleArray? = null
  for (slot in 0 until count) {
    val i = if (slot < 2) slot else points.size - count + slot
    val at = when (i) {
      0 -> from
      points.size - 1 -> to
      else -> from.toInt() + i.toDouble()
    }
    val start = at.toInt()
    val a = source.tipRadius(start)
    val t = at - start
    val natural = clean.tipRadius(i)
    val painted = if (t == 0.0) a else {
      val p = source.points
      val x = p.x(start) + t * (p.x(start + 1).toDouble() - p.x(start))
      val y = p.y(start) + t * (p.y(start + 1).toDouble() - p.y(start))
      // Rounding the centre can put an otherwise tangent disk back in the eraser.
      // Keep that disk inside the original one, within a subpixel correction.
      val offset = minOf(hypot(points.x(i) - x, points.y(i) - y), width * .0001)
      val limit = a + t * (source.tipRadius(start + 1).toDouble() - a) - offset
      // Round inward by one Float step. Even collinear MOVE packets can differ in the
      // last Double bit when one packet ends exactly on the projected contact.
      if (offset == 0.0 && natural.toDouble() == limit) natural else Math.nextDown(limit.toFloat())
    }
    if (natural == painted || (natural < painted && painted - natural <= width * 1e-6f)) continue
    val values = radii ?: DoubleArray(count).also { radii = it }
    values[slot] = painted.toDouble() / width
  }
  val values = radii ?: return clean
  val value = buildString {
    append(brush.name).append('/').append(points.size)
    for (r in values) append('/').append(if (r == 0.0) "-" else r.toString())
  }
  return clean.copy(storedAttributes = clean.storedAttributes + (CutRadii.KEY to value))
}
