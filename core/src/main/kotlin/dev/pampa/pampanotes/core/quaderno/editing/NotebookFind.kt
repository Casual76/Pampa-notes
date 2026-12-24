package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.core.quaderno.text.continuesText

class TextMatch internal constructor(
  val pageId: String,
  val index: Int,
  val start: Int,
  val end: Int,
  val source: PageText,
  internal val checkedByFind: Boolean = false,
  /** In a table: [start] and [end] count in the text of this cell. */
  val cell: Cell? = null,
  /** Written as it was asked for. Without it the word differs in an accent: «papà» for «papa». */
  val exact: Boolean = true,
  /** The rest of the words, at the beginning of the next page. */
  val below: Rest? = null,
) {
  /** From the beginning of page [index] up to [end]. */
  class Rest(val pageId: String, val index: Int, val end: Int, val source: PageText)

  /** Row and column from zero. */
  data class Cell(val tableId: String, val row: Int, val column: Int)

  // An LF can carry a whole table or the link between a photograph and its line.
  // Search can normalize it to a space. Keep the hit available for navigation.
  val crossesBlock: Boolean get() = cell != null ||
    source.figures.binarySearch { it.offset.compareToRange(start, end) } >= 0 ||
      source.tables.binarySearch { it.offset.compareToRange(start, end) } >= 0 ||
      below != null && (below.source.figures.any { it.offset < below.end } || below.source.tables.any { it.offset < below.end })

  private fun Int.compareToRange(start: Int, end: Int): Int = when {
    this < start -> -1
    this >= end -> 1
    else -> 0
  }

  val snippet: String get() {
    val body = cell?.let { place ->
      source.tables.firstOrNull { it.id == place.tableId }?.rows?.getOrNull(place.row)?.getOrNull(place.column)
    } ?: source.value
    if (below == null) return SearchText.buildSnippet(body, start, end, radiusBefore = 18, radiusAfter = 28).text
    return SearchText.buildSnippet(body + below.source.value, start, body.length + below.end, radiusBefore = 18, radiusAfter = 28).text
  }
}

/** N5 · Costruisce un [TextMatch] da un intervallo UTF-16 validato di questa pagina (es. salto da ricerca globale). */
fun NotePage.textMatchAt(pageIndex: Int, start: Int, end: Int): TextMatch? {
  if (pageIndex < 0 || start < 0 || end <= start || end > text.value.length) return null
  return TextMatch(id, pageIndex, start, end, text)
}

class MatchSet(val matches: List<TextMatch>, val truncated: Boolean)

/**
 * What was typed on the pages and in their tables, in the order of reading. A word is found however it is written: with
 * and without accents on the same page. [TextMatch.exact] tells the two apart, because replacing is another matter.
 */
fun NotebookDocument.findTyped(query: String, limit: Int = 500, checkCancelled: () -> Unit = {}): MatchSet {
  require(limit in 1..500)
  if (query.length > SearchText.MAX_QUERY_LENGTH) return MatchSet(emptyList(), truncated = true)
  if (query.isEmpty()) return MatchSet(emptyList(), false)
  val term = SearchText.normalizeQuery(query)
  // Who writes a line break, or two spaces, is looking for exactly those.
  val loose = term.length >= 2 && '\n' !in query && "  " !in query
  val found = collectTyped(query, term.takeIf { loose }, limit, checkCancelled)
  if (found.matches.isNotEmpty() || loose || term.length < 2) return found
  // M9 · Ripiego senza accenti e con gli spazi raccolti, come nella ricerca N5.
  return collectTyped(query, term, limit, checkCancelled)
}

private fun NotebookDocument.collectTyped(
  query: String, term: String?, limit: Int, checkCancelled: () -> Unit,
): MatchSet {
  val results = ArrayList<TextMatch>()
  // How much of this page is the end of words which were found from the page before.
  var taken = 0
  for ((index, page) in pages.withIndex()) {
    checkCancelled()
    val text = page.text
    val here = ArrayList<Pair<Int, TextMatch>>()
    val before = taken
    taken = 0
    // One more than what fits says that there are others.
    val room = limit - results.size + 1
    for ((range, exact) in text.value.occurrences(query, term, room, checkCancelled)) {
      if (range.first < before) continue
      here += range.first to TextMatch(page.id, index, range.first, range.last + 1, text, checkedByFind = true, exact = exact)
    }
    val next = pages.getOrNull(index + 1)?.takeIf { it.continuesText(page) && it.text.value.isNotEmpty() }
    if (next != null && text.value.isNotEmpty() && here.size < room) {
      // One text on two pages: some words can begin on this one and end on the other. They are few letters around the cut.
      val around = query.length * 4 + 64
      val from = maxOf(text.value.length - around, here.lastOrNull()?.second?.end ?: 0, before).let { if (text.value.getOrNull(it)?.isLowSurrogate() == true) it + 1 else it }
      val to = minOf(around, next.text.value.length).let { if (next.text.value.getOrNull(it)?.isLowSurrogate() == true) it + 1 else it }
      val cut = text.value.length - from
      val across = (text.value.substring(from) + next.text.value.substring(0, to)).occurrences(query, term, 500, checkCancelled)
        .firstOrNull { (range, _) -> range.first < cut && range.last >= cut }
      if (across != null) {
        val (range, exact) = across
        taken = range.last + 1 - cut
        here += from + range.first to TextMatch(page.id, index, from + range.first, text.value.length, text, checkedByFind = true, exact = exact,
          below = TextMatch.Rest(next.id, index + 1, taken, next.text))
      }
    }
    for (table in text.tables) table.rows.forEachIndexed { row, cells ->
      cells.forEachIndexed { column, value ->
        if (here.size < 2 * room) for ((range, exact) in value.occurrences(query, term, room, checkCancelled)) {
          here += table.offset to TextMatch(page.id, index, range.first, range.last + 1, text, checkedByFind = true,
            cell = TextMatch.Cell(table.id, row, column), exact = exact)
        }
      }
    }
    // Stable: the cells of a table stay in their order, at the place of the table.
    if (text.tables.isNotEmpty()) here.sortBy { it.first }
    for ((_, match) in here) {
      if (results.size == limit) return MatchSet(results, true)
      results += match
    }
  }
  return MatchSet(results, false)
}

/** [query] as it is and, when [term] is given, however it is accented: one range for each word, from the first. */
private fun String.occurrences(
  query: String, term: String?, limit: Int, checkCancelled: () -> Unit,
): List<Pair<IntRange, Boolean>> {
  if (isEmpty()) return emptyList()
  val found = ArrayList<Pair<IntRange, Boolean>>()
  val left = SearchText.Graphemes(this)
  val right = SearchText.Graphemes(this)
  var cursor = 0
  while (cursor < length && found.size < limit) {
    checkCancelled()
    val start = indexOf(query, cursor, ignoreCase = true)
    if (start < 0) break
    val end = start + query.length
    if (left.isBoundary(start) && right.isBoundary(end)) {
      found += (start until end) to true
      cursor = end
    } else cursor = start + 1
  }
  if (term == null) return found
  val apart = found.map { it.first }.notTouching()
  var count = 0
  SearchText.scanMatches(this, term, checkCancelled, taken = { start, end -> !apart(start until end) }) { start, end ->
    found += (start until end) to false
    ++count < limit
  }
  found.sortBy { it.first.first }
  return found.take(limit)
}

/**
 * For ranges which arrive in order of position: true when one touches none of these, also in order. What is written as it
 * was asked comes before what resembles it: «ana» in «ànana» is the second one, not «àna».
 */
fun List<IntRange>.notTouching(): (IntRange) -> Boolean {
  var next = 0
  return { range ->
    while (next < size && this[next].last < range.first) next++
    next == size || this[next].first > range.last
  }
}
