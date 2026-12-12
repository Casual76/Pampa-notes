package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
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
  return MatchSet(results, false)
}
