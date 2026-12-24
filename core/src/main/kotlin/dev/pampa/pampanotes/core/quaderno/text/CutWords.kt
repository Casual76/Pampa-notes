package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor

/** Words which were cut and are not in the note any more: they began at [start] of [before], and [after] is what was left of it. */
class CutWords(val start: Int, val before: PageText, val after: PageText) {
  /** As they were, with the minute in which they were written. */
  val words: PageText = before.clipboardSlice(start, start + before.value.length - after.value.length)
}

/** How long each voice of the note is, also the one which is being recorded: a link to anything else would not lead anywhere. */
fun NotebookDocument.voiceLengths(): Map<String, Long> =
  recordings.flatMap { it.parts }.associateTo(hashMapOf()) { it.id to it.durationMs }.also { all -> draft?.let { all[it.partId] = Long.MAX_VALUE / 2 } }

/** The links which still have their voice. */
fun List<TextAnchor>.within(lengths: Map<String, Long>): List<TextAnchor> = mapNotNull { link ->
  val length = lengths[link.audio.partId] ?: return@mapNotNull null
  if (link.audio.startMs > length) null
  else if (link.audio.endMs <= length) link
  else link.copy(audio = AudioAnchor(link.audio.partId, link.audio.startMs, length))
}

/** How many times these words are in the note, in its title and in its tables too. */
fun NotebookDocument.holds(words: PageText): Int {
  val value = words.value.trim()
  fun String.times(): Int {
    var n = 0
    var at = if (value.isEmpty()) -1 else indexOf(value)
    while (at >= 0) {
      n++
      at = indexOf(value, at + value.length)
    }
    return n
  }
  // One text can be on more pages, cut in the middle of the words.
  return info.title.times() + pages.joinToString("") { it.text.value }.times() +
    pages.sumOf { page -> page.text.tables.sumOf { table -> table.rows.sumOf { row -> row.sumOf { it.times() } } } } +
    words.tables.sumOf { table -> pages.sumOf { page -> page.text.tables.count { it.rows == table.rows } } }
}

private val CutWords.above get() = before.value.substring(maxOf(0, start - NEAR), start)
private val CutWords.below get() = after.value.substring(start, minOf(after.value.length, start + NEAR))

/** Which page has the words around [cut] now: a text goes through its pages, also in the meantime. */
internal fun NotebookDocument.pageFor(cut: CutWords, id: String, shown: Int): Int {
  val there = pages.indexOfFirst { it.id == id }
  val near = cut.above + cut.below
  if (there >= 0 && (pages[there].text == cut.after || near.isBlank() || near in pages[there].text.value)) return there
  return pages.indexOfFirst { near.isNotBlank() && near in it.text.value }.takeIf { it >= 0 } ?: there.takeIf { it >= 0 } ?: shown
}

/** The page with [cut] where it was, or where the words around it are now. At the end of the page when they are not there either. */
internal fun NotePage.withWordsBack(cut: CutWords, lengths: Map<String, Long>): NotePage? {
  if (text == cut.after) return copy(text = cut.before)
  val value = text.value
  val place = listOf(cut.above + cut.below to cut.above.length, cut.above to cut.above.length, cut.below to 0).firstNotNullOfOrNull { (near, at) ->
    if (near.isBlank()) null else value.indexOf(near).takeIf { it >= 0 }?.plus(at)
  }
  val editor = PageTextEditor(text)
  if (place != null) editor.select(place, place) else {
    if (value.isNotEmpty() && !value.endsWith('\n')) editor.replace(value.length, value.length, "\n")
    editor.select(editor.page.value.length, editor.page.value.length)
  }
  if (!editor.pasteMoved(cut.words.copy(anchors = cut.words.anchors.within(lengths)))) return null
  return copy(text = editor.page)
}

private const val NEAR = 24
