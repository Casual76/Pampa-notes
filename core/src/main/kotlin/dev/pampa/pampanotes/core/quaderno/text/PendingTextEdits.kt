package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor

class PendingTextEdits {
  private data class Edit(var start: Int, val before: Int, val count: Int) {
    val end get() = start + count
    val delta get() = count - before
  }

  private val edits = mutableListOf<Edit>()
  val pending get() = edits.isNotEmpty()

  fun record(start: Int, before: Int, count: Int) {
    if (before == 0 && count == 0) return
    var from = start
    var to = start + before
    var delta = count - before
    val iterator = edits.listIterator()
    while (iterator.hasNext()) {
      val edit = iterator.next()
      if (edit.end < start) continue
      if (edit.start > start + before) {
        edit.start += count - before
      } else {
        from = minOf(from, edit.start)
        to = maxOf(to, edit.end)
        delta += edit.delta
        iterator.remove()
      }
    }
    val written = to - from + count - before
    val index = edits.indexOfFirst { it.start > from }
    edits.add(if (index < 0) edits.size else index, Edit(from, written - delta, written))
  }

  fun commit(editor: PageTextEditor, text: CharSequence, recordedAt: AudioAnchor? = null): Boolean {
    if (edits.any { !text.isValidUtf16(maxOf(0, it.start - 1), minOf(text.length, it.end + 1)) }) {
      edits.clear()
      return false
    }
    for (edit in edits) {
      val old = editor.page.value
      val start = if (old.getOrNull(edit.start)?.isLowSurrogate() == true) edit.start - 1 else edit.start
      val end = edit.start + edit.before
      val extra = if (old.getOrNull(end)?.isLowSurrogate() == true) 1 else 0
      editor.replace(start, end + extra, text.substring(start, edit.end + extra), recordedAt)
    }
    edits.clear()
    return true
  }
}
