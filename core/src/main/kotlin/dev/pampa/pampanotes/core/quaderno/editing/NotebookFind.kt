package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.core.quaderno.text.continuesText
import dev.pampa.pampanotes.core.quaderno.timeline.SpokenMoments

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
  /** The rest of the words, on the next pages of the same text. */
  val rests: List<Rest> = emptyList(),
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
      rests.any { rest -> rest.source.figures.any { it.offset < rest.end } || rest.source.tables.any { it.offset < rest.end } }

  private fun Int.compareToRange(start: Int, end: Int): Int = when {
    this < start -> -1
    this >= end -> 1
    else -> 0
  }

  val snippet: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
    val body = cell?.let { place ->
      source.tables.firstOrNull { it.id == place.tableId }?.rows?.getOrNull(place.row)?.getOrNull(place.column)
    } ?: source.value
    // Up to the end of the last page: what follows the words is there.
    val whole = if (rests.isEmpty()) body else body + rests.joinToString("") { it.source.value }
    val last = rests.lastOrNull()
    SearchText.buildSnippet(whole, start, if (last == null) end else whole.length - last.source.value.length + last.end,
      radiusBefore = 18, radiusAfter = 28).text
  }
}

/** N5 · Costruisce un [TextMatch] da un intervallo UTF-16 validato di questa pagina (es. salto da ricerca globale). */
fun NotePage.textMatchAt(pageIndex: Int, start: Int, end: Int): TextMatch? {
  if (pageIndex < 0 || start < 0 || end <= start || end > text.value.length) return null
  return TextMatch(id, pageIndex, start, end, text)
}

/** As [textMatchAt], also for a word which ends on the next page of the same text. */
fun NotebookDocument.textMatchAt(pageIndex: Int, start: Int, end: Int): TextMatch? {
  val page = pages.getOrNull(pageIndex) ?: return null
  val length = page.text.value.length
  if (end <= length) return page.textMatchAt(pageIndex, start, end)
  if (start !in 0 until length) return null
  var last = pageIndex
  while (last < pages.lastIndex && pages[last + 1].continuesText(pages[last])) last++
  val run = pages.subList(pageIndex, last + 1)
  if (run.sumOf { it.text.value.length } < end) return null
  return TextMatch(page.id, pageIndex, start, length, page.text, rests = run.rests(1, end - length, pageIndex))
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

/** Something which was said: where it is written in the transcript which is in use, and when it is heard. */
class HeardMatch(
  val recording: Recording, val version: RecordingVersion, val start: Int, val end: Int,
  /** Null when nobody knows when it was said, or it has been cut away. */
  val at: AudioAnchor?,
) {
  val snippet: String by lazy(LazyThreadSafetyMode.PUBLICATION) { SearchText.buildSnippet(version.text, start, end, radiusBefore = 40, radiusAfter = 60).text }
}

class HeardMatches(val matches: List<HeardMatch>, val truncated: Boolean)

/** What was said in the recordings of the note, in the order in which they are, with the same rules as [findTyped]. */
fun NotebookDocument.findHeard(
  query: String,
  limit: Int = 300,
  momentsOf: (RecordingVersion) -> SpokenMoments = ::SpokenMoments,
  checkCancelled: () -> Unit = {},
): HeardMatches {
  if (query.isBlank() || query.length > SearchText.MAX_QUERY_LENGTH) return HeardMatches(emptyList(), query.isNotBlank())
  val term = SearchText.normalizeQuery(query).takeIf { it.length >= 2 }
  val found = ArrayList<HeardMatch>()
  for (recording in recordings) {
    checkCancelled()
    val version = recording.versions.firstOrNull { it.id == recording.currentVersion } ?: continue
    val ranges = version.text.occurrences(query, term, limit - found.size + 1, checkCancelled)
    if (ranges.isEmpty()) continue
    val moments = momentsOf(version)
    ranges.mapTo(found) { (range, _) ->
      HeardMatch(recording, version, range.first, range.last + 1, recording.heardAt(moments, range.first))
    }
    if (found.size > limit) return HeardMatches(found.take(limit), truncated = true)
  }
  return HeardMatches(found, truncated = false)
}

/** The moment of the word at [offset], if it can still be heard. */
fun Recording.heardAt(moments: SpokenMoments, offset: Int): AudioAnchor? =
  moments.at(offset)?.takeIf { moment -> parts.any { it.id == moment.partId && moment.startMs < it.effectiveEndMs && moment.endMs > it.effectiveStartMs } }

private fun NotebookDocument.collectTyped(
  query: String, term: String?, limit: Int, checkCancelled: () -> Unit,
): MatchSet {
  val results = ArrayList<TextMatch>()
  var first = 0
  while (first < pages.size) {
    checkCancelled()
    // One text can go through more pages: some words can begin on one and end on another.
    var end = first + 1
    while (end < pages.size && pages[end].continuesText(pages[end - 1])) end++
    val run = pages.subList(first, end)
    val whole = if (run.size == 1) run[0].text.value else buildString(run.sumOf { it.text.value.length }) { run.forEach { append(it.text.value) } }
    // One more than what fits says that there are others.
    val room = limit - results.size + 1
    val words = whole.occurrences(query, term, room, checkCancelled)
    var word = 0
    var begins = 0
    for ((i, page) in run.withIndex()) {
      checkCancelled()
      val text = page.text
      val ends = begins + text.value.length
      val here = ArrayList<Pair<Int, TextMatch>>()
      while (word < words.size && words[word].first.first < ends) {
        val (range, exact) = words[word++]
        here += range.first - begins to TextMatch(page.id, first + i, range.first - begins, minOf(range.last + 1, ends) - begins, text,
          checkedByFind = true, exact = exact, rests = run.rests(i + 1, range.last + 1 - ends, first))
      }
      begins = ends
      for (table in text.tables) table.rows.forEachIndexed { row, cells ->
        cells.forEachIndexed { column, value ->
          if (here.size < 2 * room) for ((range, exact) in value.occurrences(query, term, room, checkCancelled)) {
            here += table.offset to TextMatch(page.id, first + i, range.first, range.last + 1, text, checkedByFind = true,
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
    first = end
  }
  return MatchSet(results, false)
}

/** Where the last [length] characters of some words are, from the page [from] of these on. The first one is page [index] of the note. */
private fun List<NotePage>.rests(from: Int, length: Int, index: Int): List<TextMatch.Rest> {
  if (length <= 0) return emptyList()
  val rests = ArrayList<TextMatch.Rest>(1)
  var left = length
  var i = from
  while (left > 0) {
    val page = this[i]
    val part = minOf(left, page.text.value.length)
    if (part > 0) rests += TextMatch.Rest(page.id, index + i, part, page.text)
    left -= part
    i++
  }
  return rests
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
