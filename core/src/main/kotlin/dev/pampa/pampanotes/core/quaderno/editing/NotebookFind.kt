package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import java.text.BreakIterator
import java.util.Locale

class TextMatch internal constructor(
  val pageId: String,
  val index: Int,
  val start: Int,
  val end: Int,
  val source: PageText,
) {
  val snippet: String get() {
    val body = source.value
    val left = (start - 18).coerceAtLeast(0)
    val right = (end + 28).coerceAtMost(body.length)
    return body.substring(left, right).trimStart { it.isLowSurrogate() }.trimEnd { it.isHighSurrogate() }
      .replace('\n', ' ')
  }
}

/** N5 · Costruisce un [TextMatch] da un intervallo UTF-16 validato di questa pagina (es. salto da ricerca globale). */
fun NotePage.textMatchAt(pageIndex: Int, start: Int, end: Int): TextMatch? {
  if (pageIndex < 0 || start < 0 || end <= start || end > text.value.length) return null
  return TextMatch(id, pageIndex, start, end, text)
}

class MatchSet(val matches: List<TextMatch>, val truncated: Boolean)

fun NotebookDocument.findTyped(query: String, limit: Int = 500, checkCancelled: () -> Unit = {}): MatchSet {
  require(limit in 1..500 && query.length <= 512)
  if (query.isEmpty()) return MatchSet(emptyList(), false)
  val results = ArrayList<TextMatch>()
  for ((index, page) in pages.withIndex()) {
    checkCancelled()
    val body = page.text.value
    val boundaries by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(body) } }
    var cursor = 0
    while (cursor < body.length) {
      checkCancelled()
      val start = body.indexOf(query, cursor, ignoreCase = true)
      if (start < 0) break
      val end = start + query.length
      if (boundaries.isBoundary(start) && boundaries.isBoundary(end)) {
        if (results.size == limit) return MatchSet(results, true)
        results.add(TextMatch(page.id, index, start, end, page.text))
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
    val normalized = SearchText.normalizeWithMap(body)
    val normVal = normalized.value
    val boundaries by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(body) } }
    var cursor = 0
    while (cursor < normVal.length) {
      checkCancelled()
      val hit = normVal.indexOf(normQuery, cursor)
      if (hit < 0) break
      val endIdx = hit + normQuery.length - 1
      val origStart = normalized.starts[hit]
      val origEnd = normalized.ends[endIdx]
      if (origStart < origEnd && origEnd <= body.length &&
        boundaries.isBoundary(origStart) && boundaries.isBoundary(origEnd)
      ) {
        if (results.size == limit) return MatchSet(results, true)
        results.add(TextMatch(page.id, index, origStart, origEnd, page.text))
      }
      cursor = hit + normQuery.length
    }
  }
  return MatchSet(results, false)
}
