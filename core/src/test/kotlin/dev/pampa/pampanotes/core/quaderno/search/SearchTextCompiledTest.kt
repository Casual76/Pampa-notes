package dev.pampa.pampanotes.core.quaderno.search

import java.util.regex.Pattern
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SearchTextCompiledTest {
  private fun find(original: String, query: String) =
    SearchText.findRange(SearchText.compile(original), SearchText.normalizeQuery(query))

  @Test fun keepsDenseOffsetsForEditorAndPdfAndMatchesPartsOfLigatures() {
    val source = "  A\u00A0\u202Fﬁe\u0301\u0300🌍\uFFFC"
    val dense = SearchText.normalizeWithMap(source)
    assertEquals("a fie🌍 ", dense.value)
    assertArrayEquals(intArrayOf(2, 3, 5, 5, 6, 9, 9, 11), dense.starts)
    assertArrayEquals(intArrayOf(3, 4, 6, 6, 9, 11, 11, 12), dense.ends)
    assertEquals(dense.value, SearchText.compile(source).value)
    assertEquals(5..5, find(source, "f"))
    assertEquals(5..5, find(source, "i"))
    assertEquals(6..8, find(source, "é"))
    assertEquals(9..10, find(source, "🌍"))
    assertEquals(2..10, find(source, "A fiè🌍"))
    assertEquals(0..6, find("gravità gravita", "gravita"))
    assertEquals(0..10, find("corso\u00A0di\u202Fﬂu", "corso di flu"))
    assertNull(find("a", ""))
    assertNull(find("", "a"))
    assertNull(find("\u0301  ", "á"))
  }

  @Test fun rejectsBothPartialEndsAndContinuesThroughOverlappingCandidates() {
    for ((whole, part) in listOf(
      "👩‍🔬" to "👩", "👩‍🔬" to "🔬", "👍🏽" to "👍", "👍🏽" to "🏽",
      "🇮🇹" to "🇮", "🇮🇹" to "🇹", "कि" to "क", "1\uFE0F\u20E3" to "1",
      "👩🏽‍🚀" to "👩🏽", "👩🏽‍🚀" to "🚀",
    )) {
      assertNull("$whole / $part", find(whole, part))
      assertEquals(whole.indices, find(whole, whole))
      val later = "$whole\n$part"
      assertEquals(whole.length + 1 until later.length, find(later, part))
    }
    assertNull(find("👍🏽 🏽", "🏽"))
    assertEquals(5..8, find("👩‍🔬🔬🔬", "🔬🔬"))
    assertEquals(4..7, find("🇮🇹🇫🇷", "🇫🇷"))
    assertEquals(4..5, find("🇮🇹🇮", "🇮"))
    assertNull(find("🇮🇹🇫🇷", "🇹🇫"))
    assertEquals(0..1, find("e\u0301 e", "e"))
    assertEquals(0..1, find("❤\uFE0F", "❤"))
  }

  @Test fun highlightsAndSnippetEdgesUseOriginalGraphemes() {
    val source = "👩‍🔬caffe\u0300🇮🇹"
    val range = requireNotNull(find(source, "caffe"))
    assertEquals(5..10, range)
    val snippet = SearchText.buildSnippet(source, range.first, range.last + 1, radiusBefore = 3, radiusAfter = 2)
    assertEquals("…caffe\u0300…", snippet.text)
    assertEquals("caffe\u0300", snippet.text.substring(snippet.highlightStart, snippet.highlightEnd))
    val boundaries = setOf(0, 5, 6, 7, 8, 9, 11, 15)
    for (offset in -1..source.length + 1) {
      assertEquals("offset=$offset", offset in boundaries, SearchText.isGraphemeBoundary(source, offset))
    }
    assertFalse(SearchText.isGraphemeBoundary("a\r\nb", 2))
    assertEquals("…X…", SearchText.buildSnippet("a\u0301Xb\u0301", 2, 3, 1, 1).text)
  }

  @Test fun crossesOldCutWithCombiningMarksAndLongSpaceRuns() {
    val first = 65_531
    val phrase = "caffe\u0300" + " ".repeat(1200) + "\uFFFCﬁnale"
    val source = "x".repeat(first) + phrase + "ò".repeat(131_000) + "quercia"
    val compiled = SearchText.compile(source)
    assertEquals(first until first + 6, SearchText.findRange(compiled, "caffe"))
    assertEquals(first until first + phrase.length, SearchText.findRange(compiled, "caffe finale"))
    assertEquals(source.length - 7 until source.length, SearchText.findRange(compiled, "quercia"))
    val query = "x".repeat(511) + "c"
    assertEquals(first - 511..first, SearchText.findRange(compiled, query))
  }

  @Test fun storesOnlyOffsetChangesForProseAndNeverMoreThanTwoIntsPerUnit() {
    val page = "È già sera. ".repeat(6000)
    assertEquals(0, SearchText.compile(page).offsets.storageInts)
    assertEquals(2, SearchText.compile("  $page").offsets.storageInts)
    assertEquals(2, SearchText.compile("e\u0301$page").offsets.storageInts)
    val dense = SearchText.compile("👩‍🔬".repeat(4096))
    assertEquals(2 * dense.value.length, dense.offsets.storageInts)
  }

  @Test fun comparesAllEndpointsAndFirstValidMatchAgainstDenseMap() {
    val random = Random(83913)
    val alphabet = listOf(
      "z", "A", "È", "㍿", "ﬃ", "ﬁ", "ß", "\u0300", "\u0301", " ", "\t", "\r\n",
      "\u00A0", "\u202F", "\uFFFC", "🌍", "👩‍🔬", "👍🏿", "🇮", "🇹", "कि", "가", "界",
    )
    val grapheme = Pattern.compile("\\X")
    fun checkMapping(source: String) {
      val dense = SearchText.normalizeWithMap(source)
      val compiled = SearchText.compile(source)
      val text = dense.value
      assertEquals(text, compiled.value)
      assertTrue(compiled.offsets.storageInts <= text.length * 2)
      val legal = BooleanArray(source.length + 1)
      legal[0] = true
      val matcher = grapheme.matcher(source)
      while (matcher.find()) legal[matcher.end()] = true
      for (i in text.indices) {
        val start = dense.starts[i]
        val end = dense.ends[i]
        assertEquals(if (legal[start]) start else -1, compiled.offsets[2 * i])
        assertEquals(if (legal[end]) end else -1, compiled.offsets[2 * i + 1])
      }
      if (text.isEmpty()) return
      repeat(12) {
        val pos = random.nextInt(text.length)
        val term = text.substring(pos, minOf(text.length, pos + random.nextInt(1, 9)))
        var expected: IntRange? = null
        for (i in 0..text.length - term.length) {
          if (!text.startsWith(term, i)) continue
          val start = dense.starts[i]
          val end = dense.ends[i + term.length - 1]
          if (legal[start] && legal[end]) {
            expected = start until end
            break
          }
        }
        assertEquals(expected, SearchText.findRange(compiled, term))
      }
    }
    for (token in listOf("x", "ﬁ", "ﬃ", "👩‍🔬", "🌍", "e\u0301", "\uFDFA", "a  ")) {
      checkMapping(token.repeat(513) + "\u0301a")
    }
    repeat(200) {
      checkMapping(buildString { repeat(random.nextInt(80)) { append(alphabet.random(random)) } })
    }
  }
}
