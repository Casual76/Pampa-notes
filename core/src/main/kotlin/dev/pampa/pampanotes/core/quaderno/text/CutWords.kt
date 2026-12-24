package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor

/** Words which were cut and are not in the note any more: they were in [before] from [start] to [end], and [after] is what was left of it. */
class CutWords(val start: Int, end: Int, val before: PageText, val after: PageText) {
  /** As they were, with the minute in which they were written. */
  val words: PageText = before.clipboardSlice(start, end)
  internal val above = before.value.substring(maxOf(0, start - NEAR), start)
  internal val below = before.value.substring(end, minOf(before.value.length, end + NEAR))
}

/** How long each voice of the note is, also the one which is being recorded: a link to anything else would not lead anywhere. */
fun NotebookDocument.voiceLengths(): Map<String, Long> =
  recordings.flatMap { it.parts }.associateTo(hashMapOf()) { it.id to it.durationMs }.also { all -> draft?.let { all[it.partId] = Long.MAX_VALUE / 2 } }

/** The link in a voice which is as long as [length], or null when there is nothing to listen to there. A moment past the end is still its end. */
internal fun AudioAnchor.within(length: Long?): AudioAnchor? = when {
  length == null -> null
  endMs <= length -> this
  length == 0L || startMs > length && startMs - length > 250L -> null
  else -> copy(startMs = startMs.coerceAtMost(length), endMs = length)
}

/** The links which still have their voice. */
fun List<TextAnchor>.within(lengths: Map<String, Long>): List<TextAnchor> = mapNotNull { link ->
  val audio = link.audio.within(lengths[link.audio.partId]) ?: return@mapNotNull null
  if (audio === link.audio) link else link.copy(audio = audio)
}

/** One after the other as they are read: a text which goes on is whole, and the end of a page is not the beginning of a word of the next one. */
private fun NotebookDocument.wholeText() = buildString {
  for ((i, page) in pages.withIndex()) {
    if (i > 0 && !page.continuesText(pages[i - 1])) append('\n')
    append(page.text.value)
  }
}

/** How many times these words are in the note, in its title and in its tables too: as words, and not as a part of a longer one. */
fun NotebookDocument.holds(words: PageText): Int {
  val value = words.value.trim()
  fun String.times(): Int {
    var n = 0
    var at = if (value.isEmpty()) -1 else indexOf(value)
    while (at >= 0) {
      val end = at + value.length
      val inside = at > 0 && value.first().isLetterOrDigit() && this[at - 1].isLetterOrDigit() ||
        end < length && value.last().isLetterOrDigit() && this[end].isLetterOrDigit()
      if (!inside) n++
      at = indexOf(value, if (inside) at + 1 else end)
    }
    return n
  }
  return info.title.times() + wholeText().times() +
    pages.sumOf { page -> page.text.tables.sumOf { table -> table.rows.sumOf { row -> row.sumOf { it.times() } } } } +
    words.tables.sumOf { table -> pages.sumOf { page -> page.text.tables.count { it.rows == table.rows } } }
}

/** The cut has been undone: the page is as it was, or the words are between the same ones. */
internal fun NotebookDocument.hasBack(cut: CutWords): Boolean = pages.any { it.text == cut.before } ||
  (cut.above + cut.below).isNotBlank() && cut.words.value.isNotBlank() && cut.above + cut.words.value + cut.below in wholeText()

/** Which page has the words around [cut] now: a text goes through its pages, also in the meantime. */
internal fun NotebookDocument.pageFor(cut: CutWords, id: String, shown: Int): Int {
  val there = pages.indexOfFirst { it.id == id }
  val near = cut.above + cut.below
  if (there >= 0 && (pages[there].text == cut.after || near.isBlank() || near in pages[there].text.value)) return there
  return pages.indexOfFirst { near.isNotBlank() && near in it.text.value }.takeIf { it >= 0 } ?: there.takeIf { it >= 0 } ?: shown
}

/** The page with [cut] where it was, or where the words around it are now. At the end of the page when they are not there either. */
internal fun NotePage.withWordsBack(cut: CutWords, lengths: Map<String, Long>): NotePage? {
  // A voice can have been taken away in the meantime: a link to it would not let the note be saved.
  if (text == cut.after) return copy(text = cut.before.copy(anchors = cut.before.anchors.within(lengths)))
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
