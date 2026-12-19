package dev.pampa.pampanotes.quaderno.media

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout

/**
 * On a sparse page the PDF reader sometimes infers CRLF even inside a word.
 * Only change separators without a box, on a physical row where this happens
 * repeatedly. Keep character order and the exact coordinates from the reader.
 */
internal suspend fun FluidPageTextLayout.printedWords(size: suspend () -> IntSize): FluidPageTextLayout {
  var offset = text.indexOf("\r\n")
  if (offset < 0) return this
  var aspect = 0f
  var edits: IntArray? = null
  var count = 0
  var accepted = 0
  var fragmented = false
  var previous: Rect? = null
  var previousIndex = -1
  while (offset >= 0) {
    val left = offset - 1
    val right = offset + 2
    var spacing = Float.POSITIVE_INFINITY
    var join = false
    if (left >= 0 && right < text.length && text[left].isLetterOrDigit() && text[right].isLetterOrDigit() &&
      box(offset) == null && box(offset + 1) == null) {
      val a = box(left)
      val b = box(right)
      if (a != null && b != null && a.continuesTo(b)) {
        if (previous != null && previousIndex != left &&
          (!previous.continuesTo(a) || (previousIndex + 1 until left).any { text[it] in "\n\r\t" })) {
          count = accepted
          fragmented = false
        }
        previous = b
        previousIndex = right
        if (aspect == 0f) {
          val page = size()
          if (page.width <= 0 || page.height <= 0) return this
          aspect = page.width.toFloat() / page.height
        }
        // Positions are fractions of the page, so measure gaps in physical units.
        spacing = a.gapTo(b, aspect)
        join = spacing < .18f || (spacing < .38f &&
          belongsToWord(left, a, right, b, spacing, aspect))
      }
    }
    if (spacing in -.15f..0.85f) {
      if (edits == null) edits = IntArray(text.length / 3)
      // Positive offsets join two letters. Negative ones retain a word space.
      if (join) {
        // Require an isolated glyph with two close neighbours on this row.
        // Two separate labels with an inferred break each are not evidence.
        if (count > 0 && edits[count - 1] == offset - 3) fragmented = true
        edits[count++] = offset
      } else edits[count++] = -offset
      if (fragmented) accepted = count
    } else {
      previous = null
      count = accepted
      fragmented = false
    }
    offset = text.indexOf("\r\n", offset + 2)
  }
  if (accepted == 0) return this
  return applyBreaks(requireNotNull(edits), accepted)
}

private fun Rect.continuesTo(next: Rect): Boolean {
  if (width <= 0f || next.width <= 0f || next.left <= left || next.right <= right) return false
  val overlap = minOf(bottom, next.bottom) - maxOf(top, next.top)
  return overlap > 0f && overlap >= .55f * maxOf(height, next.height)
}

private fun Rect.gapTo(next: Rect, aspect: Float) = (next.left - right) * aspect / maxOf(height, next.height)

// In italics the space between words can be narrower than the normal letter
// spacing in a monospaced face. Compare with neighbours in the same words.
private fun FluidPageTextLayout.belongsToWord(
  left: Int, a: Rect, right: Int, b: Rect, spacing: Float, aspect: Float,
): Boolean {
  val before = if (left > 0 && text[left - 1].isLetterOrDigit()) box(left - 1) else null
  val after = if (right < text.lastIndex && text[right + 1].isLetterOrDigit()) box(right + 1) else null
  val leading = before?.takeIf { it.continuesTo(a) }?.gapTo(a, aspect)
  val trailing = after?.takeIf { b.continuesTo(it) }?.let { b.gapTo(it, aspect) }
  if (leading == null && trailing == null) return true
  return spacing <= maxOf(leading ?: 0f, trailing ?: 0f) + .14f
}

private fun FluidPageTextLayout.applyBreaks(edits: IntArray, count: Int): FluidPageTextLayout {
  var length = text.length - count
  for (i in 0 until count) if (edits[i] > 0) length--
  val boxes = FloatArray(length * 4)
  val result = StringBuilder(length)
  var edit = 0
  var source = 0
  while (source < text.length) {
    if (edit < count && source == kotlin.math.abs(edits[edit])) {
      if (edits[edit++] < 0) result.append(' ')
      source += 2
    } else {
      val at = result.length * 4
      box(source)?.let { r ->
        boxes[at] = r.left
        boxes[at + 1] = r.top
        boxes[at + 2] = r.right
        boxes[at + 3] = r.bottom
      }
      result.append(text[source++])
    }
  }
  return FluidPageTextLayout(result.toString(), boxes)
}
