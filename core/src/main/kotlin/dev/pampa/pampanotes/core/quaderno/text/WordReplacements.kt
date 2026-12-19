package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextSpan

/** Non-overlapping ranges in ascending order, all relative to this page. */
internal fun PageText.replaceWords(
  matches: List<IntRange>, replacement: String, anchorLimit: Int = Int.MAX_VALUE,
): PageText? {
  if (matches.size == 1) {
    val first = matches.single()
    val editor = PageTextEditor(this)
    editor.replace(first.first, first.last + 1, replacement)
    return editor.page
  }
  val edits = ArrayList<WordEdit>(matches.size)
  var delta = 0
  for (match in matches) {
    val start = match.first
    val end = match.last + 1
    val limit = minOf(end - start, replacement.length)
    var prefix = 0
    while (prefix < limit && value[start + prefix] == replacement[prefix]) prefix++
    if (prefix == replacement.length && prefix == end - start) continue
    if (prefix > 0 && replacement[prefix - 1].isHighSurrogate()) prefix--
    var suffix = 0
    while (suffix < limit - prefix && value[end - 1 - suffix] == replacement[replacement.lastIndex - suffix]) suffix++
    if (suffix > 0 && replacement[replacement.length - suffix].isLowSurrogate()) suffix--

    val edit = WordEdit(start + prefix, end - suffix, prefix, replacement.length - prefix - suffix, delta)
    edits.add(edit)
    delta = edit.after
  }
  if (edits.isEmpty()) return this
  val shiftedAnchors = replaceAnchors(edits, anchorLimit) ?: return null
  val result = buildString(value.length + delta) {
    var cursor = 0
    for (edit in edits) {
      append(value, cursor, edit.from)
      append(replacement, edit.prefix, edit.prefix + edit.count)
      cursor = edit.to
    }
    append(value, cursor, value.length)
  }
  val shiftedFigures = if (figures.isEmpty()) figures else FigureOffsets(figures).apply {
    for (edit in edits) replace(edit.from, edit.to, edit.count)
  }.finish()
  val shiftedTables = if (tables.isEmpty()) tables else TableOffsets(tables).apply {
    for (edit in edits) replace(edit.from, edit.to, edit.count)
  }.finish()
  val shiftedParagraphs = replaceParagraphs(edits, replacement, result.length)
  return PageText(result, replaceStyles(edits), shiftedAnchors, shiftedParagraphs, shiftedFigures, shiftedTables)
}

/** The changed part only. Common prefix and suffix keep their original styles and audio. */
private class WordEdit(val from: Int, val to: Int, val prefix: Int, val count: Int, val before: Int) {
  val after get() = before + count - (to - from)
}

private fun PageText.replaceStyles(edits: List<WordEdit>): List<TextSpan> {
  if (spans.isEmpty()) return spans
  val editor = PageTextEditor(this)
  val runs = editor.runs
  val result = ArrayList<TextSpan>(runs.size)
  var i = 0
  var cursor = 0
  fun keep(end: Int, shift: Int) {
    while (i < runs.size && runs[i].start < end) {
      val span = runs[i]
      if (span.end > cursor) {
        result.addRun(maxOf(cursor, span.start) + shift, minOf(end, span.end) + shift, span.style)
      }
      if (span.end > end) break
      i++
    }
  }
  for (edit in edits) {
    keep(edit.from, edit.before)
    if (edit.count > 0) {
      val at = edit.from + edit.before
      val style = editor.styleAt(if (edit.from < edit.to) edit.from else (edit.from - 1).coerceAtLeast(0))
      result.addRun(at, at + edit.count, style)
    }
    cursor = edit.to
  }
  keep(value.length, edits.last().after)
  return result
}

private fun PageText.replaceAnchors(edits: List<WordEdit>, limit: Int): List<TextAnchor>? {
  if (anchors.isEmpty()) return anchors
  val result = ArrayList<TextAnchor>(anchors.size)
  // Anchors may overlap and need not be sorted. Keep the fragments of each in
  // source order. Only a deletion can join two fragments of the same anchor.
  for (anchor in anchors) {
    val first = -1 - edits.binarySearch { if (it.to <= anchor.start) -1 else 1 }
    var by = if (first == 0) 0 else edits[first - 1].after
    var cursor = anchor.start
    val base = result.size
    fun keep(end: Int) {
      if (cursor >= end) return
      val start = cursor + by
      if (result.size > base && result.last().end == start) {
        result[result.lastIndex] = result.last().copy(end = end + by)
      } else {
        result.add(if (start == anchor.start && end + by == anchor.end) anchor
          else anchor.copy(start = start, end = end + by))
      }
    }
    for (i in first until edits.size) {
      val edit = edits[i]
      if (edit.from >= anchor.end) break
      keep(edit.from)
      cursor = edit.to
      by = edit.after
    }
    keep(anchor.end)
    if (result.size > limit) return null
  }
  return result
}

/** In reverse order, earlier edits can still change the first paragraph of this
 * edit. Every paragraph to its right can already receive its final offset. */
private fun PageText.replaceParagraphs(
  edits: List<WordEdit>, replacement: String, newLength: Int,
): List<ParagraphSpan> {
  if (paragraphs.isEmpty()) return paragraphs
  val pending = paragraphs.toMutableList()
  val suffix = ArrayList<ParagraphSpan>()
  fun ParagraphSpan.shift(by: Int) = if (by == 0) this else copy(start = start + by)
  // The text up to each boundary is still the original prefix. Scan it once.
  var lineStart = value.length + 1
  fun line(at: Int): Int {
    if (at < lineStart) lineStart = value.lineStart(at)
    return lineStart
  }
  for (edit in edits.asReversed()) {
    val last = line(edit.to)
    val first = line(edit.from)
    while (pending.isNotEmpty() && pending.last().start > last) {
      suffix.add(pending.removeAt(pending.lastIndex).shift(edit.after))
    }
    val inserted = replacement.substring(edit.prefix, edit.prefix + edit.count)
    val finalBreak = inserted.lastIndexOf('\n')
    if (first == last && finalBreak == -1) continue
    val after = pending.lastOrNull()?.takeIf { it.start == last }
    while (pending.isNotEmpty() && pending.last().start > first) pending.removeAt(pending.lastIndex)
    val before = if (pending.lastOrNull()?.start == first) pending.removeAt(pending.lastIndex) else null
    val keepTail = edit.to == last && (edit.to + edit.after < newLength || edit.from < edit.to) &&
      (inserted.isEmpty() || finalBreak >= 0)
    pending.addChangedParagraphs(first, last, before, after, edit.from, inserted, finalBreak, keepTail)
    while (pending.isNotEmpty() && pending.last().start > first) {
      suffix.add(pending.removeAt(pending.lastIndex).shift(edit.before))
    }
  }
  for (i in suffix.indices.reversed()) pending.add(suffix[i])
  return pending
}
