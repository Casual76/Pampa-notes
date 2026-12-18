package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookSearchIndexTest {
  @get:Rule val temp = TemporaryFolder()

  private fun newStore(): NotebookStore = NotebookStore(temp.newFolder("notes"))
  private fun newIndexDir(): File = temp.newFolder("search-index")

  @Test fun benchmark500SyntheticNotesFirstResultUnder300MsAndSurvivesReopen() {
    val store = newStore()
    val indexDir = newIndexDir()
    val index = NotebookSearchIndex(indexDir)
    store.onNoteChanged = { doc -> index.upsert(doc, persist = false) }
    store.onNotePurged = { id -> index.remove(id, persist = false) }

    var targetId = ""
    var targetPageId = ""
    for (i in 0 until 500) {
      val folder = if (i % 5 == 0) "fisica" else "storia"
      val pages = if (i == 347) {
        (0 until 8).map { p ->
          val text = if (p == 6) {
            "Appunti della lezione 7: l'entropia quantistica e la gravità relativistica governano il sistema."
          } else {
            "Pagina ${p + 1} della dispensa di fisica teorica numero $i."
          }
          NotePage(text = PageText(text))
        }
      } else {
        listOf(
          NotePage(text = PageText("Appunto numero $i sul tema della materia $folder con dettagli storici e formule.")),
        )
      }
      val doc = NotebookDocument(
        info = NoteInfo(
          folderId = folder,
          title = "Lezione $i",
          tags = setOf(folder, "anno-${i % 3}"),
          updatedAt = 10_000L + i,
        ),
        pages = pages,
        paginated = pages.size > 1,
      )
      val saved = store.save(doc)
      if (i == 347) {
        targetId = saved.info.id
        targetPageId = saved.pages[6].id
      }
    }
    // Persiste una volta l'indice completo e misura una riapertura a freddo da disco + ricerca.
    val syncReport = index.sync(store)
    assertEquals(0, syncReport.unreadable)
    assertEquals(500, syncReport.indexedCount)
    index.close()

    val reopened = NotebookSearchIndex(indexDir)
    try {
      val t0 = System.nanoTime()
      val res = reopened.search("entropia quantistica")
      val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
      assertTrue("N5 richiede < 300 ms su 500 note (impiegati ${elapsedMs} ms)", elapsedMs < 300L)
      assertEquals(1, res.noteHits.size)
      val hit = res.noteHits.single()
      assertEquals(targetId, hit.noteId)
      assertEquals(SearchFieldKind.TEXT, hit.field)
      assertEquals(6, hit.pageIndex)
      assertEquals(targetPageId, hit.pageId)
      val highlighted = hit.snippet.text.substring(hit.snippet.highlightStart, hit.snippet.highlightEnd)
      assertEquals("entropia quantistica", highlighted)

      // Anche una seconda ricerca (a caldo) con accenti normalizzati trova «gravità» cercando «gravita».
      val t1 = System.nanoTime()
      val accentRes = reopened.search("gravita relativistica")
      val hotMs = (System.nanoTime() - t1) / 1_000_000L
      assertTrue("Ricerca a caldo troppo lenta: ${hotMs} ms", hotMs < 100L)
      val accentHit = accentRes.noteHits.single()
      assertEquals(targetId, accentHit.noteId)
      assertEquals("gravità relativistica", accentHit.snippet.text.substring(accentHit.snippet.highlightStart, accentHit.snippet.highlightEnd))
    } finally {
      reopened.close()
    }
  }

  @Test fun pdfPage7TextTranscriptSeparationFolderScopeAndMultiWordQueriesWork() {
    val store = newStore()
    val index = NotebookSearchIndex(newIndexDir())
    val pdfBytes = "%PDF-1.4\n%%EOF\n".toByteArray()
    val pdfFile = temp.newFile("dispensa.pdf").apply { writeBytes(pdfBytes) }
    val sha = java.security.MessageDigest.getInstance("SHA-256").digest(pdfBytes).joinToString("") { "%02x".format(it) }
    val pdfAsset = Asset(sha, pdfBytes.size.toLong(), "application/pdf")

    val pdfPages = (0 until 8).map { i -> NotePage(pdf = PdfBackground(pdfAsset, i)) }
    val pdfNote = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "scienze", title = "Dispensa Ottica", updatedAt = 500L),
        pages = pdfPages,
        paginated = true,
      ),
      assets = mapOf(sha to pdfFile),
    )

    val audioBytes = ByteArray(128) { 7 }
    val audioFile = temp.newFile("aula.m4a").apply { writeBytes(audioBytes) }
    val audioSha = java.security.MessageDigest.getInstance("SHA-256").digest(audioBytes).joinToString("") { "%02x".format(it) }
    val audioAsset = Asset(audioSha, audioBytes.size.toLong(), "audio/mp4")
    val rec = Recording(
      title = "Registrazione aula 3",
      parts = listOf(RecordingPart(id = "p1", asset = audioAsset, durationMs = 60_000L)),
      currentVersion = "v2",
      versions = listOf(
        RecordingVersion(id = "v1", text = "vecchia versione superata fotone", model = "old"),
        RecordingVersion(id = "v2", text = "spiegazione orale sulla diffrazione luminosa", model = "new"),
      ),
      bookmarks = listOf(Bookmark(label = "domanda esame diffrazione", audio = AudioAnchor("p1", 42_000L))),
    )
    val voiceNote = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "storia", title = "Appunti lezione", updatedAt = 600L),
        pages = listOf(NotePage(text = PageText("Introduzione generale al corso."))),
        recordings = listOf(rec),
      ),
      assets = mapOf(audioSha to audioFile),
    )

    val report = index.sync(store)
    assertEquals(8, report.pendingPdfPages.size)
    // Simula l'estrazione del testo PDF della pagina 7 (indice 6).
    val page7 = report.pendingPdfPages.first { it.pageIndex == 6 }
    assertTrue(
      index.populatePdfText(
        noteId = page7.noteId,
        expectedRevision = page7.revision,
        pageIndex = page7.pageIndex,
        pageId = page7.pageId,
        asset = page7.asset,
        pdfPageIndex = page7.pdfPageIndex,
        text = "Capitolo 7: interferenza e diffrazione nei reticoli.",
      ),
    )

    val hitRes = index.search("diffrazione")
    // Scritto (PDF pagina 7) in noteHits; vocale (trascrizione/segnalibro corrente) in transcriptHits!
    assertEquals(1, hitRes.noteHits.size)
    assertEquals(pdfNote.info.id, hitRes.noteHits.single().noteId)
    assertEquals(SearchFieldKind.PDF, hitRes.noteHits.single().field)
    assertEquals(6, hitRes.noteHits.single().pageIndex)
    assertEquals(pdfPages[6].id, hitRes.noteHits.single().pageId)

    assertEquals(1, hitRes.transcriptHits.size)
    assertEquals(voiceNote.info.id, hitRes.transcriptHits.single().noteId)
    assertTrue(hitRes.transcriptHits.single().field.isVoice)

    // Versione vecchia della trascrizione (v1) NON viene mai indicizzata!
    assertTrue(index.search("superata fotone").isEmpty)

    // Filtro per cartella («In questa cartella» vs «Tutte le note»).
    val onlyScienze = index.search("diffrazione", folderScope = setOf("scienze"))
    assertEquals(1, onlyScienze.noteHits.size)
    assertTrue(onlyScienze.transcriptHits.isEmpty())

    // Multi-word AND tra titolo e pagina PDF («ottica reticoli»).
    val multi = index.search("ottica reticoli")
    assertEquals(1, multi.noteHits.size)
    assertEquals(pdfNote.info.id, multi.noteHits.single().noteId)
    index.close()
  }

  @Test fun d54LockedTrashedAndUnclassifiedNotesNeverAppearAndLockPurgesPdfCacheAndBlocksStoreReads() {
    val store = newStore()
    val index = NotebookSearchIndex(newIndexDir())
    val pdfBytes = "%PDF-1.4\n%%EOF\n".toByteArray()
    val pdfFile = temp.newFile("segreto.pdf").apply { writeBytes(pdfBytes) }
    val sha = java.security.MessageDigest.getInstance("SHA-256").digest(pdfBytes).joinToString("") { "%02x".format(it) }
    val pdfAsset = Asset(sha, pdfBytes.size.toLong(), "application/pdf")

    val normal = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "privata", title = "Segreto bancario", tags = setOf("banca")),
        pages = listOf(NotePage(text = PageText("Codice segreto alfa"), pdf = PdfBackground(pdfAsset, 0))),
      ),
      assets = mapOf(sha to pdfFile),
    )
    val trashed = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Cestinata", trashedAt = 1234L),
        pages = listOf(NotePage(text = PageText("Codice segreto beta"))),
      ),
    )
    val unclassified = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = "orfana", title = "Orfana"),
        pages = listOf(NotePage(text = PageText("Codice segreto gamma"))),
      ),
    )

    // D53 · I tratti a mano non vengono mai cercati/indicizzati.
    val strokeOnly = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Solo penna"),
        pages = listOf(
          NotePage(
            strokes = listOf(
              PenStroke(points = InkPoints.Builder().apply { add(10f, 10f, 0); add(20f, 20f, 10) }.build()),
            ),
          ),
        ),
      ),
    )

    val allowed: (NoteInfo) -> Boolean = { it.folderId != "orfana" }
    val firstSync = index.sync(store, allowed)
    assertEquals(1, firstSync.pendingPdfPages.size)
    val p0 = firstSync.pendingPdfPages.single()
    index.populatePdfText(p0.noteId, p0.revision, p0.pageIndex, p0.pageId, p0.asset, p0.pdfPageIndex, "Testo PDF riservato")
    assertNotNull(index.cachedPdfText(sha, 0))

    // Solo `normal` corrisponde a "segreto" (né trashed né unclassified).
    val beforeLock = index.search("segreto")
    assertEquals(listOf(normal.info.id), beforeLock.noteHits.map { it.noteId })
    assertEquals(listOf(normal.info.id), index.search("riservato").noteHits.map { it.noteId })
    assertTrue(trashed.info.id !in beforeLock.allNoteIds())
    assertTrue(unclassified.info.id !in beforeLock.allNoteIds())
    assertTrue(strokeOnly.info.id !in beforeLock.allNoteIds())

    // Blocca `normal` (D54) -> purgato subito dall'indice, cache PDF purgata, previewWithMedia & search rifiutano!
    val lockedDoc = store.save(normal.copy(info = normal.info.copy(locked = true)))
    assertTrue(store.load(lockedDoc.info.id).info.locked)
    index.upsert(lockedDoc)
    assertTrue(index.search("segreto").isEmpty)
    assertTrue(index.search("riservato").isEmpty)
    assertNull("La cache del testo PDF di una nota bloccata va rimossa subito", index.cachedPdfText(sha, 0))
    assertEquals(emptySet<String>(), store.searchAccessible("segreto", allowed))
    assertThrows(SecurityException::class.java) { store.previewWithMedia(lockedDoc.info) }
    assertNull(store.loadSearchable(lockedDoc.info.id, allowed))

    // D54 · Merge a tre vie conserva il blocco (`locked`).
    val base = normal.copy(revision = 1)
    val branchA = base.copy(info = base.info.copy(locked = true))
    val branchB = base.copy(info = base.info.copy(title = "Titolo aggiornato"))
    val merged = NotebookMerge.reconcile(base, branchA, branchB) as MergeResult.Merged
    assertTrue(merged.note.info.locked)
    assertEquals("Titolo aggiornato", merged.note.info.title)

    // D54 · `NotebookSession.changeLock` non è annullabile da `undo()`.
    val session = NotebookSession(lockedDoc) { d, f -> store.save(d, f) }
    session.rename("Nuovo titolo")
    runBlocking { assertTrue(session.changeLock(false) { store.inspect(session.noteId).info.locked }.commandSaved) }
    assertFalse(session.state.value.document.info.locked)
    session.undo()
    assertFalse("Undo non deve mai ri-bloccare o sbloccare la nota", session.state.value.document.info.locked)
    runBlocking { assertTrue(session.changeLock(true) { store.inspect(session.noteId).info.locked }.commandSaved) }
    session.rename("Dopo blocco")
    session.undo()
    assertTrue("Undo non deve mai sbloccare una nota bloccata", session.state.value.document.info.locked)
    runBlocking { assertTrue(session.flush()) }
    index.close()
  }

  @Test fun snippetHandlesSurrogatePairsDiacriticsAndLeadingSpacesSafely() {
    val text = "Appunti 🌍 con caffè\u0300 e città di Torino in una frase molto lunga per verificare i bordi dell'estratto."
    val norm = SearchText.normalizeWithMap(text)
    val range = requireNotNull(SearchText.findRange(norm, "citta"))
    assertEquals("città", text.substring(range.first, range.last + 1))
    val snippet = SearchText.buildSnippet(text, range.first, range.last + 1, radiusBefore = 12, radiusAfter = 16)
    assertEquals("città", snippet.text.substring(snippet.highlightStart, snippet.highlightEnd))
  }

  @Test fun m10NormalizesNbspAndPdfLigaturesAndFindTypedFoldsAccentsSafely() {
    val body = "Corso\u00A0di\u202Fﬁsica e ﬂusso con gravità e caffe\u0300."
    val norm = SearchText.normalizeWithMap(body)
    val r1 = requireNotNull(SearchText.findRange(norm, SearchText.normalizeQuery("corso di fisica")))
    assertEquals("Corso\u00A0di\u202Fﬁsica", body.substring(r1.first, r1.last + 1))
    val r2 = requireNotNull(SearchText.findRange(norm, SearchText.normalizeQuery("flusso")))
    assertEquals("ﬂusso", body.substring(r2.first, r2.last + 1))

    // M9 · `findTyped` trova «gravità» cercando «gravita», ma rispetta i confini di grafema per 1 char («e» in «e\u0301»).
    val doc = NotebookDocument(pages = listOf(NotePage(text = PageText(body))))
    val hits = doc.findTyped("gravita")
    assertEquals(1, hits.matches.size)
    assertEquals("gravità", body.substring(hits.matches.single().start, hits.matches.single().end))
    val combining = NotebookDocument(pages = listOf(NotePage(text = PageText("e\u0301"))))
    assertTrue(combining.findTyped("e").matches.isEmpty())
  }

  @Test fun h4H5M2L6HardeningGuardsLockedNotesInRecordingsSamsungExportAndConcurrentSync() {
    val store = newStore()
    val indexDir = newIndexDir()
    val index = NotebookSearchIndex(indexDir)
    val audioBytes = ByteArray(128) { 3 }
    val audioFile = temp.newFile("rec.m4a").apply { writeBytes(audioBytes) }
    val audioSha = java.security.MessageDigest.getInstance("SHA-256").digest(audioBytes).joinToString("") { "%02x".format(it) }
    val audioAsset = Asset(audioSha, audioBytes.size.toLong(), "audio/mp4")

    val audioOnlyLocked = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Voce segreta", locked = true),
        pages = listOf(NotePage()),
        recordings = listOf(Recording(parts = listOf(RecordingPart(id = "p1", asset = audioAsset, durationMs = 5_000L)))),
      ),
      assets = mapOf(audioSha to audioFile),
    )
    val unlocked = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Pubblica"),
        pages = listOf(NotePage(text = PageText("Segnale di prova"))),
      ),
    )

    // M2 · Una nota solo-audio bloccata non appare mai in recordingsOnly.
    assertFalse(audioOnlyLocked.info.id in store.recordingsOnly(listOf(audioOnlyLocked.info.id)))

    // H5 · samsungSnapshot rifiuta le note bloccate.
    assertThrows(SecurityException::class.java) {
      store.samsungSnapshot(audioOnlyLocked.info, audioOnlyLocked.revision) { true }
    }

    // L6 · Esportazione portabile `.pn` azzera `locked = false` nella copia esportata.
    val exported = temp.newFile("portable.pn")
    val lockedText = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Esporta", locked = true),
        pages = listOf(NotePage(text = PageText("Contenuto sbloccato dall'utente"))),
      ),
    )
    store.export(listOf(lockedText.info.id), exported)
    val importStore = NotebookStore(temp.newFolder("import-notes"))
    val imported = importStore.importCurrent(exported, NoteInfo.ROOT)
    assertEquals(1, imported.size)
    assertFalse("La copia portabile esportata deve azzerare locked", imported.single().info.locked)

    // H4 · sync() non resuscita una nota bloccata concorrentemente durante la sincronizzazione.
    var lockedDuringSync = false
    val report = index.sync(store, allowed = { info ->
      if (!lockedDuringSync && info.id == unlocked.info.id) {
        lockedDuringSync = true
        val lockedNow = store.save(unlocked.copy(info = unlocked.info.copy(locked = true)))
        index.upsert(lockedNow)
      }
      true
    })
    assertTrue("La nota bloccata concorrentemente non deve essere resuscitata nell'indice", index.search("segnale").isEmpty)
    assertFalse(audioOnlyLocked.info.id in report.eligibleIds)
    index.close()
  }
}
