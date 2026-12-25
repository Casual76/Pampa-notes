package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A place of the paper which cannot be seen, because a photo or a study tape is over it. What is printed there was hidden by whoever made
 * the page, and does not go out as words either.
 */
fun NotePage.isCovered(x: Double, y: Double): Boolean =
  images.any { it.isOver(x, y) } || strokes.any { stroke ->
    stroke.brush == Brush.TAPE && stroke.points.size > 0 && run {
      val reach = stroke.width / 2.0
      var over = false
      stroke.points.forEachSegment { _, x0, y0, x1, y1 -> if (!over) over = distance(x, y, x0, y0, x1, y1) <= reach }
      over
    }
  }

private fun PageImage.isOver(x: Double, y: Double): Boolean {
  val angle = Math.toRadians(-rotation.toDouble())
  val dx = x - left - width / 2
  val dy = y - top - height / 2
  return abs(cos(angle) * dx - sin(angle) * dy) <= width / 2 && abs(sin(angle) * dx + cos(angle) * dy) <= height / 2
}

private fun distance(x: Double, y: Double, x0: Double, y0: Double, x1: Double, y1: Double): Double {
  val dx = x1 - x0
  val dy = y1 - y0
  val length = dx * dx + dy * dy
  val at = if (length == 0.0) 0.0 else (((x - x0) * dx + (y - y0) * dy) / length).coerceIn(0.0, 1.0)
  return kotlin.math.hypot(x - x0 - dx * at, y - y0 - dy * at)
}
