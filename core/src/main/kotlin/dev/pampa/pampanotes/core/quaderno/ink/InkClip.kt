package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * N1 · Copia, taglia e incolla di tratti e foto, anche fra note diverse. Si copia quello che è sul foglio, con il suo
 * ingombro; si incolla con id nuovi, la stessa punta, colore, spessore, nastro e gli attributi di uno scrittore più
 * nuovo ([PenStroke.storedAttributes]), alla stessa distanza fra gli oggetti. L'audio no: è di un'altra registrazione.
 */
object InkClip {
  /** Gli oggetti com'erano sul foglio di partenza, con il loro ingombro ([left], [top], [width], [height]). */
  class Content(
    val strokes: List<PenStroke>,
    val images: List<PageImage>,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
  )

  class Placement(val strokes: List<PenStroke>, val images: List<PageImage>)

  fun capture(page: NotePage, selected: Set<String>): Content? {
    val strokes = page.strokes.filter { it.id in selected }
    val images = page.images.filter { it.id in selected && !it.locked }
    if (strokes.isEmpty() && images.isEmpty()) return null
    var left = Double.POSITIVE_INFINITY
    var top = Double.POSITIVE_INFINITY
    var right = Double.NEGATIVE_INFINITY
    var bottom = Double.NEGATIVE_INFINITY
    for (stroke in strokes) {
      val points = stroke.points
      for (i in 0 until points.size) {
        // Il più largo fra la punta (pressione, cappucci del nastro) e mezzo spessore: si incolla tutto sulla carta.
        val radius = max(stroke.transferRadius(i), stroke.width * .5)
        left = minOf(left, points.x(i) - radius)
        top = minOf(top, points.y(i) - radius)
        right = maxOf(right, points.x(i) + radius)
        bottom = maxOf(bottom, points.y(i) + radius)
      }
    }
    for (image in images) {
      val radians = Math.toRadians(image.rotation.toDouble() % 360.0)
      val c = abs(cos(radians))
      val s = abs(sin(radians))
      val halfX = (c * image.width + s * image.height) / 2
      val halfY = (s * image.width + c * image.height) / 2
      val cx = image.left + image.width / 2.0
      val cy = image.top + image.height / 2.0
      left = minOf(left, cx - halfX)
      top = minOf(top, cy - halfY)
      right = maxOf(right, cx + halfX)
      bottom = maxOf(bottom, cy + halfY)
    }
    if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return null
    return Content(strokes, images, left.toFloat(), top.toFloat(), (right - left).toFloat(), (bottom - top).toFloat())
  }

  /**
   * Il centro della selezione va in [center], fin dove la carta lo permette. `null` se la selezione è più larga o più
   * alta del foglio: rimpicciolirla di nascosto cambierebbe gli spessori.
   */
  fun place(content: Content, page: NotePage, center: SheetPoint): Placement? {
    if (content.width > page.width || content.height > page.height) return null
    val left = (center.x - content.width / 2.0).coerceIn(0.0, (page.width - content.width).toDouble())
    val top = (center.y - content.height / 2.0).coerceIn(0.0, (page.height - content.height).toDouble())
    val dx = left - content.left
    val dy = top - content.top
    val strokes = content.strokes.map { stroke ->
      val points = stroke.points
      val moved = InkPoints.Builder(points.size)
      for (i in 0 until points.size) {
        moved.add((points.x(i) + dx).toFloat(), (points.y(i) + dy).toFloat(), points.timeMs(i), points.pressure(i),
          points.tilt(i), points.orientation(i))
      }
      stroke.copy(id = newId(), points = moved.build(), audio = null)
    }
    val images = content.images.map { image ->
      image.copy(id = newId(), left = (image.left + dx).toFloat(), top = (image.top + dy).toFloat(), locked = false)
    }
    return Placement(strokes, images)
  }
}
