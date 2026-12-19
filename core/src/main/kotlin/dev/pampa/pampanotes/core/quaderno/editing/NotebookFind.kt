package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.search.SearchText

class TextMatch internal constructor(
  val pageId: String,
  val index: Int,
  val start: Int,
  val end: Int,
  val source: PageText,
  internal val checkedByFind: Boolean = false,
) {
  // An LF can carry a whole table or the link between a photograph and its line.
  // Search can normalize it to a space. Keep the hit available for navigation.
  val crossesBlock: Boolean get() =
    source.figures.binarySearch { it.offset.compareToRange(start, end) } >= 0 ||
      source.tables.binarySearch { it.offset.compareToRange(start, end) } >= 0

  private fun Int.compareToRange(start: Int, end: Int): Int = when {
    this < start -> -1
    this >= end -> 1
    else -> 0
  }

  val snippet: String get() {
    val body = source.value
    return SearchText.buildSnippet(body, start, end, radiusBefore = 18, radiusAfter = 28).text
  }
}

/** N5 · Costruisce un [TextMatch] da un intervallo UTF-16 validato di questa pagina (es. salto da ricerca globale). */
fun NotePage.textMatchAt(pageIndex: Int, start: Int, end: Int): TextMatch? {
  if (pageIndex < 0 || start < 0 || end <= start || end > text.value.length) return null
  return TextMatch(id, pageIndex, start, end, text)
}

class MatchSet(val matches: List<TextMatch>, val truncated: Boolean)

fun NotebookDocument.findTyped(query: String, limit: Int = 500, checkCancelled: () -> Unit = {}): MatchSet {
  require(limit in 1..500)
  if (query.length > SearchText.MAX_QUERY_LENGTH) return MatchSet(emptyList(), truncated = true)
  if (query.isEmpty()) return MatchSet(emptyList(), false)
  val results = ArrayList<TextMatch>()
  for ((index, page) in pages.withIndex()) {
    checkCancelled()
    val body = page.text.value
    val left = SearchText.Graphemes(body)
    val right = SearchText.Graphemes(body)
    var cursor = 0
    while (cursor < body.length) {
      checkCancelled()
      val start = body.indexOf(query, cursor, ignoreCase = true)
      if (start < 0) break
      val end = start + query.length
      if (left.isBoundary(start) && right.isBoundary(end)) {
        if (results.size == limit) return MatchSet(results, true)
        results.add(TextMatch(page.id, index, start, end, page.text, checkedByFind = true))
        cursor = end
      } else cursor = start + 1
    }
  }
  if (results.isNotEmpty()) return MatchSet(results, false)
  // M9 · Ripiego senza accenti (es. «gravita» trova «gravità» anche dentro Trova dopo un salto dalla ricerca N5).
  // Richiede almeno 2 caratteri e rispetta i confini di grafema per non spezzare sequenze combinanti (es. «e» in «e\u0301»).
  val normQuery = SearchText.normalizeQuery(query)
  if (normQuery.length < 2) return MatchSet(emptyList(), false)
  for ((index, page) in pages.withIndex()) {
    checkCancelled()
    val body = page.text.value
    if (body.isEmpty()) continue
    val finished = SearchText.scanMatches(body, normQuery, checkCancelled) { start, end ->
      if (results.size == limit) return@scanMatches false
      results.add(TextMatch(page.id, index, start, end, page.text, checkedByFind = true))
      true
    }
    if (!finished) return MatchSet(results, true)
  }
  return MatchSet(results, false)
}
