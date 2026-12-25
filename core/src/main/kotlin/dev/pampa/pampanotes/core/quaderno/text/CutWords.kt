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

/** How many times some words are in a note, and how many times with the same ones around. */
data class Held(val words: Int, val around: Int)

/** Asked right after the cut and later again: more than before, the words are back, because they were pasted or the cut was undone. */
fun NotebookDocument.held(cut: CutWords): Held {
  val whole = wholeText()
  // A table is not in the characters: without it, the line where it was is not what was cut.
  val around = if ((cut.above + cut.below).isBlank() || cut.words.value.isBlank() && cut.words.tables.isNotEmpty()) 0 else whole.countOf(cut.above + cut.words.value + cut.below, asWords = false)
  return Held(holds(cut.words, whole), pages.count { it.text == cut.before } + around)
}

private fun String.countOf(value: String, asWords: Boolean): Int {
  var n = 0
  var at = if (value.isEmpty()) -1 else indexOf(value)
  while (at >= 0) {
    val end = at + value.length
    // «per» is not in «operazione».
    val inside = asWords && (at > 0 && value.first().isLetterOrDigit() && this[at - 1].isLetterOrDigit() ||
      end < length && value.last().isLetterOrDigit() && this[end].isLetterOrDigit())
    if (!inside) n++
    at = indexOf(value, if (inside) at + 1 else end)
  }
  return n
}

/** In the text, in the title and in the tables too: what was cut can be pasted there as well. */
private fun NotebookDocument.holds(words: PageText, whole: String): Int {
  val value = words.value.trim()
  return info.title.countOf(value, asWords = true) + whole.countOf(value, asWords = true) +
    pages.sumOf { page -> page.text.tables.sumOf { table -> table.rows.sumOf { row -> row.sumOf { it.countOf(value, asWords = true) } } } } +
    words.tables.sumOf { table -> pages.sumOf { page -> page.text.tables.count { it.rows == table.rows } } }
}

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
