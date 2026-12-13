package dev.pampa.pampanotes.core.quaderno.merge

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.isValidUtf16
import java.text.BreakIterator
import java.util.Locale

/** Each branch must be reproducible by one replacement, with untouched text between the two.
 * Replaying both orders also checks the editor's remapping of every style, anchor and line. */
internal fun mergeIndependentText(base: PageText, first: PageText, second: PageText): PageText? {
  for (page in listOf(base, first, second)) {
    if (!page.value.isValidUtf16() || page.figures.size != base.figures.size || page.tables != base.tables) return null
    // Overlapping runs would involve the editor's more expensive style normalization.
    var end = 0
    for (span in page.spans) {
      if (span.start < end) return null
      end = span.end
    }
  }
  val a = base.replacement(first) ?: return null
  val b = base.replacement(second) ?: return null
  if (a.end >= b.start && b.end >= a.start) return null
  if (a.applyTo(base) != first || b.applyTo(base) != second) return null
  val ab = b.applyTo(first, if (a.end < b.start) a.delta else 0)
  val ba = a.applyTo(second, if (b.end < a.start) b.delta else 0)
  return ab.takeIf { it == ba }
}

private fun PageText.replacement(changed: PageText): Replacement? {
  if (value == changed.value) return null
  val start = value.commonPrefixWith(changed.value).length
  // Measure independently. Overlap means a repeated sequence admits several placements.
  val suffix = value.commonSuffixWith(changed.value).length
  val end = value.length - suffix
  val after = changed.value.length - suffix
  if (start > minOf(end, after)) return null
  if (!value.wholeCharacters(start, end) || !changed.value.wholeCharacters(start, after)) return null
  val inserted = changed.value.substring(start, after)
  if (paragraphs.isNotEmpty() && ('\n' in inserted || '\n' in value.substring(start, end))) return null
  val style = changed.spans.firstOrNull { it.start <= start && it.end >= after }?.style ?: TextStyle()
  val audio = changed.anchors.firstOrNull { it.start == start && it.end == after }?.audio
  return Replacement(start, end, inserted, style, audio)
}

private fun String.wholeCharacters(start: Int, end: Int): Boolean {
  val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
  boundaries.setText(this)
  fun boundary(at: Int): Boolean {
    if (at == 0 || at == length) return true
    // Older character iterators split emoji at joiners, modifiers, tags and inside flags.
    val before = codePointBefore(at)
    val next = codePointAt(at)
    if (before == 0x200D || next == 0x200D || next in 0x1F3FB..0x1F3FF || next in 0xE0020..0xE007F) return false
    if (before in 0x1F1E6..0x1F1FF && next in 0x1F1E6..0x1F1FF) return false
    return boundaries.isBoundary(at)
  }
  return boundary(start) && boundary(end)
}

private class Replacement(
  val start: Int,
  val end: Int,
  val inserted: String,
  val style: TextStyle,
  val audio: AudioAnchor?,
) {
  val delta get() = inserted.length - (end - start)

  fun applyTo(page: PageText, shift: Int = 0): PageText {
    val editor = PageTextEditor(page)
    if (inserted.isNotEmpty()) {
      editor.select(start + shift)
      editor.format { style }
    }
    editor.replace(start + shift, end + shift, inserted, audio)
    return editor.page
  }
}
