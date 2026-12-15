package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.backup.BackupLayout
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryOrder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.LibrarySerializer
import dev.pampa.pampanotes.core.quaderno.library.NoteSort
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.DocumentOutline
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoECoreTest {
  @get:Rule val temp = TemporaryFolder()

  private fun stroke(id: String, y0: Float, y1: Float, brush: Brush = Brush.FOUNTAIN): PenStroke = PenStroke(
    id = id,
    brush = brush,
    color = 0xFF000000.toInt(),
    width = 4f,
    points = InkPoints.Builder().apply { add(100f, y0, 0); add(260f, y1, 20) }.build(),
  )

  private fun dummyAsset(name: String, content: ByteArray, mime: String = "image/png"): Pair<File, Asset> {
    val file = File(temp.root, name).apply { writeBytes(content) }
    return file to Asset(NotebookArchive.sha256(file), file.length(), mime)
  }

  @Test fun insertVerticalSpaceShiftsStrokesAndUnlockedImagesOnlyAndSupportsSingleUndoAndNegativeClamp() {
    val store = NotebookStore(temp.newFolder("e-space"))
    val (imgFile, imgAsset) = dummyAsset("e-space.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3))
    val topStroke = stroke("s-top", 80f, 120f)
    val lowStroke = stroke("s-low", 400f, 460f)
    val lockedImg = PageImage("img-locked", imgAsset, left = 40f, top = 500f, width = 120f, height = 100f, locked = true)
    val freeImg = PageImage("img-free", imgAsset, left = 200f, top = 520f, width = 120f, height = 100f, locked = false)
    val doc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Spazio"),
        paginated = false,
        pages = listOf(NotePage(height = 1528f, strokes = listOf(topStroke, lowStroke), images = listOf(lockedImg, freeImg))),
      ),
      assets = mapOf(imgAsset.sha256 to imgFile),
    )

    val session = NotebookSession(doc, store::save)
    try {
      assertTrue(session.insertVerticalSpace(0, y = 300f, deltaY = 480f))
      val shifted = session.state.value.page
      assertEquals(80f, shifted.strokes[0].points.y(0), 0.01f)
      assertEquals(880f, shifted.strokes[1].points.y(0), 0.01f)
      assertEquals(500f, shifted.images[0].top, 0.01f) // locked stays put
      assertEquals(1000f, shifted.images[1].top, 0.01f) // unlocked shifted

      // Riduzione spazio esagerata (-2000) si ferma esattamente a cutoff (300f), mai sopra il taglio!
      assertTrue(session.insertVerticalSpace(0, y = 300f, deltaY = -2000f))
      val clamped = session.state.value.page
      assertEquals(300f, clamped.strokes[1].points.y(0), 0.01f)
      assertEquals(420f, clamped.images[1].top, 0.01f)

      // 2 Undo tornano identici allo stato iniziale.
      session.undo()
      session.undo()
      assertEquals(400f, session.state.value.page.strokes[1].points.y(0), 0.01f)
      assertEquals(520f, session.state.value.page.images[1].top, 0.01f)

      // Su pagina PDF deve essere rifiutato.
      val (pdfFile, pdfAsset) = dummyAsset("e-space.pdf", "%PDF-1.4\n".encodeToByteArray(), "application/pdf")
      val pdfDoc = store.save(
        NotebookDocument(
          info = NoteInfo(title = "PDF"),
          paginated = true,
          pages = listOf(NotePage(strokes = listOf(lowStroke), pdf = PdfBackground(pdfAsset, 0))),
        ),
        assets = mapOf(pdfAsset.sha256 to pdfFile),
      )
      val pdfSession = NotebookSession(pdfDoc, store::save)
      try {
        assertFalse(pdfSession.insertVerticalSpace(0, 200f, 300f))
      } finally {
        runBlocking { pdfSession.flush() }
        pdfSession.finishIfSaved(pdfSession.state.value.document.revision)
      }
    } finally {
      runBlocking { session.flush() }
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun insertPageBeforeRotatePageApplyPaperToAllPagesAndPageBookmarksRoundTripPnV2() {
    val store = NotebookStore(temp.newFolder("e-pages"))
    val p0 = NotePage(width = 1080f, height = 1528f, paper = Paper.RULED)
      .withPaperSpacing(125)
      .withPaperTint(PaperTint.CREAM)
      .withPaperTemplate(PaperTemplate.CORNELL)
    val doc = store.save(NotebookDocument(info = NoteInfo(title = "Pagine"), paginated = true, pages = listOf(p0)))
    val session = NotebookSession(doc, store::save)
    try {
      assertTrue(session.insertPageBefore(0))
      assertEquals(2, session.state.value.document.pages.size)
      assertEquals(0, session.state.value.index)
      // La pagina inserita prima eredita carta, passo, modello e tinta!
      val inserted = session.state.value.page
      assertEquals(Paper.RULED, inserted.paper)
      assertEquals(125, inserted.paperSpacing)
      assertEquals(PaperTint.CREAM, inserted.paperTint)
      assertEquals(PaperTemplate.CORNELL, inserted.paperTemplate)

      // Ruota pagina 0 (Verticale -> Orizzontale) in 1 passo Undo.
      assertTrue(session.rotatePage(0))
      assertEquals(1528f, session.state.value.document.pages[0].width, 0.01f)
      assertEquals(1080f, session.state.value.document.pages[0].height, 0.01f)
      session.undo()
      assertEquals(1080f, session.state.value.document.pages[0].width, 0.01f)

      // Applica carta a tutte le pagine in 1 passo Undo.
      assertTrue(session.applyPaperToAllPages(Paper.GRID, 75, PaperTint.SAGE, PaperTemplate.ISOMETRIC))
      for (p in session.state.value.document.pages) {
        assertEquals(Paper.GRID, p.paper)
        assertEquals(75, p.paperSpacing)
        assertEquals(PaperTint.SAGE, p.paperTint)
        assertEquals(PaperTemplate.ISOMETRIC, p.paperTemplate)
      }

      // Segnalibro pagina + salvataggio su disco PN v2 + rimozione (attributo assente).
      assertTrue(session.setPageBookmark(1, true, "Teorema fondamentale"))
      runBlocking { assertTrue(session.flush()) }
      val reloaded = store.load(doc.info.id)
      assertTrue(reloaded.pages[1].isBookmarked)
      assertEquals("Teorema fondamentale", reloaded.pages[1].pageBookmarkLabel)
      assertFalse(reloaded.pages[0].isBookmarked)
      assertFalse(PageBookmark.ATTRIBUTE in reloaded.pages[0].attributes)

      assertTrue(session.setPageBookmark(1, false))
      assertFalse(PageBookmark.ATTRIBUTE in session.state.value.document.pages[1].attributes)
    } finally {
      runBlocking { session.flush() }
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun documentNavigatorExtractsHeadingsPageBookmarksStudyTapesAndVoiceBookmarks() {
    val editor = PageTextEditor(PageText())
    editor.replace(0, 0, "Capitolo 1\nCorpo normale")
    editor.select(0, 10)
    editor.applyPreset(TextPreset.TITLE)
    val page1 = NotePage(
      text = editor.page,
      strokes = listOf(stroke("t1", 100f, 100f, Brush.TAPE), stroke("t2", 200f, 200f, Brush.TAPE)),
    ).withPageBookmark(true, "Domanda esame")
    val page2 = NotePage(strokes = listOf(stroke("p1", 100f, 100f, Brush.FOUNTAIN)))
    val rec = Recording(
      id = "r1",
      title = "Lezione 4",
      parts = listOf(RecordingPart("p1", Asset("a".repeat(64), 100L, "audio/wav"), 60_000L)),
      bookmarks = listOf(Bookmark("bm1", "Dimostrazione", AudioAnchor("p1", 12_500L))),
    )
    val doc = NotebookDocument(info = NoteInfo(title = "Nav"), paginated = true, pages = listOf(page1, page2), recordings = listOf(rec))
    val nav = DocumentOutline.extractNavigator(doc)
    assertEquals(1, nav.headings.size)
    assertEquals("Capitolo 1", nav.headings.single().title)
    assertEquals(1, nav.pageBookmarks.size)
    assertEquals("Domanda esame", nav.pageBookmarks.single().label)
    assertEquals(1, nav.tapePages.size)
    assertEquals(2, nav.tapePages.single().tapeCount)
    assertEquals(1, nav.voiceBookmarks.size)
    assertEquals("Dimostrazione", nav.voiceBookmarks.single().label)
  }

  @Test fun libraryPreferencesAndBackupLayoutPersistFolderTintTemplateSortDirectionAndPinnedFirst() = runBlocking {
    val prefs = LibraryPreferences()
      .put("f1", LibraryFolder("Fisica"))
      .put("f2", LibraryFolder("Cestinata", trashedAt = 1_000L))
      .withTint("f1", PaperTint.CREAM)
      .withTemplate("f1", PaperTemplate.CORNELL)
      .withSortReversed("f1", true)
      .withTint("f2", PaperTint.SAGE)
      .withTemplate("f2", PaperTemplate.STAFF)
      .withSortReversed("f2", true)
      .withPinnedFirst(true)

    // Round-trip serializzazione LibrarySerializer
    val out = ByteArrayOutputStream()
    LibrarySerializer.writeTo(prefs, out)
    val decoded = LibrarySerializer.readFrom(ByteArrayInputStream(out.toByteArray()))
    assertEquals(PaperTint.CREAM, decoded.tint("f1"))
    assertEquals(PaperTemplate.CORNELL, decoded.template("f1"))
    assertTrue(decoded.isSortReversed("f1"))
    assertTrue(decoded.pinnedFirst)

    // withoutTrash e BackupLayout rispettano i nuovi campi senza leak tra sezioni
    val clean = decoded.withoutTrash()
    assertFalse("f2" in clean.tints)
    assertFalse("f2" in clean.templates)
    assertFalse("f2" in clean.sortReversed)
    assertEquals(PaperTint.CREAM, clean.tint("f1"))

    val layout = BackupLayout(clean, setOf("f1"))
    layout.validate()
    val ordinary = layout.section(restricted = false)
    val protected = layout.section(restricted = true)
    assertFalse("f1" in ordinary.tints)
    assertEquals(PaperTint.CREAM, protected.tint("f1"))
    assertEquals(PaperTemplate.CORNELL, protected.template("f1"))
    assertTrue(ordinary.pinnedFirst)
    assertFalse(protected.pinnedFirst)

    // LibraryOrder con reversed + pinnedFirst
    val n1 = NoteInfo(id = "n1", title = "A", createdAt = 100L, pinned = false)
    val n2 = NoteInfo(id = "n2", title = "B", createdAt = 200L, pinned = true)
    val n3 = NoteInfo(id = "n3", title = "C", createdAt = 300L, pinned = false)
    val sorted = LibraryOrder.sort(listOf(n1, n2, n3), NoteSort.CREATED, reversed = true, pinnedFirst = true)
    assertEquals(listOf("n2", "n1", "n3"), sorted.map { it.id })
  }

  @Test fun notebookStoreInspectDetailsRespectsD54FailClosedAndAccurateCounts() {
    val store = NotebookStore(temp.newFolder("e-details"))
    val openDoc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Aperta", tags = setOf("Fisica", "Esame")),
        paginated = true,
        pages = listOf(
          NotePage(text = PageText("Ciao mondo quattro parole"), strokes = listOf(stroke("s1", 10f, 20f), stroke("t1", 30f, 40f, Brush.TAPE))),
          NotePage(text = PageText("Seconda pagina")),
        ),
      ),
    )
    val lockedDoc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Segreta", locked = true, tags = setOf("Privato")),
        pages = listOf(NotePage(text = PageText("Contenuto segreto top secret"), strokes = listOf(stroke("s2", 10f, 20f)))),
      ),
    )

    val openSummary = store.inspectDetails(openDoc.info.id, includeProtectedContent = false)!!
    assertFalse(openSummary.contentProtected)
    assertTrue(openSummary.fileBytes > 0L)
    assertEquals(2, openSummary.pageCount)
    assertEquals(6, openSummary.wordCount)
    assertEquals(2, openSummary.strokeCount)
    assertEquals(1, openSummary.tapeCount)
    assertEquals(setOf("Fisica", "Esame"), openSummary.info.tags)

    // D54 fail-closed senza sblocco: zero conteggi e zero tag!
    val lockedClosed = store.inspectDetails(lockedDoc.info.id, includeProtectedContent = false)!!
    assertTrue(lockedClosed.contentProtected)
    assertTrue(lockedClosed.fileBytes > 0L)
    assertEquals(0, lockedClosed.pageCount)
    assertEquals(0, lockedClosed.wordCount)
    assertEquals(0, lockedClosed.strokeCount)
    assertTrue(lockedClosed.info.tags.isEmpty())

    // Sbloccata: conteggi reali visibili
    val lockedOpen = store.inspectDetails(lockedDoc.info.id, includeProtectedContent = true)!!
    assertFalse(lockedOpen.contentProtected)
    assertEquals(4, lockedOpen.wordCount)
    assertEquals(setOf("Privato"), lockedOpen.info.tags)
  }

  @Test fun notebookStoreBatchUpdateTagsRenameAndDeleteGloballySkipLockedAndTrashedNotes() {
    val store = NotebookStore(temp.newFolder("e-tags"))
    val n1 = store.save(NotebookDocument(info = NoteInfo(title = "N1", tags = setOf("Esame")), pages = listOf(NotePage())))
    val n2 = store.save(NotebookDocument(info = NoteInfo(title = "N2", tags = setOf("esame", "Analisi")), pages = listOf(NotePage())))
    val nLocked = store.save(NotebookDocument(info = NoteInfo(title = "Lock", locked = true, tags = setOf("Esame")), pages = listOf(NotePage())))
    val nTrash = store.save(NotebookDocument(info = NoteInfo(title = "Trash", trashedAt = 100L, tags = setOf("Esame")), pages = listOf(NotePage())))

    // Batch add: salta locked e trashed!
    val added = store.batchUpdateTags(listOf(n1.info.id, n2.info.id, nLocked.info.id, nTrash.info.id), add = listOf("Urgente"))
    assertEquals(2, added)
    assertTrue("Urgente" in store.load(n1.info.id).info.tags)
    assertTrue("Urgente" in store.load(n2.info.id).info.tags)
    assertFalse("Urgente" in store.load(nLocked.info.id).info.tags)
    assertFalse("Urgente" in store.load(nTrash.info.id).info.tags)

    // Rinomina globale case-insensitive (Esame/esame -> EsameFinale), lasciando intatte locked e trashed!
    val renamed = store.renameTagGlobally("esame", "EsameFinale")
    assertEquals(2, renamed)
    assertEquals(setOf("EsameFinale", "Urgente"), store.load(n1.info.id).info.tags)
    assertEquals(setOf("EsameFinale", "Analisi", "Urgente"), store.load(n2.info.id).info.tags)
    assertEquals(setOf("Esame"), store.load(nLocked.info.id).info.tags)
    assertEquals(setOf("Esame"), store.load(nTrash.info.id).info.tags)

    // Elimina globale
    val deleted = store.deleteTagGlobally("Urgente")
    assertEquals(2, deleted)
    assertFalse("Urgente" in store.load(n1.info.id).info.tags)
    assertFalse("Urgente" in store.load(n2.info.id).info.tags)
  }

  @Test fun searchIndexFieldFilterIsolatesWrittenPdfAndVoiceSegments() {
    val storeDir = temp.newFolder("e-search-store")
    val idxFile = File(temp.newFolder("e-search-idx"), "index.bin")
    val store = NotebookStore(storeDir)
    val (voiceFile, voiceAsset) = dummyAsset("voice.wav", "RIFF1234".encodeToByteArray(), "audio/wav")
    val rec = Recording(
      id = "r1",
      parts = listOf(RecordingPart("p1", voiceAsset, 5_000L)),
      versions = listOf(RecordingVersion(id = "v1", model = "local", text = "entropia termodinamica parlata")),
      currentVersion = "v1",
    )
    val noteA = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Nota scritta"),
        pages = listOf(NotePage(text = PageText("entropia negli appunti scritti"))),
      ),
    )
    val noteB = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Solo voce"),
        pages = listOf(NotePage(text = PageText("appunti generali"))),
        recordings = listOf(rec),
      ),
      assets = mapOf(voiceAsset.sha256 to voiceFile),
    )
    val index = NotebookSearchIndex(idxFile)
    try {
      index.sync(store)
      val writtenOnly = index.search("entropia", fields = setOf(SearchFieldKind.TEXT, SearchFieldKind.TITLE))
      assertEquals(listOf(noteA.info.id), writtenOnly.noteHits.map { it.noteId })
      assertTrue(writtenOnly.transcriptHits.isEmpty())

      val voiceOnly = index.search("entropia", fields = setOf(SearchFieldKind.TRANSCRIPT, SearchFieldKind.BOOKMARK))
      assertTrue(voiceOnly.noteHits.isEmpty())
      assertEquals(listOf(noteB.info.id), voiceOnly.transcriptHits.map { it.noteId })
    } finally {
      index.close()
    }
  }

  @Test fun lockedUserPhotoCanBeUnlockedAndPinsInlineFigureWhilePaperBackgroundStaysImmutable() {
    val store = NotebookStore(temp.newFolder("e-photo-lock"))
    val (imgFile, imgAsset) = dummyAsset("lock.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 7, 8))
    val bgImg = PageImage("bg", imgAsset, left = 0f, top = 0f, width = 1080f, height = 1528f, rotation = 0f, locked = true)
    val userImg = PageImage("u1", imgAsset, left = 100f, top = 200f, width = 200f, height = 120f, locked = false)
    val page = NotePage(
      width = 1080f,
      height = 1528f,
      text = PageText("Ciao\nDopo", figures = listOf(TextFigure(offset = 4, height = 144, imageId = "u1"))),
      images = listOf(bgImg, userImg),
    )
    val doc = store.save(
      NotebookDocument(info = NoteInfo(title = "Foto"), paginated = true, pages = listOf(page)),
      assets = mapOf(imgAsset.sha256 to imgFile),
    )
    val session = NotebookSession(doc, store::save)
    try {
      // Full-page paper background photo stays immutable even for unlock attempts.
      assertFalse(session.reframePicture(page.id, bgImg, bgImg.copy(locked = false), pin = false))
      assertFalse(session.reframePicture(page.id, bgImg, null, pin = false))

      // Locking an inline user photo succeeds and pins it from text reflow.
      val lockedUser = userImg.copy(locked = true)
      assertTrue(session.reframePicture(page.id, userImg, lockedUser, pin = false))
      val afterLock = session.state.value.page
      assertTrue(afterLock.images[1].locked)
      assertTrue("Bloccare una foto inline deve fissarla fuori dal testo", afterLock.text.figures.none { it.imageId == "u1" })

      // While locked, editing or deleting without unlocking is rejected.
      assertFalse(session.reframePicture(page.id, lockedUser, lockedUser.copy(left = 300f), pin = false))
      assertFalse(session.reframePicture(page.id, lockedUser, null, pin = false))

      // Unlocking succeeds in 1 step and allows subsequent edits/deletes.
      val unlockedUser = lockedUser.copy(locked = false)
      assertTrue(session.reframePicture(page.id, lockedUser, unlockedUser, pin = false))
      assertFalse(session.state.value.page.images[1].locked)
      assertTrue(session.reframePicture(page.id, unlockedUser, null, pin = false))
      assertEquals(1, session.state.value.page.images.size)
    } finally {
      runBlocking { assertTrue(session.flush()) }
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun pageAttributeLimit32IsEnforcedWithoutPoisoningSaveAndApplyPaperSkipsPdfPages() {
    val store = NotebookStore(temp.newFolder("e-attr-limit"))
    val fullAttrs = (1..NotebookDocument.MAX_PAGE_ATTRIBUTES).associate { "custom.key.$it" to "v$it" }
    val (pdfFile, pdfAsset) = dummyAsset("limit.pdf", "%PDF-1.4\n".encodeToByteArray(), "application/pdf")
    val pFull = NotePage(width = 1080f, height = 1528f, attributes = fullAttrs)
    val pPlain = NotePage(width = 1080f, height = 1528f, paper = Paper.PLAIN)
    val pPdf = NotePage(width = 1080f, height = 1528f, paper = Paper.PLAIN, pdf = PdfBackground(pdfAsset, 0))
    val doc = store.save(
      NotebookDocument(info = NoteInfo(title = "Limiti"), paginated = true, pages = listOf(pFull, pPlain, pPdf)),
      assets = mapOf(pdfAsset.sha256 to pdfFile),
    )
    val session = NotebookSession(doc, store::save)
    try {
      // Page at 32 attributes refuses adding new keys cleanly without entering SaveState.FAILED.
      assertFalse(session.setPageBookmark(0, true, "Troppi"))
      assertFalse(session.rotatePage(0))
      assertFalse(session.applyPaperToAllPages(Paper.GRID, 75, PaperTint.CREAM, PaperTemplate.CORNELL))
      runBlocking { assertTrue(session.flush()) }

      // On a note without 32-attribute pages, applyPaperToAllPages updates plain pages and leaves PDF pages untouched.
      val mixedDoc = store.save(
        NotebookDocument(info = NoteInfo(title = "Mista"), paginated = true, pages = listOf(pPlain, pPdf)),
        assets = mapOf(pdfAsset.sha256 to pdfFile),
      )
      val mixedSession = NotebookSession(mixedDoc, store::save)
      try {
        assertTrue(mixedSession.applyPaperToAllPages(Paper.RULED, 125, PaperTint.CREAM, PaperTemplate.CORNELL))
        val pages = mixedSession.state.value.document.pages
        assertEquals(Paper.RULED, pages[0].paper)
        assertEquals(PaperTint.CREAM, pages[0].paperTint)
        assertEquals(PaperTemplate.CORNELL, pages[0].paperTemplate)
        assertEquals(Paper.PLAIN, pages[1].paper)
        assertTrue("Pagina PDF non deve ricevere attributi carta", pages[1].attributes.isEmpty())
      } finally {
        runBlocking { assertTrue(mixedSession.flush()) }
        mixedSession.finishIfSaved(mixedSession.state.value.document.revision)
      }
    } finally {
      runBlocking { assertTrue(session.flush()) }
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun insertVerticalSpaceEnforcesPaginatedCeilingNegativeShiftClampAndSkipsInlineFigures() {
    val store = NotebookStore(temp.newFolder("e-space-paginated"))
    val (imgFile, imgAsset) = dummyAsset("inline.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 9, 10))
    val inlineImg = PageImage("img-inline", imgAsset, left = 40f, top = 400f, width = 120f, height = 100f, locked = false)
    val freeImg = PageImage("img-free", imgAsset, left = 240f, top = 400f, width = 120f, height = 100f, locked = false)
    val lowStroke = stroke("s-near-bottom", 1300f, 1420f)
    val page = NotePage(
      width = 1080f,
      height = 1528f,
      text = PageText("Testo\nDopo", figures = listOf(TextFigure(offset = 5, height = 124, imageId = "img-inline"))),
      strokes = listOf(lowStroke),
      images = listOf(inlineImg, freeImg),
    )
    val doc = store.save(
      NotebookDocument(info = NoteInfo(title = "Impaginata"), paginated = true, pages = listOf(page)),
      assets = mapOf(imgAsset.sha256 to imgFile),
    )
    val session = NotebookSession(doc, store::save)
    try {
      // On paginated page (height 1528), asking +500 clamps cleanly to 1528 - 1420 = +108 (never clipped off-page).
      assertTrue(session.insertVerticalSpace(0, y = 300f, deltaY = 500f))
      val after = session.state.value.page
      assertEquals(1528f, after.strokes.single().points.y(1), 0.01f)
      assertEquals("Inline TextFigure image non deve spostarsi col testo fermo", 400f, after.images[0].top, 0.01f)
      assertEquals(508f, after.images[1].top, 0.01f)

      // Asking positive deltaY again at bottom ceiling returns false (never inverts to negative upward shift!).
      assertFalse(session.insertVerticalSpace(0, y = 300f, deltaY = 200f))
    } finally {
      runBlocking { assertTrue(session.flush()) }
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun libraryPreferencesRecoverPrunesStaleKeysAndStoreHonorsAllowedPredicate() {
    val orphanPrefs = LibraryPreferences()
      .put("f-live", LibraryFolder("Attiva"))
      .withTint("f-live", PaperTint.CREAM)
      .withTint("f-orphan", PaperTint.SAGE)
      .withTemplate("f-orphan", PaperTemplate.CORNELL)
      .withSortReversed("f-orphan", true)
    val recovered = orphanPrefs.recover(emptyList())
    assertEquals(PaperTint.CREAM, recovered.tint("f-live"))
    assertFalse("f-orphan" in recovered.tints)
    assertFalse("f-orphan" in recovered.templates)
    assertFalse("f-orphan" in recovered.sortReversed)
    BackupLayout(recovered, emptySet()).validate()

    val store = NotebookStore(temp.newFolder("e-allowed"))
    val note = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Protetta da cartella", folderId = "f-secret", tags = setOf("Alpha")),
        pages = listOf(NotePage(text = PageText("Segreto di cartella"))),
      ),
    )
    val redacted = store.inspectDetails(note.info.id, includeProtectedContent = false, allowed = { it.folderId != "f-secret" })!!
    assertTrue(redacted.contentProtected)
    assertEquals(0, redacted.wordCount)
    assertTrue(redacted.info.tags.isEmpty())
    // Even with includeProtectedContent = true, !allowed(info) remains unconditionally fail-closed!
    val stillRedacted = store.inspectDetails(note.info.id, includeProtectedContent = true, allowed = { it.folderId != "f-secret" })!!
    assertTrue(stillRedacted.contentProtected)
    assertEquals(0, stillRedacted.wordCount)
    assertTrue(stillRedacted.info.tags.isEmpty())
    assertEquals(0, store.batchUpdateTags(listOf(note.info.id), add = listOf("Nuovo"), allowed = { it.folderId != "f-secret" }))
    assertEquals(0, store.renameTagGlobally("Alpha", "Beta", allowed = { it.folderId != "f-secret" }))
    assertEquals(0, store.deleteTagGlobally("Alpha", allowed = { it.folderId != "f-secret" }))
    assertEquals(setOf("Alpha"), store.load(note.info.id).info.tags)
  }
}
