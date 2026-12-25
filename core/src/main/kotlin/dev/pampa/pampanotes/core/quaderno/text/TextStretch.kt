package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.search.SearchText

/**
 * D79 · Words chosen in a text which goes through more pages, counted from the beginning of its first page, [text]. Where the pages are
 * cut says nothing about them: when the lines go to another page they are still the same words.
 */
data class TextStretch(val text: String, val start: Int, val end: Int) {
  init { require(start in 0..end) }
}

/** Some characters of the page [index] of a note. */
data class StretchPart(val index: Int, val start: Int, val end: Int)

/** The pages of the text which goes through page [index], the first and the last. */
fun NotebookDocument.pagesOfText(index: Int): IntRange {
  var first = index
  var last = index
  while (first > 0 && pages[first].continuesText(pages[first - 1])) first--
  while (last < pages.lastIndex && pages[last + 1].continuesText(pages[last])) last++
  return first..last
}

/** Where the character [offset] of page [index] is in its whole text. */
fun NotebookDocument.offsetInText(index: Int, offset: Int): Int =
  (pagesOfText(index).first until index).sumOf { pages[it].text.value.length } + offset

fun NotebookDocument.lengthOfText(index: Int): Int = pagesOfText(index).sumOf { pages[it].text.value.length }

/** What of [stretch] is on each page, from the first to the last. Empty when that text is not there, or is shorter. */
fun NotebookDocument.partsOf(stretch: TextStretch): List<StretchPart> {
  val first = pages.indexOfFirst { it.id == stretch.text }
  if (first < 0 || first > 0 && pages[first].continuesText(pages[first - 1])) return emptyList()
  val parts = ArrayList<StretchPart>()
  var begins = 0
  for (i in pagesOfText(first)) {
    val ends = begins + pages[i].text.value.length
    if (stretch.start < ends && stretch.end > begins) parts += StretchPart(i, maxOf(0, stretch.start - begins), minOf(ends, stretch.end) - begins)
    begins = ends
  }
  return if (stretch.end > begins) emptyList() else parts
}

/** The page and the place in it of a character of the whole text. Between two pages it is at the beginning of the second one. */
fun NotebookDocument.placeInText(text: String, offset: Int): Pair<Int, Int>? {
  val first = pages.indexOfFirst { it.id == text }
  if (first < 0) return null
  val range = pagesOfText(first)
  var left = offset
  for (i in range) {
    val length = pages[i].text.value.length
    if (left < length || i == range.last && left == length) return i to left
    left -= length
  }
  return null
}

/** The pages which a stretch touches as one text, [whole], in which it goes from [start] to [end]. [lengths]: how much of it is on each page. */
internal class StretchText(val parts: List<StretchPart>, val whole: PageText, val lengths: List<Int>) {
  val start get() = parts.first().start
  val end get() = lengths.dropLast(1).sum() + parts.last().end

  /** [now] is [whole] after a change between [start] and [end]: what is on each page of it. All that is new is on the first one. */
  fun cutAgain(now: PageText): List<PageText> {
    val grown = now.value.length - whole.value.length
    val same = now.value == whole.value
    var was = 0
    return now.cutIn(lengths.dropLast(1).map { length ->
      was += length
      if (same || was <= start) was else end + grown
    })
  }
}

/** Null when it is not there, or is too much for one text. */
internal fun NotebookDocument.textOf(stretch: TextStretch): StretchText? {
  val parts = partsOf(stretch).ifEmpty { return null }
  val texts = (parts.first().index..parts.last().index).map { pages[it].text }
  return if (texts.canBeOne()) StretchText(parts, texts.joined(), texts.map { it.value.length }) else null
}

/** The same words as if they had been cut: [CutWords.after] is what they leave. */
fun NotebookDocument.cutOf(stretch: TextStretch): CutWords? = textOf(stretch)?.let { text ->
  CutWords(text.start, text.end, text.whole, PageTextEditor(text.whole).run { replace(text.start, text.end, ""); page })
}

/** How the text of the page where [stretch] begins would be after a [change] to those words. */
fun NotebookDocument.textAfter(stretch: TextStretch, change: PageTextEditor.() -> Unit): PageText? = textOf(stretch)?.let { text ->
  text.cutAgain(PageTextEditor(text.whole).apply { select(text.start, text.end); change() }.page).first()
}

/** The words of [stretch] as they are copied, with their look. A photo is not one of them. */
fun NotebookDocument.wordsOf(stretch: TextStretch): PageText? = textOf(stretch)?.let { it.whole.clipboardSlice(it.start, it.end) }

/**
 * The words of page [index] as one looks for them: a word which is cut by the end of the page is whole, with its letters which are on
 * the next one. «ING-INF/05» can go to a new line after its hyphen, and it is still one word.
 */
fun NotebookDocument.wordsOfPage(index: Int): String {
  val value = pages[index].text.value
  var at = index + 1
  if (value.isEmpty() || value.last().endsAWord() || pages.getOrNull(at)?.continuesText(pages[index]) != true) return value
  return buildString {
    append(value)
    while (length < value.length + LONGEST_WORD && at < pages.size && pages[at].continuesText(pages[at - 1])) {
      val rest = pages[at].text.value.takeWhile { !it.endsAWord() }.take(value.length + LONGEST_WORD - length)
      append(if (rest.lastOrNull()?.isHighSurrogate() == true) rest.dropLast(1) else rest)
      if (rest.length < pages[at].text.value.length) break
      at++
    }
  }
}

private fun Char.endsAWord() = SearchText.isSearchSpace(code)

private const val LONGEST_WORD = 256
