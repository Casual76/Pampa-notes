package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.within

/**
 * N1 · Copia, taglia e incolla di tratti e foto, anche fra note diverse. Si copia quello che è sul foglio, con il suo
 * ingombro; si incolla con id nuovi, la stessa punta, colore, spessore, nastro e gli attributi di uno scrittore più
 * nuovo ([PenStroke.storedAttributes]), alla stessa distanza fra gli oggetti. L'audio resta solo a chi cambia posto nella
 * sua nota: altrove è di un'altra registrazione.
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
    return measure(strokes, images)
  }

  /** A missing photo must not affect where the available items land. Keep their drawing order. */
  fun withAvailableImages(content: Content, imageIds: Set<String>): Content? =
    measure(content.strokes, content.images.filter { it.id in imageIds })

  private fun measure(strokes: List<PenStroke>, images: List<PageImage>): Content? {
    if (strokes.isEmpty() && images.isEmpty()) return null
    val bounds = SelectionEdits.Bounds()
    for (stroke in strokes) bounds.include(stroke)
    for (image in images) bounds.include(image)
    for (stroke in strokes) bounds.includeTips(stroke)
    return with(bounds) {
      if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return null
      Content(strokes, images, left.toFloat(), top.toFloat(), (right - left).toFloat(), (bottom - top).toFloat())
    }
  }

  /**
   * Il centro della selezione va in [center], fin dove la carta lo permette. `null` se la selezione è più larga o più
   * alta del foglio: rimpicciolirla di nascosto cambierebbe gli spessori.
   */
  /** [voices] are the recordings of the page's note, with how long each of them is: a minute past the end of its voice is not one. */
  fun place(content: Content, page: NotePage, center: SheetPoint, voices: Map<String, Long> = emptyMap()): Placement? {
    if (content.width > page.width || content.height > page.height) return null
    val left = (center.x - content.width / 2.0).coerceIn(0.0, (page.width - content.width).toDouble())
    val top = (center.y - content.height / 2.0).coerceIn(0.0, (page.height - content.height).toDouble())
    val dx = left - content.left
    val dy = top - content.top
    val strokes = content.strokes.map { stroke ->
      stroke.copy(id = newId(), points = stroke.points.translated(dx, dy), audio = stroke.audio?.let { time -> voices[time.partId]?.let(time::within) })
    }
    val images = content.images.map { image ->
      image.copy(id = newId(), left = (image.left + dx).toFloat(), top = (image.top + dy).toFloat(), locked = false)
    }
    return Placement(strokes, images)
  }
}
