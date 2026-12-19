package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.DataOutputStream
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LongSearchTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val cache get() = File(folder.root, "search")
  private val textField = setOf(SearchFieldKind.TEXT)
  private val voiceField = setOf(SearchFieldKind.TRANSCRIPT)

  private fun note(body: String, voice: String = "", id: String = "n", revision: Long = 1L): NotebookDocument {
    val recording = Recording(id = "r", parts = emptyList(), currentVersion = "v",
      versions = listOf(RecordingVersion(id = "v", text = voice, model = "test")))
    return NotebookDocument(
      info = NoteInfo(id = id, title = "Lezione", folderId = "studio"), revision = revision,
      pages = listOf(NotePage(id = "p", text = PageText(body))),
      recordings = if (voice.isEmpty()) emptyList() else listOf(recording),
    )
  }

  @Test fun phrasesAcrossTheOldLimitAndAtTheEndsOfBothFieldsSurviveReopening() {
    val body = "a".repeat(65_532) + "giada azzurra " + "漢".repeat(134_398) + " caffe\u0300 lunare"
    val voice = "b".repeat(65_533) + "onda sonora " + "c".repeat(134_401) + " rifrazione violetto"
    val doc = note(body, voice)
    val index = NotebookSearchIndex(cache)
    index.upsert(doc)
    fun check(reader: NotebookSearchIndex) {
      for (phrase in listOf("giada azzurra", "caffè lunare")) {
        val result = reader.search(phrase)
        assertFalse(result.incomplete)
        assertTrue(result.transcriptHits.isEmpty())
        val hit = result.noteHits.single()
        assertEquals("p", hit.pageId)
        val actual = if (phrase.startsWith("giada")) phrase else "caffe\u0300 lunare"
        assertEquals(body.indexOf(actual), hit.matchStart)
        assertEquals(body.indexOf(actual) + actual.length, hit.matchEnd)
        assertEquals(actual, hit.snippet.run { text.substring(highlightStart, highlightEnd) })
      }
      for (phrase in listOf("onda sonora", "rifrazione violetto")) {
        val r = reader.search(phrase)
        assertFalse(r.incomplete)
        assertTrue(r.noteHits.isEmpty())
        assertEquals("r", r.transcriptHits.single().recordingId)
        assertTrue(reader.search(phrase, writtenOnly = true).isEmpty)
      }
    }
    check(index)
    index.close()
    NotebookSearchIndex(cache).use { check(it) }
  }

  @Test fun anEditOnlyInTheLastParagraphUpdatesTheIndexAndTheCopyOnDisk() {
    val start = "pagina ".repeat(20_000)
    NotebookSearchIndex(cache).use { index ->
      index.upsert(note(start + "smeraldo"))
      val writes = index.persistCount
      index.upsert(note(start + "mirtillo", revision = 2))
      assertTrue(index.persistCount > writes)
      assertTrue(index.search("smeraldo").isEmpty)
    }
    NotebookSearchIndex(cache).use { index ->
      assertEquals(start.length, index.search("mirtillo").noteHits.single().matchStart)
      assertTrue(index.search("smeraldo").isEmpty)
    }
  }

  @Test fun coverageWarningHonoursTheFieldScopeAndAuthorizationEvenWithNoTrigramHit() {
    val doc = note("riassunto", "v".repeat(530_000) + " arcobaleno")
    NotebookSearchIndex(cache).use { it.upsert(doc) }
    NotebookSearchIndex(cache).use { index ->
      val none = index.search("arcobaleno")
      assertTrue(none.isEmpty)
      assertTrue(none.incomplete)
      assertTrue(index.search("riassunto").incomplete)
      assertTrue(index.search("arcobaleno", fields = voiceField).incomplete)
      assertFalse(index.search("arcobaleno", fields = textField).incomplete)
      assertFalse(index.search("arcobaleno", writtenOnly = true).incomplete)
      assertFalse(index.search("arcobaleno", allowedNote = { false }).incomplete)
      assertFalse(index.search("arcobaleno", folderScope = setOf("altro")).incomplete)
      index.upsert(doc.copy(info = doc.info.copy(locked = true), revision = 2))
      assertFalse(index.search("arcobaleno").incomplete)
      assertTrue(index.search("riassunto").isEmpty)
    }
  }

  @Test fun anOversizedFirstPageCannotConsumeTheFollowingPagesOrTheRecording() {
    val first = note("a".repeat(510_000), "ambra")
    val doc = first.copy(pages = first.pages + NotePage(text = PageText("fanalino ".repeat(1500))))
    val index = NotebookSearchIndex(cache)
    index.upsert(doc)
    assertTrue(index.search("fanalino").incomplete)
    assertEquals(1, index.search("fanalino").noteHits.single().pageIndex)
    assertEquals("r", index.search("ambra").transcriptHits.single().recordingId)
    assertFalse(index.search("ambra", fields = voiceField).incomplete)
    assertTrue(index.search("zaffiro", fields = textField).incomplete)
    val clipped = NotebookSearchExtractor.extract(doc)!!
    assertTrue(clipped.segments.sumOf { it.text.length } <= NotebookSearchExtractor.MAX_DOC_CHARS)
    index.close()
  }

  @Test fun exactBudgetAndOneMoreCharacterDifferAfterAnIncrementalUpdate() {
    val fits = "a".repeat(NotebookSearchExtractor.MAX_DOC_CHARS - "Lezione".length)
    NotebookSearchIndex(cache).use { index ->
      index.upsert(note(fits))
      assertFalse(index.search("unicum").incomplete)
      index.upsert(note(fits + "x", revision = 2))
      assertTrue(index.search("unicum").incomplete)
    }
    NotebookSearchIndex(cache).use { index ->
      assertTrue(index.search("unicum").incomplete)
      index.upsert(note(fits, revision = 3))
    }
    NotebookSearchIndex(cache).use { assertFalse(it.search("unicum").incomplete) }
  }

  @Test fun aCompletelySkippedFieldIsNotSilentlyLostAtTheSegmentLimit() {
    val many = note("testo", "frase finale").copy(
      pages = List(4096) { NotePage(id = "p$it", text = PageText("uno")) })
    NotebookSearchIndex(cache).use { index ->
      index.upsert(many)
      assertTrue(index.search("frase finale", fields = voiceField).incomplete)
      assertFalse(index.search("lezione", fields = setOf(SearchFieldKind.TITLE)).incomplete)
    }
  }

  @Test fun theOlderCacheCannotKeepARecentlySavedNotePermanentlyTruncated() {
    val store = NotebookStore(folder.newFolder("books"))
    val doc = store.save(note("a".repeat(180_000) + " orizzonte", revision = 0))
    check(cache.mkdir())
    // Valid old cache at the very same revision, with only the original 65,536-unit prefix.
    DataOutputStream(File(cache, "index-v2.bin").outputStream()).use { out ->
      fun text(s: String) {
        val bytes = s.toByteArray()
        out.writeInt(bytes.size)
        out.write(bytes)
      }
      out.writeInt(0x504E5349)
      out.writeInt(2)
      out.writeInt(1)
      text(doc.info.id)
      out.writeLong(doc.revision)
      text(doc.info.folderId)
      out.writeLong(doc.info.updatedAt)
      text(DocumentKind.NOTE)
      out.writeInt(0)
      out.writeInt(0)
      out.writeInt(1)
      out.writeByte(SearchFieldKind.TEXT.ordinal)
      text(doc.pages.first().text.value.take(65_536))
      out.writeInt(0)
      text("p")
      out.writeInt(-1)
      out.writeLong(-1L)
    }
    NotebookSearchIndex(cache).use { index ->
      assertEquals(0, index.sync(store).unreadable)
      assertEquals("n", index.search("orizzonte").noteHits.single().noteId)
      assertEquals(doc, store.load("n"))
    }
  }

  @Test fun pdfTextCoverageIsScopedAndCanRecover() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    val doc = note("pagina").copy(pages = listOf(NotePage(id = "p", pdf = PdfBackground(pdf, 0))))
    val onlyPdf = setOf(SearchFieldKind.PDF)
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      assertTrue(index.search("fotone", fields = onlyPdf).incomplete)
      assertFalse(index.search("fotone", fields = textField).incomplete)
      assertTrue(index.populatePdfText("n", 1, 0, "p", pdf, 0, "a".repeat(65_536) + " fotone"))
    }
    NotebookSearchIndex(cache).use { index ->
      assertTrue(index.search("fotone", fields = onlyPdf).incomplete)
      index.populatePdfText("n", 1, 0, "p", pdf, 0, "a".repeat(65_536))
      assertFalse(index.search("fotone", fields = onlyPdf).incomplete)
      index.populatePdfText("n", 1, 0, "p", pdf, 0, "il fotone")
      val found = index.search("fotone")
      assertFalse(found.incomplete)
      assertEquals("p", found.noteHits.single().pageId)
    }
  }

  @Test fun exactAndMultiWordSearchSkipPartialEmojiAndReachAWholeOccurrenceLater() {
    val body = "👩\u200d🔬 Fisica, poi 👩 e 🇮🇹 prova 🇮. caffe\u0300"
    val doc = note(body)
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      for (term in listOf("👩", "🇮")) {
        val expected = body.lastIndexOf(term)
        val found = index.search(term).noteHits.single()
        assertEquals(expected, found.matchStart)
        assertEquals(expected + term.length, found.matchEnd)
        assertEquals(listOf(expected), doc.findTyped(term).matches.map { it.start })
      }
      val combined = index.search("caffe").noteHits.single()
      assertEquals(body.length, combined.matchEnd)
      assertEquals("caffe\u0300", combined.snippet.run { text.substring(highlightStart, highlightEnd) })
      assertTrue(index.search("🔬 Fisica").isEmpty)
      assertTrue(index.search("prova 🇹").isEmpty)
    }
  }

  @Test fun falseTrigramCandidatesCantCreateHitsAndReplacingTheSlotCannotHideRealOnes() {
    val random = kotlin.random.Random(476)
    val raw = buildString {
      repeat(92_000) { append(('a'.code + random.nextInt(26)).toChar()) }
    }
    NotebookSearchIndex(cache).use { index ->
      index.upsert(note(raw + " ⚑ chiamata"))
      index.upsert(note("appunti di laboratorio sulla marcatura", id = "other"))
      for (term in listOf(raw.takeLast(26), "chiamata", "marcatura", "termine che manca", "invisibile", "solo qui")) {
        val ids = index.search(term).allNoteIds()
        val expected = when (term) {
          "marcatura" -> setOf("other")
          "chiamata", raw.takeLast(26) -> setOf("n")
          else -> emptySet()
        }
        assertEquals(term, expected, ids)
      }
      index.upsert(note("altra pagina", revision = 2))
      assertTrue(index.search(raw.takeLast(26)).isEmpty)
      assertEquals(setOf("n"), index.search("altra pagina").allNoteIds())
      assertEquals(setOf("other"), index.search("marcatura").allNoteIds())
    }
  }

  @Test fun populatingOneCopyOfAPdfCannotHideAnotherCopyStillWaitingForItsText() {
    val store = NotebookStore(folder.newFolder("books"))
    val file = folder.newFile("pagina.pdf").apply { writeText("%PDF-1.4\n%%EOF\n") }
    val pdf = Asset(dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(file), file.length(), "application/pdf")
    val docs = listOf("centro", "copia").map { id ->
      store.save(note("", id = id, revision = 0).copy(
        pages = listOf(NotePage(id = "p-$id", pdf = PdfBackground(pdf, 0))), paginated = true,
      ), mapOf(pdf.sha256 to file))
    }
    NotebookSearchIndex(cache).use { index ->
      val request = index.sync(store)
      assertEquals(2, request.pendingPdfPages.size)
      val first = request.pendingPdfPages.first()
      assertTrue(index.populatePdfText(first.noteId, first.revision, first.pageIndex, first.pageId, pdf, 0, "termometro"))
      val partial = index.search("termometro")
      assertEquals(setOf(first.noteId), partial.allNoteIds())
      assertTrue(partial.incomplete)
    }
    NotebookSearchIndex(cache).use { index ->
      assertTrue(index.sync(store).pendingPdfPages.isEmpty())
      val all = index.search("termometro")
      assertFalse(all.incomplete)
      assertEquals(docs.map { it.info.id }.toSet(), all.allNoteIds())
    }
  }

  @Test fun aLongFieldAndASeparatePdfPageBothKeepTheirFullCoverage() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    val doc = note("a".repeat(510_000)).let {
      it.copy(pages = it.pages + NotePage(id = "pdf", pdf = PdfBackground(pdf, 0)))
    }
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      index.populatePdfText("n", 1, 1, "pdf", pdf, 0, "b".repeat(60_000) + " monocolo")
      assertEquals("pdf", index.search("monocolo").noteHits.single().pageId)
      assertFalse(index.search("termine", fields = textField).incomplete)
      assertFalse(index.search("termine", fields = setOf(SearchFieldKind.PDF)).incomplete)
    }
  }

  @Test fun anEmptyReservationLeavesTheUsualBudgetForLaterPages() {
    val filled = "b".repeat(65_536)
    val pages = listOf(NotePage(text = PageText(" ".repeat(65_536) + "alfa"))) +
      List(7) { NotePage(text = PageText(filled)) } +
      NotePage(text = PageText("smeraldo"))
    val doc = note("").copy(paginated = true, pages = pages)
    doc.validate()
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      val match = index.search("smeraldo", fields = textField)
      assertEquals(pages.last().id, match.noteHits.singleOrNull()?.pageId)
      assertTrue(match.incomplete)
    }
  }

  @Test fun aLongGapKeepsTheOriginalHitButDoesNotTurnTheExcerptIntoAPage() {
    val body = "a" + " ".repeat(199_998) + "b"
    val hit = NotebookSearchIndex(cache).use { index ->
      index.upsert(note(body))
      index.search("a b").noteHits.single()
    }
    assertEquals(0, hit.matchStart)
    assertEquals(body.length, hit.matchEnd)
    assertEquals("a b", hit.snippet.run { text.substring(highlightStart, highlightEnd) })
  }

  @Test fun aSnippetInFindDoesNotStartMidEmoji() {
    val body = "👩‍🔬" + "x".repeat(16) + "caffe"
    val snippet = note(body).findTyped("caffe").matches.single().snippet
    assertFalse(snippet.startsWith("🔬"))
    assertTrue(snippet.endsWith("caffe"))
  }

  @Test fun clippingPdfTextAtItsLimitCannotCreateAMatchForPartOfAGrapheme() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    val doc = note("").copy(pages = listOf(NotePage(id = "p", pdf = PdfBackground(pdf, 0))))
    val raw = "m".repeat(65_534) + "👩‍🔬"
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      assertTrue(index.populatePdfText("n", 1, 0, "p", pdf, 0, raw))
      assertTrue(index.search("👩").isEmpty)
    }
    NotebookSearchIndex(cache).use { index ->
      assertEquals(65_534, index.cachedPdfText(pdf.sha256, 0)?.length)
      assertTrue(index.search("👩").isEmpty)
      assertTrue(index.search("👩").incomplete)
    }
  }

  @Test fun anOversizeTermCannotMatchADifferentEmojiOrCauseFindToThrow() {
    val prefix = "x".repeat(511)
    val query = prefix + "👩"
    val doc = note(prefix + "👨")
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      assertTrue(index.search(query).isEmpty)
      assertEquals("n", index.search(prefix).noteHits.single().noteId)
    }
    assertTrue(doc.findTyped(query).matches.isEmpty())
  }

  @Test fun anAlreadyCancelledColdMissDoesNotStartLoadingTheCache() {
    NotebookSearchIndex(cache).use { it.upsert(note("漢".repeat(200_000))) }
    NotebookSearchIndex(cache).use { index ->
      assertThrows(java.util.concurrent.CancellationException::class.java) {
        index.search("assente", checkCancelled = { throw java.util.concurrent.CancellationException() })
      }
      assertEquals("n", index.search("漢").noteHits.single().noteId)
    }
  }

  @Test fun aPdfArrivingLastPreservesTheSameTextTailAsAnExtractionWithTheAssetReady() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    val fields = listOf(" ".repeat(110_000) + "a", "b".repeat(90_000) + "corallo") + List(5) { "f".repeat(65_536) }
    val doc = note("").copy(paginated = true, pages = fields.mapIndexed { i, text ->
      NotePage(id = "p$i", text = PageText(text), pdf = if (i == 0) PdfBackground(pdf, 0) else null)
    })
    doc.validate()
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc)
      assertTrue(index.populatePdfText("n", 1, 0, "p0", pdf, 0, "y".repeat(65_536)))
      val first = index.search("corallo")
      index.upsert(doc.copy(revision = 2))
      assertEquals(setOf("n"), index.search("corallo").allNoteIds())
      assertEquals(setOf("n"), first.allNoteIds())
    }
  }

  @Test fun aPrefixWithNoSearchableSymbolsDoesNotCostTheLastPage() {
    for (filler in listOf(" ", "\uFFFC", "\u0301")) {
      val fields = listOf(filler.repeat(65_536) + "alfa") + List(7) { "a".repeat(65_536) } + "smeraldo"
      val doc = note("").copy(paginated = true, pages = fields.map { NotePage(text = PageText(it)) })
      val extracted = requireNotNull(NotebookSearchExtractor.extract(doc))
      assertEquals("smeraldo", extracted.segments.last().text)
      assertTrue(SearchFieldKind.TEXT in extracted.partialFields)
    }
  }
}
