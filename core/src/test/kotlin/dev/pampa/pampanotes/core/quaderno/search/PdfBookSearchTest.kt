package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfBookSearchTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val cache get() = File(folder.root, "index")
  private val pdf = Asset("a".repeat(64), 100, "application/pdf")
  private val onlyPdf = setOf(SearchFieldKind.PDF)
  private val onlyText = setOf(SearchFieldKind.TEXT)

  private fun book(size: Int, id: String = "n", first: String = "appunti"): NotebookDocument {
    val pages = List(size) { i ->
      NotePage(id = "p$i", text = if (i == 0) PageText(first) else PageText(), pdf = PdfBackground(pdf, i))
    }
    return NotebookDocument(info = NoteInfo(id = id, title = "Dispensa"), pages = pages, paginated = true, revision = 1)
      .also { it.validate() }
  }

  private fun pages(count: Int) = (0 until count).associate { i ->
    pdfCacheKey(pdf.sha256, i) to ("pagina $i " + "x".repeat(2_000) + " fine-$i-termine")
  }

  @Test fun fiveHundredPagesStaySearchableAtTheLastWordInEitherReader() {
    val doc = book(500)
    fun check(index: NotebookSearchIndex) {
      val result = index.search("fine-499-termine")
      val found = result.noteHits.singleOrNull()
      assertFalse(result.incomplete)
      assertEquals("p499", found?.pageId)
      assertEquals(499, found?.pageIndex)
      assertEquals(2_012, found?.matchStart)
      assertEquals(SearchFieldKind.PDF, found?.field)
      val position = requireNotNull(found?.position)
      val page = requireNotNull(index.cachedPdfText(pdf.sha256, 499))
      assertEquals(SearchSource.Pdf("p499", pdfCacheKey(pdf.sha256, 499)), position.source)
      assertTrue(position.addressesPdf(doc, "p499"))
      assertTrue(position.appliesTo(doc, page))
      assertFalse(position.appliesTo(doc, "altro"))
      assertFalse(position.appliesTo(doc.copy(missingMedia = setOf(pdf.sha256)), page))
      assertFalse(position.appliesTo(doc.copy(info = doc.info.copy(locked = true)), page))
      val shuffled = index.search("fine-499-termine fine-498-termine", fields = onlyPdf)
      assertEquals("p498", shuffled.noteHits.single().pageId)
      assertTrue(index.search("fine-499-termine", fields = onlyText).isEmpty)
      assertTrue(index.search("fine-499-termine", allowedNote = { false }).isEmpty)
    }
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(doc, pages(500))
      check(index)
    }
    NotebookSearchIndex(cache).use { check(it) }
  }

  @Test fun aLongPdfDoesNotDisplaceTheEndOfANoteOrTheTranscript() {
    val body = "m".repeat(199_996) + "lega"
    val voice = RecordingVersion("v", "s".repeat(199_995) + "ambra", "sintetico")
    val record = Recording("r", parts = emptyList(), versions = listOf(voice), currentVersion = voice.id)
    val doc = book(100, first = body).copy(recordings = listOf(record))
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      for (i in 99 downTo 0) {
        assertTrue(index.populatePdfText("n", 1, i, "p$i", pdf, i, "a".repeat(2_000) + " marcatore-$i",
          persist = false))
      }
      index.flush()
    }
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      val result = index.search("ambra")
      assertFalse(result.incomplete)
      assertEquals("r", result.transcriptHits.single().recordingId)
      val words = index.search("marcatore-99 lega")
      assertEquals(SearchFieldKind.TEXT, words.noteHits.single().field)
      assertEquals(199_996, words.noteHits.single().matchStart)
      assertTrue(index.search("marcatore-99 ambra").isEmpty)
    }
  }

  @Test fun disjointPdfTermsShareNoTextWithVoiceAndStillRespectSearchRanking() {
    val doc = book(300, first = "pagina fine-299-termine. Solo il corpo ha il nome optico.")
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc, pages(300))
      assertEquals("p0", index.search("fine-299-termine").noteHits.single().pageId)
      assertEquals("p299", index.search("fine-299-termine", fields = onlyPdf).noteHits.single().pageId)
      assertEquals("p0", index.search("fine-298-termine optico").noteHits.single().pageId)
      assertTrue(index.search("pagina", fields = setOf(SearchFieldKind.TRANSCRIPT)).isEmpty)
      assertEquals("p0", index.search("pagina", fields = onlyPdf).noteHits.single().pageId)
    }
  }

  @Test fun aPageSharedBetweenCopiesKeepsItsOwnIdentityAndCanBeEmpty() {
    val base = book(3)
    val other = base.copy(info = base.info.copy(id = "m"), pages = base.pages.reversed())
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(base, pages(3))
      index.upsert(other)
      assertEquals(mapOf("n" to 0, "m" to 2), index.search("fine-0-termine").noteHits.associate { it.noteId to it.pageIndex })
      assertTrue(index.populatePdfText("m", 1, 2, "p0", pdf, 0, ""))
      assertTrue(index.search("fine-0-termine").isEmpty)
      assertFalse(index.search("pagina").incomplete)
      index.remove("m")
      assertNotNull(index.cachedPdfText(pdf.sha256, 2))
      index.remove("n")
      assertNull(index.cachedPdfText(pdf.sha256, 2))
    }
  }

  @Test fun addingOrReplacingAPageDuringTheScanCannotPublishAnOutdatedHit() {
    val doc = book(240)
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc, pages(240))
      var checks = 0
      val result = index.search("fine-239-termine", checkCancelled = {
        if (++checks == 4) index.populatePdfText("n", 1, 239, "p239", pdf, 239, "aggiornato")
      })
      assertTrue(checks >= 4)
      assertTrue(result.isEmpty)
      assertEquals("p239", index.search("aggiornato").noteHits.single().pageId)
      var work = 0
      assertThrows(CancellationException::class.java) {
        index.search("x mancante", checkCancelled = { if (++work >= 8) throw CancellationException() })
      }
    }
  }

  @Test fun perPageClippingAndUnavailablePagesStillSignalPartialResults() {
    val doc = book(3)
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(doc, mapOf(pdfCacheKey(pdf.sha256, 0) to ("x".repeat(65_534) + "👩‍🔬")))
      assertTrue(index.search("👩").isEmpty)
      assertTrue(index.search("fisica", fields = onlyPdf).incomplete)
      assertFalse(index.search("fisica", fields = onlyText).incomplete)
      assertTrue(index.populatePdfText("n", 1, 1, "p1", pdf, 1, "  \r\n"))
      assertTrue(index.populatePdfText("n", 1, 2, "p2", pdf, 2, "Caffe\u0300\u00a0e ﬁsica 🇮🇹 🇮"))
      assertTrue(index.search("caffe e fisica").incomplete)
      assertTrue(index.populatePdfText("n", 1, 0, "p0", pdf, 0, ""))
      val hit = index.search("caffe e fisica")
      assertFalse(hit.incomplete)
      assertEquals("p2", hit.noteHits.single().pageId)
      assertEquals(0, hit.noteHits.single().matchStart)
      assertEquals(20, index.search("🇮").noteHits.single().matchStart)
    }
  }

  @Test fun eachPageUsedByAnAndMatchKeepsItsOwnIdentityThroughReordering() {
    val doc = book(2)
    val words = mapOf(pdfCacheKey(pdf.sha256, 0) to "caffe e luce", pdfCacheKey(pdf.sha256, 1) to "quarzo")
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(doc, words)
      val place = requireNotNull(index.search("quarzo caffe").noteHits.single().position)
      val moved = doc.copy(revision = 2, pages = doc.pages.reversed())
      assertTrue(place.appliesTo(moved, "caffe e luce"))
      val changed = doc.pages[1].copy(pdf = PdfBackground(pdf, 2))
      assertFalse(place.appliesTo(doc.copy(pages = listOf(doc.pages[0], changed)), "caffe e luce"))
      val samePage = requireNotNull(index.search("luce caffe").noteHits.single().position)
      assertTrue(samePage.appliesTo(moved, "caffe e luce"))
      assertFalse(samePage.appliesTo(doc, "caffe e mare"))
      val written = requireNotNull(index.search("appunti quarzo").noteHits.single().position)
      assertTrue(written.appliesTo(moved))
      assertFalse(written.appliesTo(doc.copy(pages = listOf(doc.pages[0], changed))))
    }
  }

  @Test fun foldedLigatureAndAccentHaveTheSameRangeInTheIndexAndReader() {
    val doc = book(1)
    NotebookSearchIndex(cache).use { index ->
      for (suffix in listOf("", " poi prof")) {
        val text = "proﬁ\u0301lo" + suffix
        index.upsert(doc, mapOf(pdfCacheKey(pdf.sha256, 0) to text))
        val expected = SearchText.findRange(SearchText.compile(text), "prof")
        val response = index.search("prof")
        val hit = response.noteHits.singleOrNull()
        assertEquals(expected?.first, hit?.matchStart)
        assertEquals(expected?.let { it.last + 1 }, hit?.matchEnd)
        if (hit != null) assertTrue(requireNotNull(hit.position).appliesTo(doc, text))
      }
      for (ligature in listOf("ﬀ", "ﬁ", "ﬂ", "ﬃ", "ﬄ", "℡", "ﬆ")) {
        for (marks in listOf("", "\u0301", "\u0301\u0308")) {
          val original = "pro" + ligature + marks + " poi fine"
          val compiled = SearchText.compile(original)
          for (i in compiled.value.indices) for (j in i + 1..compiled.value.length) {
            val term = compiled.value.substring(i, j)
            if (term.trim() != term) continue
            val wanted = SearchText.findRange(compiled, term)
            var found: IntRange? = null
            SearchText.scanMatches(original, term, {}) { first, end -> found = first until end; false }
            assertEquals(original + " / " + term, wanted, found)
          }
        }
      }
    }
  }

  @Test fun anAlreadySeenTermMustNotHideABetterLaterPhrase() {
    val note = book(4)
    val terms = listOf("luce", "fibra", "luce sulla fibra", "La luce ﬁbra che attraversa il prisma")
    val keys = terms.mapIndexed { i, t -> pdfCacheKey(pdf.sha256, i) to t }.toMap()
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(note, keys)
      assertEquals("p3", index.search("luce fibra").noteHits.single().pageId)
      val local = index.search("fibra luce").noteHits.single()
      assertEquals("p2", local.pageId)
      val place = requireNotNull(local.position)
      assertFalse(place.hasOtherPdfTerms)
      assertTrue(place.appliesTo(note.copy(pages = listOf(note.pages[2]), revision = 2), terms[2]))
      assertEquals("p0", index.search("luce").noteHits.single().pageId)
      assertTrue(index.search("luce lontano").isEmpty)
    }
  }

  @Test fun lazyPagesSelectTheSamePhraseOrBestAndMatchAsAnExhaustiveReader() {
    val random = kotlin.random.Random(3711)
    val terms = listOf("luce", "onda", "caffè", "ﬁbra", "proﬁ\u0301lo", "cafe\u0301", "é", "x", "漢字",
      "👩‍🔬", "👩", "🇮🇹", "🇮", "carta", "energia", "moto", "prof", "foglio", "…", "Δ")
    val texts = List(19) { List(14) { terms.random(random) }.joinToString(if (it % 2 == 0) "  " else "\r\n") }
    val raw = book(27)
    val document = raw.copy(pages = raw.pages.mapIndexed { i, page ->
      page.copy(pdf = PdfBackground(pdf, i % texts.size))
    })
    val mapped = texts.mapIndexed { i, value -> pdfCacheKey(pdf.sha256, i) to value }.toMap()
    val exhaustive = texts.map { SearchText.compile(it) }
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { it.upsert(document, mapped) }
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      repeat(240) {
        val phrase = List(random.nextInt(1, 5)) { terms.random(random) }.joinToString(" ")
        val term = SearchText.normalizeQuery(phrase)
        val words = SearchText.queryWords(term)
        val exact = exhaustive.indexOfFirst { SearchText.findRange(it, term) != null }
        val matches = exhaustive.map { page -> words.filter { SearchText.findRange(page, it) != null } }
        val expected = when {
          exact >= 0 -> exact
          words.size == 1 || !matches.flatten().containsAll(words) -> null
          else -> matches.indices.maxBy { matches[it].size }
        }
        val hit = index.search(phrase, fields = onlyPdf).noteHits.singleOrNull()
        assertEquals(phrase, expected, hit?.pageIndex)
        if (expected != null) {
          val page = exhaustive[expected]
          val selected = if (exact >= 0) SearchText.findRange(page, term)
            else words.mapNotNull { SearchText.findRange(page, it) }.minBy { it.first }
          assertEquals(phrase, requireNotNull(selected).first, hit?.matchStart)
          assertEquals(phrase, selected.last + 1, hit?.matchEnd)
          assertTrue(phrase, requireNotNull(hit?.position).appliesTo(document, texts[expected]))
        }
      }
    }
  }
}
