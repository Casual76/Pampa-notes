package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * A crop can leave a picture off-centre in its reserved line. Keep that displacement
 * when the line moves. Both the reservation and the actual top are already in the PN.
 * Cache the offsets for the last page only, without keeping any old page alive.
 */
internal class PhotoPlacement(private val layout: (NotePage, Boolean) -> NotePage) {
  private var lastText = WeakReference<PageText>(null)
  private var lastImages = WeakReference<List<PageImage>>(null)
  private var lastWidth = 0f
  private var offsets = emptyMap<String, Float>()

  fun position(page: NotePage, paginated: Boolean, prior: NotePage): NotePage {
    if (page.text.figures.none { it.imageId != null }) return page
    val placed = layout(page, paginated)
    val cached = lastWidth == prior.width && lastText.get() === prior.text && lastImages.get() === prior.images
    if (prior.text.figures.none { it.imageId != null }) return placed
    val heights = page.text.figures.mapNotNull { figure -> figure.imageId?.let { it to figure.height } }.toMap()
    val reserved = prior.text.figures.mapNotNullTo(hashSetOf()) { figure ->
      figure.imageId?.takeIf { id -> heights[id] == figure.height }
    }
    if (reserved.isEmpty()) return placed
    val before = prior.images.associateBy { it.id }
    val shifted = mutableMapOf<String, Float>()
    val nominal by lazy { layout(prior, paginated).images.associateBy { it.id } }
    var changed: MutableList<PageImage>? = null
    for ((i, image) in placed.images.withIndex()) {
      if (image.id !in reserved) continue
      val old = before[image.id] ?: continue
      val next = page.images[i]
      val top = when {
        next.preservesCropFrame(old, heights.getValue(image.id)) -> {
          val free = (heights.getValue(image.id) - image.spaceOnPaper() + PHOTO_PADDING + 1) * .5f
          next.top.coerceIn(image.top - free.coerceAtLeast(0f), image.top + free.coerceAtLeast(0f))
        }
        old != next -> continue
        cached -> image.top + (offsets[image.id] ?: continue)
        else -> {
          // After a reopen or Undo, only recover a displacement which fits inside the line.
          // An unrelated layout change (e.g. another font) must not override the new line.
          val spare = heights.getValue(image.id) - image.spaceOnPaper()
          if (spare < 0) continue
          val offset = old.top - (nominal[image.id]?.top ?: continue)
          if (abs(offset) > spare * .5f + PHOTO_PADDING / 2f + .5f) continue
          image.top + offset
        }
      }.coerceIn(-100_000f, 10_000_000f)
      if (top != image.top) {
        if (changed == null) changed = placed.images.toMutableList()
        shifted[image.id] = top - image.top
        changed[i] = image.copy(top = top)
      }
    }
    val result = if (changed == null) placed else placed.copy(images = changed)
    lastText = WeakReference(result.text)
    lastImages = WeakReference(result.images)
    lastWidth = result.width
    offsets = shifted
    return result
  }
}

// A second resize can still fit the reservation made before trimming. A cleaned
// copy may have the whole remaining photograph as its source and extra space in
// the line. A text-only reflow must still move the picture with its paragraph.
internal fun PageImage.preservesCropFrame(old: PageImage, reservation: Int): Boolean {
  if (rotation != old.rotation) return false
  if (crop != old.crop) return true
  if (width == old.width && height == old.height) return locked != old.locked
  return old.crop != FullPhoto || reservation > old.spaceOnPaper()
}

private val FullPhoto = dev.pampa.pampanotes.core.quaderno.model.Crop()
