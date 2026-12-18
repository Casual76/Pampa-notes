package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.TextFigure
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.model.TextStyle

/** Boundary between two independent replacements in the same keyboard transaction. */
internal class StyleBoundary(
  val old: Int, val next: Int, val keepOriginalLeft: Boolean, val refilled: Boolean,
)

/** A pending typing style belongs to the original caret, independent of document-order replay. */
internal class ImeFormat(
  val caret: Int, val style: TextStyle?, val refilled: Boolean, val boundaries: List<StyleBoundary>,
)

class PendingTextEdits {
  private class Edit(
    var start: Int, val before: Int, val count: Int, val order: Int, val refilled: Boolean = false,
  ) {
    val end get() = start + count
    val delta get() = count - before
  }

  private val edits = mutableListOf<Edit>()
  private var sequence = 0
  val pending get() = edits.isNotEmpty()

  fun record(start: Int, before: Int, count: Int) {
    if (before == 0 && count == 0) return
    if (edits.isEmpty()) sequence = 0
    val order = sequence++
    // An IME may rewrite its entire composing region at unchanged length, including
    // an LF that was just inserted. The part already covered by an edit needs no
    // new record. Keeping its boundaries disambiguates consecutive identical LFs.
    if (before == count && edits.isNotEmpty()) {
      var index = edits.indexOfLast { it.end <= start } + 1
      var at = start
      val end = start + before
      while (index < edits.size && edits[index].start < end) {
        val previous = edits[index]
        if (previous.start > at) {
          val width = previous.start - at
          edits.add(index++, Edit(at, width, width, order))
        }
        at = maxOf(at, previous.end)
        index++
      }
      if (at < end) edits.add(index, Edit(at, end - at, end - at, order))
      return
    }
    var from = start
    var to = start + before
    var delta = count - before
    var refilled = false
    var origin = order
    var index = edits.size
    while (index > 0) {
      val edit = edits[index - 1]
      // Keep neighbouring replacements separate: either can retain a bordering LF.
      val refill = before == 0 && edit.count == 0 && edit.start == start
      if (edit.end <= start && !refill) break
      index--
      if (edit.start >= start + before && !refill) {
        edit.start += count - before
      } else {
        // Rewriting the provisional insertion preserves its position in the input sequence.
        if (edit.start <= from) {
          origin = if (refill) order else edit.order
          refilled = refill || edit.refilled
        }
        from = minOf(from, edit.start)
        to = maxOf(to, edit.end)
        delta += edit.delta
        edits.removeAt(index)
      }
    }
    val written = to - from + count - before
    edits.add(index, Edit(from, written - delta, written, origin, refilled))
  }

  /**
   * Ranges of one IME transaction, passed synchronously to the session. A single
   * replacement of "abc" by "AbC" and two edits around "b" have the same final
   * string but affect different formatting and audio. Never store this in the PN.
   */
  class Batch internal constructor(internal val replay: (PageText, String) -> PageText?)

  fun batch(original: String): Batch? {
    if (edits.isEmpty()) return null
    val commands = edits.map { Edit(it.start, it.before, it.count, it.order, it.refilled) }
    val length = original.length + commands.sumOf { it.delta }
    return Batch { page, text ->
      if (page.value != original || text.length != length) null else {
        val copy = PendingTextEdits()
        copy.edits.addAll(commands)
        val editor = PageTextEditor(page)
        if (copy.commit(editor, text) && editor.page.value == text) editor.page else null
      }
    }
  }

  /** Call before commit while the actual IME range is available, independent of the caret. */
  fun needsLinkScan(old: String, next: CharSequence): Boolean {
    val edit = edits.singleOrNull() ?: return true
    return TextLinks.mayChange(old, next, edit.start, edit.before, edit.count)
  }

  fun commit(editor: PageTextEditor, text: CharSequence, recordedAt: AudioAnchor? = null): Boolean {
    // Keep a batch as one edit for audio and Unicode. Remember the internal
    // paragraph boundaries it would otherwise replace with the first style.
    val original = editor.page
    val retained = linkedMapOf<Int, ParagraphSpan?>()
    val caret = editor.selectionStart
    val style = editor.pendingTypingStyle
    val cuts = if (edits.size > 1) mutableMapOf<Int, MutableList<StyleBoundary>>() else null
    val groups = if (edits.size < 2) edits else buildList<Edit> {
      var delta = 0
      for ((index, edit) in edits.withIndex()) {
        val previous = lastOrNull()
        val before = edit.start - delta
        delta += edit.delta
        // A completely reconfirmed range separates the edits on either side. Joining across
        // it would turn an unchanged word, line break or paragraph into newly typed text.
        if (edit.before == edit.count && original.value.regionMatches(before, text, edit.start, edit.count) &&
          original.value.getOrNull(before)?.isLowSurrogate() != true &&
          original.value.getOrNull(before + edit.before)?.isLowSurrogate() != true
        ) continue
        if (previous != null && previous.end == edit.start) {
          if (original.paragraphs.isNotEmpty() && previous.count > 0 && previous.before > 0 &&
            text.getOrNull(edit.start - 1) == '\n' && original.value.getOrNull(before - 1) == '\n') {
            retained[edit.start] = original.paragraphAt(before)?.copy(start = edit.start)
          }
          // Keep the command and its timestamp atomic. Include insertions and deletions
          // between corrections, but never split a UTF-16 pair on either side of an edit.
          if (cuts != null &&
            original.value.getOrNull(before)?.isLowSurrogate() != true &&
            text.getOrNull(edit.start)?.isLowSurrogate() != true
          ) {
            cuts.getOrPut(previous.start) { mutableListOf() }
              .add(StyleBoundary(previous.start + previous.before, edit.start,
                keepOriginalLeft = edits[index - 1].order > edit.order, refilled = edit.refilled))
          }
          this[lastIndex] = Edit(previous.start, previous.before + edit.before, previous.count + edit.count,
            previous.order, previous.refilled)
        } else add(edit)
      }
    }
    if (groups.any { !text.isValidUtf16(maxOf(0, it.start - 1), minOf(text.length, it.end + 1)) }) {
      edits.clear()
      return false
    }
    var shift = 0
    for (edit in groups) {
      val old = editor.page.value
      val start = if (old.getOrNull(edit.start)?.isLowSurrogate() == true) edit.start - 1 else edit.start
      val end = edit.start + edit.before
      val extra = if (old.getOrNull(end)?.isLowSurrogate() == true) 1 else 0
      editor.replaceComposed(start, end + extra, text.substring(start, edit.end + extra), recordedAt,
        ImeFormat(caret + shift, style, edit.refilled, cuts?.get(edit.start).orEmpty()))
      shift += edit.delta
    }
    if (retained.isNotEmpty()) {
      val paragraphs = editor.page.paragraphs.filterNot { it.start in retained } + retained.values.filterNotNull()
      editor.updateParagraphs(paragraphs.sortedBy { it.start })
    }
    if ((original.figures.isNotEmpty() || original.tables.isNotEmpty()) && groups.size < edits.size) {
      val nextFigures = if (original.figures.isNotEmpty()) remapFigures(original, text) else editor.page.figures
      val nextTables = if (original.tables.isNotEmpty()) remapTables(original, text) else editor.page.tables
      editor.updateBlocks(nextFigures, nextTables)
    }
    edits.clear()
    return true
  }

  private fun remapFigures(original: PageText, text: CharSequence): List<TextFigure> {
    val offsets = FigureOffsets(original.figures)
    for (edit in edits) {
      val start = edit.start - offsets.delta
      val removed = original.value.substring(start, start + edit.before)
      val inserted = text.substring(edit.start, edit.end)
      val prefix = removed.commonPrefixWith(inserted).length
      val suffix = removed.substring(prefix).commonSuffixWith(inserted.substring(prefix)).length
      offsets.replace(start + prefix, start + edit.before - suffix, edit.count - prefix - suffix)
    }
    return offsets.finish()
  }

  private fun remapTables(original: PageText, text: CharSequence): List<TextTable> {
    val offsets = TableOffsets(original.tables)
    for (edit in edits) {
      val start = edit.start - offsets.delta
      val removed = original.value.substring(start, start + edit.before)
      val inserted = text.substring(edit.start, edit.end)
      val prefix = removed.commonPrefixWith(inserted).length
      val suffix = removed.substring(prefix).commonSuffixWith(inserted.substring(prefix)).length
      offsets.replace(start + prefix, start + edit.before - suffix, edit.count - prefix - suffix)
    }
    return offsets.finish()
  }
}
