package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor

/**
 * Compare corresponding ranges after replaying the text change on both revisions.
 * A style inherited from the old caret is not a command. An explicit change (e.g. bold
 * on the next key) still applies without bringing back an unrelated, undone attribute.
 * If history also changed the string, only the inserted range has a known correspondence.
 */
internal fun mergeStyles(
  inherited: PageText, restored: PageText, edited: PageText,
  source: Int = 0, target: Int = 0, count: Int = edited.value.length,
): List<TextSpan> {
  if (count == 0 || inherited.spans == edited.spans) return restored.spans
  if (count == restored.value.length && count == edited.value.length && inherited.spans == restored.spans) {
    return edited.spans
  }
  val old = Runs(inherited)
  val live = Runs(restored)
  val next = Runs(edited)
  return buildList {
    var start = 0
    while (start < restored.value.length) {
      var style = live.at(start)
      var end = live.end
      if (start < target) end = minOf(end, target)
      else if (start < target + count) {
        val at = source + (start - target)
        style = style.withChanges(old.at(at), next.at(at))
        end = minOf(end, target + count, start + (minOf(old.end, next.end) - at))
      }
      if (style != plain) {
        val last = lastOrNull()
        if (last != null && last.end == start && last.style == style) this[lastIndex] = last.copy(end = end)
        else add(TextSpan(start, end, style))
      }
      start = end
    }
  }
}

private val plain = TextStyle()

private class Runs(page: PageText) {
  // The text editor also normalizes overlapping spans in imported documents.
  private val spans = PageTextEditor(page).runs
  private var index = 0
  private val length = page.value.length
  var end = length
    private set

  fun at(start: Int): TextStyle {
    while (index < spans.size && spans[index].end <= start) index++
    val span = spans.getOrNull(index)
    end = when {
      span == null -> length
      span.start > start -> span.start
      else -> span.end
    }
    return if (span == null || span.start > start) plain else span.style
  }
}

private fun TextStyle.withChanges(old: TextStyle, next: TextStyle): TextStyle {
  if (old == next || this == next) return this
  if (this == old) return next
  fun <T> keep(current: T, before: T, edited: T) = if (current == before) edited else current
  return TextStyle(
    bold = keep(bold, old.bold, next.bold),
    italic = keep(italic, old.italic, next.italic),
    underline = keep(underline, old.underline, next.underline),
    strike = keep(strike, old.strike, next.strike),
    fontSize = keep(fontSize, old.fontSize, next.fontSize),
    color = keep(color, old.color, next.color),
    highlight = keep(highlight, old.highlight, next.highlight),
    script = keep(script, old.script, next.script),
    font = keep(font, old.font, next.font),
  )
}
