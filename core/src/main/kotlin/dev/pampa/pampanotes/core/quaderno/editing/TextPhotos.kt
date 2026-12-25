package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin


/** A photo is copied asynchronously. Never use the cursor of a different page on completion. */
class PhotoCursor(private val original: String, private val offset: Int) {
  init {
    require(offset in 0..original.length && original.getOrNull(offset)?.isLowSurrogate() != true)
  }

  internal fun startedIn(value: String) = value == original

  fun resolve(current: String): Int? {
    if (original == current) return offset
    val left = original.commonPrefixWith(current).length
    // A duplicated paragraph can match on both sides. Prefer the original line's
    // full suffix in that case, but keep typing at the insertion point after the photo.
    val right = original.commonSuffixWith(current).length
    val shifted = current.length - (original.length - offset)
    if (offset <= left) {
      if (shifted > offset && right > left && offset > original.length - right &&
        current.indexOf('\n', offset) in offset until shifted) return shifted
      return offset
    }
    return shifted.takeIf { offset >= original.length - right }
  }
}

internal const val PHOTO_PADDING = 24

internal fun PageImage.spaceOnPaper(): Int {
  val angle = Math.toRadians(rotation.toDouble() % 360.0)
  return ceil(abs(cos(angle)) * height + abs(sin(angle)) * width).toInt() + PHOTO_PADDING
}

internal fun NotePage.insertPhoto(cursor: PhotoCursor, image: PageImage): NotePage? {
  val index = cursor.resolve(text.value) ?: return null
  if (text.figures.size >= 10_000 || images.any { it.id == image.id }) return null
  val height = image.spaceOnPaper()
  if (height !in 1..150_000 || text.figures.sumOf { it.height.toLong() } + height > 10_000_000L) return null
  val editor = PageTextEditor(text)
  editor.replace(index, index, "\n")
  val figure = TextFigure(index, height, image.id)
  val figures = editor.page.figures.toMutableList()
  val next = figures.indexOfFirst { it.offset > index }
  figures.add(if (next < 0) figures.size else next, figure)
  return copy(text = editor.page.copy(figures = figures), images = images + image)
}

/** A pinned or moved photo keeps its old paragraph spacing so the caption doesn't jump over it. */
internal fun PageText.pinPhotos(ids: Set<String>): PageText {
  if (ids.isEmpty() || figures.none { it.imageId in ids }) return this
  return copy(figures = figures.map { if (it.imageId in ids) it.copy(imageId = null) else it })
}

/**
 * A full-page locked photo placed at index 0 acts as immutable paper background
 * (e.g. a converted Samsung annotation page), matching `PaperRenderer.paperFollowsTheme`.
 */
fun NotePage.isPaperBackgroundPhoto(image: PageImage): Boolean =
  images.firstOrNull() == image &&
    image.locked && image.left == 0f && image.top == 0f &&
    image.width == width && image.height == height && image.rotation == 0f

/** A continuous sheet always reaches below its photos: what lies past its end is neither seen nor printed. */
internal fun NotePage.reaching(image: PageImage, paginated: Boolean): NotePage {
  if (paginated || pdf != null) return this
  val bottom = image.top + image.height / 2.0 + image.halfReach()
  return if (bottom <= height) this else copy(height = (bottom + 120).coerceAtMost(MAX_SHEET).toFloat())
}

internal const val MAX_SHEET = 10_000_000.0

/** What a PN accepts for the side of a photo. */
internal const val MIN_PHOTO_SIDE = 0.01f

/** From the middle of the photo to its lowest corner, or [across] to the one furthest aside. */
internal fun PageImage.halfReach(across: Boolean = false): Double {
  // Most photos are turned by a quarter: exactly, without what is left over from the cosine.
  if (rotation % 90f == 0f) return (if (rotation % 180f == 0f == across) width else height) / 2.0
  val turn = Math.toRadians(rotation.toDouble())
  return if (across) (abs(width * cos(turn)) + abs(height * sin(turn))) / 2
    else (abs(width * sin(turn)) + abs(height * cos(turn))) / 2
}

internal fun NotePage.changePhoto(expected: PageImage, next: PageImage?): NotePage? {
  val index = images.indexOfFirst { it.id == expected.id }
  if (index < 0 || images[index] != expected) return null
  if (expected.locked) {
    // Full-page paper backgrounds stay immutable; user-locked photos can be unlocked (not edited/deleted while locked).
    if (isPaperBackgroundPhoto(expected) || next == null || next.locked) return null
  }
  if (next != null && (next.id != expected.id || next.asset != expected.asset)) return null
  val pictures = images.toMutableList()
  if (next == null) pictures.removeAt(index) else pictures[index] = next
  val entries = text.figures.mapNotNull { figure ->
    when {
      figure.imageId != expected.id -> figure
      next == null -> null
      expected == next || next.preservesCropFrame(expected, figure.height) && next.spaceOnPaper() <= figure.height -> figure
      else -> figure.copy(height = next.spaceOnPaper())
    }
  }
  if (entries.sumOf { it.height.toLong() } > 10_000_000L) return null
  return copy(text = text.copy(figures = entries), images = pictures)
}

/** Reject links from a stale IME when the corresponding figure has been fixed or removed. */
internal fun NotePage.reconcilePhotos(previous: NotePage, before: NotePage): NotePage {
  if (text.figures.isEmpty() || previous.images === images && text === previous.text) return this
  val valid = images.mapTo(hashSetOf()) { it.id }
  val prior = if (before === previous || before.text.figures == previous.text.figures) emptySet()
  else before.text.figures.mapNotNullTo(hashSetOf()) { it.imageId } -
    previous.text.figures.mapNotNullTo(hashSetOf()) { it.imageId }
  val figures = text.figures.mapNotNull { block ->
    when {
      block.imageId == null -> block
      block.imageId !in valid -> null
      block.imageId in prior -> block.copy(imageId = null)
      else -> block
    }
  }
  return if (figures == text.figures) this else copy(text = text.copy(figures = figures))
}
