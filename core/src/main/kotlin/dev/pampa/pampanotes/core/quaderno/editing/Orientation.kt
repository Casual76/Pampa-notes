package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.ink.TapeBounds
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Ink stays fixed during a turn. An inline photo can also move when the text wraps again. */
internal fun NotePage.keepsGraphicsAfterTurn(next: NotePage): Boolean {
  if (images.firstOrNull()?.let(::isPaperBackgroundPhoto) == true ||
    next.images.firstOrNull()?.let(next::isPaperBackgroundPhoto) == true) return false
  val xAxis = next.width < width
  val limit = if (xAxis) next.width else next.height
  for ((index, image) in next.images.withIndex()) {
    val rotation = image.rotation.toDouble() % 180.0
    val radians = Math.toRadians(rotation)
    val cosine = if (abs(rotation) == 90.0) 0.0 else abs(cos(radians))
    val sine = abs(sin(radians))
    val moved = image != images.getOrNull(index)
    if (xAxis || moved) {
      val center = image.left + image.width * .5
      val extent = (cosine * image.width + sine * image.height) * .5
      if ((center + extent).toFloat() > next.width || moved && center < extent) return false
    }
    if (!xAxis || moved) {
      val center = image.top + image.height * .5
      val extent = (cosine * image.height + sine * image.width) * .5
      if ((center + extent).toFloat() > next.height || moved && center < extent) return false
    }
  }
  for (stroke in strokes) {
    val points = stroke.points
    // Even the widest inclined brush tip lies within two nominal widths of the centre.
    val tape = if (stroke.brush == Brush.TAPE) TapeBounds.radius(stroke.width) else 0f
    val clear = limit - maxOf(2 * stroke.width, tape)
    for (i in 0 until points.size) {
      val position = if (xAxis) points.x(i) else points.y(i)
      if (position <= clear) continue
      val radius = if (tape > 0) tape else stroke.tipRadius(i)
      if (position + radius > limit) return false
    }
  }
  return true
}
