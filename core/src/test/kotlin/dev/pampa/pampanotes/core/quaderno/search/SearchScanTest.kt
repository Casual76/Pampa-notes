package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import java.util.concurrent.CancellationException
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SearchScanTest {
  private fun find(text: String, term: String): List<IntRange> {
    val matches = mutableListOf<IntRange>()
    assertTrue(SearchText.scanMatches(text, term, {}) { start, end ->
      matches.add(start until end)
      true
    })
    return matches
  }

  private fun expected(source: SearchText.Compiled, term: String): List<IntRange> {
    val matches = mutableListOf<IntRange>()
    var at = 0
    var nextOffset = 0
    while (true) {
      val first = source.value.indexOf(term, at)
      if (first < 0) return matches
      val start = source.offsets[2 * first]
      val end = source.offsets[2 * (first + term.length) - 1]
      if (start >= nextOffset && end > start) {
        matches.add(start until end)
        nextOffset = end
        at = first + term.length
      } else at = first + 1
    }
  }

  @Test fun rollingSearchMatchesTheLibraryAcrossUnicodeAndRepeatedPrefixes() {
    val random = Random(107)
    val terms = listOf("a", "AAA", "b", "ba", "e", "\u0301", "É", "ﬁ", "ff", "ﬀ", " ", "\r\n",
      "\u00A0", "\uFFFC", "👩", "👩‍🔬", "🇮", "🇮🇹", "👍🏿", "\uFDFA", "漢")
    repeat(220) {
      val body = buildString { repeat(random.nextInt(20, 72)) { append(terms.random(random)) } }
      val compiled = SearchText.compile(body)
      for (query in terms + listOf("aaaab", "fi", "aa", "a a", "e e", "a b", "ﬀﬁ", "aaaaa")) {
        val term = SearchText.normalizeQuery(query)
        if (term.isNotEmpty()) assertEquals("$body / $term", expected(compiled, term), find(body, term))
      }
    }
  }

  @Test fun stopAndCancellationDoNotNeedToReachTheEndOfALongPage() {
    val text = "caffè ".repeat(120_000)
    var checks = 0
    assertFalse(SearchText.scanMatches(text, "caffe", { checks++ }) { _, _ -> false })
    assertEquals(1, checks)
    assertThrows(CancellationException::class.java) {
      SearchText.scanMatches(text, "assente", { if (++checks > 3) throw CancellationException() }) { _, _ -> true }
    }
  }

  @Test fun extremelyLongCompatibilityExpansionCanStillFindTheLastAccentedWord() {
    val body = "\uFDFA".repeat(380_000) + " caffe\u0300"
    val doc = NotebookDocument(pages = listOf(NotePage(text = PageText(body))))
    doc.validate()
    val result = doc.findTyped("caffè")
    assertFalse(result.truncated)
    val term = result.matches.single()
    assertEquals("caffe\u0300", body.substring(term.start, term.end))
    assertEquals(body.length, term.end)
  }

  @Test fun anInvisibleWordInsideANonspacingClusterIsNotAShortMatch() {
    assertEquals(listOf(0 until 3), find("ab\u0300", "ab"))
    assertEquals(listOf(1 until 3), find("ﬀfa", "fa"))
    assertEquals(listOf(0 until 1), find("ﬀ", "f"))
    assertEquals(listOf(4 until 6), find("🇮🇹🇮", "🇮"))
  }
}
