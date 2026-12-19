package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SearchWindowTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val cache get() = File(folder.root, "search")
  private fun note(text: String = "canarino", id: String = "n", revision: Long = 1) =
    NotebookDocument(info = NoteInfo(id = id, title = "Lezione", createdAt = 12),
      pages = listOf(NotePage(id = "p", text = PageText(text))), revision = revision)

  @Test fun removingACandidateDuringPermissionCheckRetiresItsResultAndCoverage() {
    NotebookSearchIndex(cache).use { index ->
      index.upsert(note("canarino" + "x".repeat(520_000)))
      val result = index.search("canarino", allowedNote = { id -> index.remove(id); true })
      assertTrue(result.isEmpty)
      assertFalse(result.incomplete)
    }
  }

  @Test fun aClearDuringSyncDiscardsTheOldCatalog() {
    val store = NotebookStore(folder.newFolder())
    store.save(note(revision = 0))
    NotebookSearchIndex(cache).use { index ->
      index.sync(store, allowed = { index.clear(); true })
      assertEquals(0, index.indexedCount())
      assertTrue(index.search("canarino").isEmpty)
    }
  }

  @Test fun cancellingASyncAfterRevocationCannotRestoreTheOldSnapshotOnRestart() {
    val store = NotebookStore(folder.newFolder())
    val saved = store.save(note(revision = 0))
    NotebookSearchIndex(cache).use { index ->
      index.upsert(saved)
      store.save(saved.copy(info = saved.info.copy(locked = true)))
      store.save(note(text = "altro", id = "other", revision = 0))
      var catalogRead = false
      assertThrows(CancellationException::class.java) {
        index.sync(store, allowed = { catalogRead = true; true }, checkCancelled = {
          if (catalogRead) throw CancellationException()
        })
      }
      assertTrue(index.search("canarino").isEmpty)
      NotebookSearchIndex(cache).use { fresh -> assertTrue(fresh.search("canarino").isEmpty) }
    }
  }

  @Test fun noResidentBodiesStillFindTheSamePhrasesAfterAnUpdateAndAReopen() {
    val indexDir = folder.newFolder()
    val pages = List(7) { i ->
      val value = when (i % 3) {
        0 -> "Résumé Δ \uFFFC ".repeat(1_200)
        1 -> "👩‍🔬🇮🇹".repeat(4_000)
        else -> "luce ".repeat(4_000)
      }
      note(value + "caffe\u0300 di ieri $i", "s$i")
    }
    val terms = listOf("luce", "caffè", "caffe di ieri 5", "resume", "ieri caffe", "👩", "👩‍🔬", "🇮🇹", "assente")
    fun compare(large: NotebookSearchIndex, small: NotebookSearchIndex) {
      for (term in terms) assertEquals(term, large.search(term), small.search(term))
      assertEquals(0L, small.retainedTextBytes)
      assertTrue(cache.listFiles()!!.none { it.extension == "tmp" })
    }
    NotebookSearchIndex(indexDir).use { large ->
      NotebookSearchIndex(cache, maxResidentBytes = 0).use { small ->
        for (page in pages) {
          large.upsert(page, persist = false)
          small.upsert(page, persist = false)
        }
        compare(large, small)
        for (reader in listOf(large, small)) {
          reader.upsert(note("Quarzo", "s3", 2), persist = false)
          reader.upsert(pages[4].copy(revision = 2, info = pages[4].info.copy(pinned = true)), persist = false)
          reader.remove("s2")
          reader.flush()
        }
        compare(large, small)
      }
      NotebookSearchIndex(cache, maxResidentBytes = 0).use { small ->
        compare(large, small)
        assertEquals("s3", small.search("quarzo").noteHits.single().noteId)
        small.clear()
        assertTrue(small.search("quarzo").isEmpty)
        small.upsert(note("nuovo"))
        assertEquals("n", small.search("nuovo").noteHits.single().noteId)
      }
    }
  }

  @Test fun allPdfPagesCanStayOutsideTheHeapAndAreReleasedWithTheLastOwner() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    val doc = note("").copy(paginated = true, pages = List(20) { i ->
      NotePage(id = "p$i", pdf = PdfBackground(pdf, i))
    })
    val body = "moto ".repeat(250)
    NotebookSearchIndex(cache, maxResidentBytes = 128).use { index ->
      index.upsert(doc)
      for (page in doc.pages.indices.reversed()) {
        assertTrue(index.populatePdfText("n", 1, page, "p$page", pdf, page, body + "punto-$page", persist = false))
      }
      assertTrue(index.retainedTextBytes <= 128)
      index.flush()
    }
    NotebookSearchIndex(cache, maxResidentBytes = 128).use { index ->
      assertEquals("p19", index.search("punto-19").noteHits.single().pageId)
      assertFalse(index.search("punto-20").incomplete)
      assertEquals(body + "punto-1", index.cachedPdfText(pdf.sha256, 1))
      assertTrue(index.retainedTextBytes <= 128)
      index.upsert(doc.copy(revision = 2, info = doc.info.copy(locked = true)))
      assertNull(index.cachedPdfText(pdf.sha256, 1))
      assertEquals(0L, index.retainedTextBytes)
    }
    NotebookSearchIndex(cache).use { index ->
      assertNull(index.cachedPdfText(pdf.sha256, 19))
      assertTrue(index.search("punto-19").isEmpty)
    }
  }

  @Test fun aFullScratchDirectoryReportsIncompleteUntilTheNextSyncCanReadThePn() {
    val store = NotebookStore(folder.newFolder())
    store.save(note(revision = 0))
    cache.writeText("occupied")
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.sync(store)
      assertTrue(index.search("canarino").incomplete)
      assertTrue(index.search("canarino").isEmpty)
      assertTrue(cache.delete())
      assertTrue(cache.mkdir())
      index.sync(store)
      val found = index.search("canarino")
      assertFalse(found.incomplete)
      assertEquals("n", found.noteHits.single().noteId)
    }
  }

  @Test fun extremeExpansionHasAnExplicitLimitAndCannotInvalidateTheOtherPage() {
    val note = note("").copy(paginated = true, pages = listOf(
      NotePage(id = "a", text = PageText("\uFDFA".repeat(160_000))),
      NotePage(id = "b", text = PageText("quarzo")),
    ))
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { it.upsert(note) }
    NotebookSearchIndex(cache, maxResidentBytes = 0).use {
      val match = it.search("quarzo")
      assertEquals("b", match.noteHits.single().pageId)
      assertTrue(match.incomplete)
      assertEquals("a", it.search("\uFDFA").noteHits.single().pageId)
    }
  }

  private fun NotebookSearchIndex.temporary(): java.io.RandomAccessFile {
    val spool = NotebookSearchIndex::class.java.getDeclaredField("spool").apply {
      isAccessible = true
    }.get(this)
    return SearchSpool::class.java.getDeclaredField("file").apply {
      isAccessible = true
    }.get(spool) as java.io.RandomAccessFile
  }

  @Test fun failedWritingTheRemainingBodiesCannotUndoARemoval() {
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(note())
      index.upsert(note("altro", "m"))
      index.temporary().setLength(8_193)
      index.remove("n", minRevision = 2)
    }
    NotebookSearchIndex(cache).use { index ->
      assertTrue(index.search("canarino").isEmpty)
    }
  }

  @Test fun aBlockedCacheReplacementAfterLockMustDiscardThePreviousIndexAndPdf() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    val doc = note().copy(pages = listOf(NotePage(id = "p", text = PageText("canarino"), pdf = PdfBackground(pdf, 0))))
    NotebookSearchIndex(cache).use { index ->
      index.upsert(doc, mapOf(pdfCacheKey(pdf.sha256, 0) to "voliera"))
      for (name in listOf("index-v2.bin", "pdf-text-v2.bin")) {
        val reserved = File(cache, "$name.next")
        assertTrue(reserved.mkdir())
        reserved.resolve("busy").writeText("in uso")
      }
      index.upsert(doc.copy(revision = 2, info = doc.info.copy(locked = true)))
    }
    NotebookSearchIndex(cache).use { index ->
      assertTrue(index.search("canarino").isEmpty)
      assertNull(index.cachedPdfText(pdf.sha256, 0))
    }
  }

  @Test fun pdfCompletionDuringARecoveryCannotReplaceTheOriginalBody() {
    val file = folder.newFile("test.pdf").also { it.writeText("%PDF-1.4\n%%EOF\n") }
    val sha = java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes())
      .joinToString("") { "%02x".format(it) }
    val pdf = Asset(sha, file.length(), "application/pdf")
    val store = NotebookStore(folder.newFolder())
    val saved = store.save(note(revision = 0).copy(pages = listOf(
      NotePage(id = "p", text = PageText("lilla"), pdf = PdfBackground(pdf, 0)),
    )), mapOf(sha to file))
    cache.writeText("occupied")
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.sync(store)
      assertTrue(index.search("lilla").incomplete)
      assertTrue(cache.delete() && cache.mkdir())
      index.populatePdfText("n", saved.revision, 0, "p", pdf, 0, "pistacchio")
      index.sync(store)
    }
    NotebookSearchIndex(cache).use { index ->
      for (term in listOf("lilla", "Lezione", "pistacchio")) {
        assertEquals(term, "n", index.search(term).noteHits.singleOrNull()?.noteId)
        assertFalse(index.search(term).incomplete)
      }
    }
  }

  @Test fun theExpansionLimitMustNotShrinkEachTimeTheCacheIsWritten() {
    val body = "\uFDFA".repeat(36_500) + " zefiro " + "x".repeat(125_000)
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(note(body))
      assertEquals("n", index.search("zefiro").noteHits.single().noteId)
    }
    repeat(3) { round ->
      NotebookSearchIndex(cache, maxResidentBytes = if (round == 1) Long.MAX_VALUE else 0L).use { index ->
        val found = index.search("zefiro")
        assertTrue(found.incomplete)
        assertEquals("n", found.noteHits.singleOrNull()?.noteId)
        index.upsert(note("altro", "m$round"))
      }
    }
  }

  @Test fun unavailableOffsetsAreRecoveredBySyncOrAnOrdinaryRevision() {
    for (fromStore in listOf(true, false)) {
      val store = NotebookStore(folder.newFolder())
      val saved = store.save(note(revision = 0))
      NotebookSearchIndex(folder.newFolder(), maxResidentBytes = 0).use { index ->
        index.upsert(saved)
        index.temporary().apply { setLength(length() - 1) }
        val missing = index.search("canarino")
        assertTrue(missing.isEmpty)
        assertTrue(missing.incomplete)
        assertTrue(index.search("altro").incomplete)
        if (fromStore) index.sync(store) else index.upsert(saved.copy(revision = 2))
        val found = index.search("canarino")
        assertEquals("n", found.noteHits.singleOrNull()?.noteId)
        assertFalse(found.incomplete)
      }
    }
  }

  @Test fun replacingTheNoteDuringTheFinalPermissionCheckDropsThePreviousResult() {
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      index.upsert(note())
      var calls = 0
      val result = index.search("canarino", allowedNote = {
        if (++calls == 2) index.upsert(note("nuova", revision = 2))
        true
      })
      assertTrue(calls >= 2)
      assertTrue(result.isEmpty)
      assertEquals("n", index.search("nuova").noteHits.single().noteId)
    }
  }

  @Test fun enormousCombiningClustersCannotFillTheResultsList() {
    val body = "a" + "\u0301".repeat(199_998) + "b"
    val result = SearchText.buildSnippet(body, 0, body.length)
    assertTrue(result.text.length <= 1_028)
    assertTrue(result.text.contains("…"))
    assertFalse(result.text.contains('\u0301'))
    NotebookSearchIndex(cache, maxResidentBytes = 0).use {
      it.upsert(note(body))
      val hit = it.search("ab", limit = 1).noteHits.single()
      assertEquals(0, hit.matchStart)
      assertEquals(body.length, hit.matchEnd)
      assertEquals(result, hit.snippet)
    }
  }

  @Test fun updatingTextSharedByTwoNotesRefreshesBothCopies() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      for (id in listOf("n", "m")) {
        val page = NotePage(id = "p$id", pdf = PdfBackground(pdf, 0))
        index.upsert(note(id = id).copy(pages = listOf(page)), mapOf(pdfCacheKey(pdf.sha256, 0) to "vecchio"))
      }
      assertEquals(2, index.search("vecchio").noteHits.size)
      index.populatePdfText("n", 1, 0, "pn", pdf, 0, "nuovo")
      assertEquals(2, index.search("nuovo").noteHits.size)
      assertTrue(index.search("vecchio").isEmpty)
    }
    NotebookSearchIndex(cache).use { index ->
      assertEquals(2, index.search("nuovo").noteHits.size)
      assertTrue(index.search("vecchio").isEmpty)
    }
  }

  @Test fun refreshingOnePdfWhenThePageCacheWasLostUpdatesAllReadyCopies() {
    val pdf = Asset("a".repeat(64), 100, "application/pdf")
    val keys = (0..1).associate { pdfCacheKey(pdf.sha256, it) to if (it == 0) "vecchio" else "costante" }
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      for (id in listOf("n", "m")) {
        val pages = List(3) { NotePage(id = "p$id$it", pdf = PdfBackground(pdf, it % 2)) }
        index.upsert(note(id = id).copy(paginated = true, pages = pages), keys)
      }
    }
    assertTrue(cache.resolve("pdf-text-v2.bin").delete())
    NotebookSearchIndex(cache, maxResidentBytes = 0).use { index ->
      assertTrue(index.search("vecchio").incomplete)
      assertFalse(index.populatePdfText("n", 1, 0, "pn0", pdf, 1, "errato"))
      assertTrue(index.populatePdfText("n", 1, 0, "pn0", pdf, 0, "nuovo"))
      assertTrue(index.populatePdfText("m", 1, 1, "pm1", pdf, 1, "costante"))
      assertFalse(index.search("nuovo").incomplete)
    }
    NotebookSearchIndex(cache).use { index ->
      assertEquals(2, index.search("nuovo").noteHits.size)
      assertEquals(2, index.search("costante").noteHits.size)
      assertTrue(index.search("vecchio").isEmpty)
      assertTrue(index.search("errato").isEmpty)
    }
  }

  @Test fun previouslyBuiltIntermediateCachesAreRebuiltFromTheSavedNote() {
    val store = NotebookStore(folder.newFolder())
    val saved = store.save(note("testo attuale", revision = 0))
    val discarded = saved.copy(pages = listOf(NotePage(id = "p", text = PageText("superato"))))
    for (schema in listOf(3, 4, 5)) {
      NotebookSearchIndex(cache).use { it.upsert(discarded) }
      java.io.RandomAccessFile(cache.resolve("index-v2.bin"), "rw").use { file ->
        file.seek(4)
        file.writeInt(schema)
      }
      NotebookSearchIndex(cache).use {
        assertEquals(0, it.sync(store).unreadable)
        assertTrue(it.search("superato").isEmpty)
        assertEquals("n", it.search("attuale").noteHits.singleOrNull()?.noteId)
      }
    }
  }
}
