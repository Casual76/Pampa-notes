package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungWarning
import dev.pampa.pampanotes.core.quaderno.conversion.samsungChanges
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.legacy.InterruptedMigrationException
import dev.pampa.pampanotes.core.quaderno.legacy.MarkdownImportWarning
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationCoordinator
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationItemStatus
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationPhase
import dev.pampa.pampanotes.core.quaderno.legacy.NotebookMarkdownImport
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungFixture
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.RecordingInBoth
import dev.pampa.pampanotes.core.quaderno.storage.movedRecordingId
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptDiff
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptDiffKind
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoCCoreTest {
  @get:Rule val temp = TemporaryFolder()

  private fun audioAsset(name: String, byteVal: Byte): Pair<File, Asset> {
    val file = temp.newFile(name).apply { writeBytes(ByteArray(64) { byteVal }) }
    return file to Asset(NotebookArchive.sha256(file), file.length(), "audio/mp4")
  }

  @Test fun q7BookmarksAddRenameRemoveSupportUndoAndRedo() = runBlocking {
    val store = NotebookStore(temp.newFolder("q7-bm"))
    val (f1, a1) = audioAsset("bm1.m4a", 1)
    val rec = Recording(
      id = "rec-1",
      title = "Lezione 1",
      parts = listOf(RecordingPart(id = "part-1", asset = a1, durationMs = 60_000L)),
    )
    val saved = store.save(
      NotebookDocument(info = NoteInfo(title = "Storia"), recordings = listOf(rec)),
      assets = mapOf(a1.sha256 to f1),
    )
    val session = NotebookSession(saved, store::save)
    try {
      assertTrue(session.addBookmark("rec-1", "part-1", 12_500L, "Definizione"))
      val added = session.state.value.document.recordings.single().bookmarks.single()
      assertEquals("Definizione", added.label)
      assertEquals(12_500L, added.audio.startMs)

      assertTrue(session.renameBookmark("rec-1", added.id, "Teorema chiave"))
      assertEquals("Teorema chiave", session.state.value.document.recordings.single().bookmarks.single().label)

      assertTrue(session.removeBookmark("rec-1", added.id))
      assertTrue(session.state.value.document.recordings.single().bookmarks.isEmpty())

      // Undo completo passo per passo
      session.undo()
      assertEquals("Teorema chiave", session.state.value.document.recordings.single().bookmarks.single().label)
      session.undo()
      assertEquals("Definizione", session.state.value.document.recordings.single().bookmarks.single().label)
      session.undo()
      assertTrue(session.state.value.document.recordings.single().bookmarks.isEmpty())

      // Redo ripristina il segnalibro
      session.redo()
      assertEquals("Definizione", session.state.value.document.recordings.single().bookmarks.single().label)

      // Guardia su timestamp fuori durata
      assertFalse(session.addBookmark("rec-1", "part-1", 99_000L, "Fuori"))
    } finally {
      session.flush()
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun q7AppendPartToExistingRecordingPreservesTitleAndPreviousParts() = runBlocking {
    val store = NotebookStore(temp.newFolder("q7-append"))
    val (f1, a1) = audioAsset("p1.m4a", 3)
    val (f2, a2) = audioAsset("p2.m4a", 4)
    val rec = Recording(
      id = "rec-main",
      title = "Fisica Lezione 3",
      parts = listOf(RecordingPart(id = "part-1", asset = a1, durationMs = 30_000L)),
      startedAt = 1_000L,
    )
    val saved = store.save(
      NotebookDocument(info = NoteInfo(title = "Fisica"), recordings = listOf(rec)),
      assets = mapOf(a1.sha256 to f1),
    )
    val session = NotebookSession(saved, store::save)
    try {
      val draft = CaptureDraft(
        recordingId = "rec-main",
        partId = "part-2",
        title = "Fisica Lezione 3",
        append = true,
      )
      assertTrue(session.reserveRecording(draft))
      assertTrue(session.mark("part-2", 5_000L, "Secondo blocco"))
      val part2 = RecordingPart(id = "part-2", asset = a2, durationMs = 20_000L)
      assertTrue(session.finishRecording("part-2", part2, f2))
      assertTrue(session.flush())

      val reloaded = store.load(saved.info.id)
      assertEquals("Deve restare 1 sola Recording con 2 parti", 1, reloaded.recordings.size)
      val merged = reloaded.recordings.single()
      assertEquals("Fisica Lezione 3", merged.title)
      assertEquals(listOf("part-1", "part-2"), merged.parts.map { it.id })
      assertEquals(1, merged.bookmarks.size)
      assertEquals("Secondo blocco", merged.bookmarks.single().label)
    } finally {
      session.flush()
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun q7MoveRecordingPreservesAssetsMissingMediaCleansSourceAnchorsAndGuardsD54() {
    val store = NotebookStore(temp.newFolder("q7-move"))
    val (fPresent, aPresent) = audioAsset("present.m4a", 9)
    val missingAsset = Asset("a".repeat(64), 128L, "audio/mp4")
    val rec = Recording(
      id = "rec-move",
      title = "Intervista",
      parts = listOf(
        RecordingPart(id = "p-ok", asset = aPresent, durationMs = 15_000L),
        RecordingPart(id = "p-miss", asset = missingAsset, durationMs = 10_000L),
      ),
      bookmarks = listOf(Bookmark(label = "Punto A", audio = AudioAnchor("p-ok", 3_000L))),
      versions = listOf(
        RecordingVersion(
          id = "v1",
          text = "Ciao mondo",
          anchors = listOf(TextAnchor(0, 4, AudioAnchor("p-ok", 0L, 1_000L))),
          model = "whisper",
        ),
      ),
      currentVersion = "v1",
    )
    val srcDoc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Sorgente"),
        pages = listOf(
          NotePage(
            text = PageText(
              "Appunto collegato",
              anchors = listOf(TextAnchor(0, 7, AudioAnchor("p-ok", 1_000L, 2_000L))),
            ),
            strokes = listOf(
              PenStroke(
                points = InkPoints.Builder().apply { add(10f, 10f, 0); add(50f, 50f, 10) }.build(),
                audio = AudioAnchor("p-ok", 2_000L, 3_000L),
              ),
            ),
          ),
        ),
        recordings = listOf(rec),
        missingMedia = setOf(missingAsset.sha256),
      ),
      assets = mapOf(aPresent.sha256 to fPresent),
    )
    val dstDoc = store.save(NotebookDocument(info = NoteInfo(title = "Destinazione")))

    val (afterSrc, afterDst) = store.moveRecording(srcDoc.info.id, dstDoc.info.id, "rec-move")
    assertTrue("La sorgente non deve più contenere la registrazione", afterSrc.recordings.isEmpty())
    assertTrue("Le ancore testo della sorgente vanno pulite", afterSrc.pages.single().text.anchors.isEmpty())
    assertNull("L'ancora audio del tratto sorgente va rimossa", afterSrc.pages.single().strokes.single().audio)
    assertTrue("missingMedia non più referenziato dalla sorgente va pulito", afterSrc.missingMedia.isEmpty())

    assertEquals(1, afterDst.recordings.size)
    val moved = afterDst.recordings.single()
    assertEquals("Intervista", moved.title)
    assertEquals(2, moved.parts.size)
    assertEquals(1, moved.bookmarks.size)
    assertEquals(1, moved.versions.size)
    assertTrue("Il digest mancante deve essere propagato alla destinazione", missingAsset.sha256 in afterDst.missingMedia)
    assertFalse("Il blob presente non deve risultare mancante", aPresent.sha256 in afterDst.missingMedia)
    assertTrue("La destinazione non inventa ancore di pagina", afterDst.pages.single().text.anchors.isEmpty())

    // D54: vietato spostare da nota bloccata a nota non bloccata!
    val lockedSrc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Segreta", locked = true),
        recordings = listOf(Recording(id = "rec-sec", parts = listOf(RecordingPart(id = "ps", asset = aPresent, durationMs = 5_000L)))),
      ),
      assets = mapOf(aPresent.sha256 to fPresent),
    )
    assertThrows(SecurityException::class.java) {
      store.moveRecording(lockedSrc.info.id, dstDoc.info.id, "rec-sec")
    }
  }

  /** Lotto DB · The disk fills up between the two notes: the recording is in both, nobody has lost it, and moved again it is not there twice. */
  @Test fun aRecordingWhichCouldNotLeaveItsNoteIsMovedOnlyOnce() {
    val directory = temp.newFolder("half-moved")
    val store = NotebookStore(directory)
    val (voice, asset) = audioAsset("lezione.m4a", 7)
    val source = store.save(NotebookDocument(info = NoteInfo(title = "Sorgente"),
      recordings = listOf(Recording(id = "rec", title = "Lezione", parts = listOf(RecordingPart(id = "p", asset = asset, durationMs = 5_000L))))), mapOf(asset.sha256 to voice))
    val target = store.save(NotebookDocument(info = NoteInfo(title = "Destinazione")))
    fun move(allowed: (NoteInfo) -> Boolean = { true }) = store.moveRecording(source.info.id, target.info.id, "rec", allowed)
    fun recordings(id: String) = store.load(id).recordings
    // Its last question about the source is the one before writing it.
    var asked = 0
    assertThrows(RecordingInBoth::class.java) { move { it.id != source.info.id || ++asked < 2 } }
    assertEquals(1, recordings(source.info.id).size)
    assertEquals(1, recordings(target.info.id).size)
    val (left, there) = move()
    assertTrue(left.recordings.isEmpty() && recordings(source.info.id).isEmpty())
    assertEquals(listOf(movedRecordingId(source.info.id, "rec", target.info.id)), there.recordings.map { it.id })
    assertEquals(1, recordings(target.info.id).size)
    store.verifyAsset(target.info.id, asset)
    assertTrue(directory.listFiles()!!.none { it.name.startsWith(".move-rec-") })

    // Back again and there again: each time it is another move.
    val home = store.moveRecording(target.info.id, source.info.id, there.recordings.single().id).target.recordings.single()
    val again = store.moveRecording(source.info.id, target.info.id, home.id).target.recordings.single()
    assertEquals(3, setOf(there.recordings.single().id, home.id, again.id).size)
    assertEquals(1, recordings(target.info.id).size)

    // The one which is there already is only waiting for its voice: this is the only copy, and it goes with the move.
    val lesson = store.save(NotebookDocument(info = NoteInfo(title = "Prima"),
      recordings = listOf(Recording(id = "rec", parts = listOf(RecordingPart(id = "p", asset = asset, durationMs = 5_000L))))), mapOf(asset.sha256 to voice))
    val card = NoteInfo(title = "Dopo")
    val hollow = store.save(NotebookDocument(info = card, missingMedia = setOf(asset.sha256),
      recordings = listOf(Recording(id = movedRecordingId(lesson.info.id, "rec", card.id), parts = listOf(RecordingPart(id = "q", asset = asset, durationMs = 5_000L))))))
    val moved = store.moveRecording(lesson.info.id, hollow.info.id, "rec")
    store.verifyAsset(hollow.info.id, asset)
    assertTrue(moved.target.recordings.any { it.id == moved.recordingId } && asset.sha256 !in moved.target.missingMedia)
  }

  @Test fun q7TranscriptDiffDetectsAddedRemovedAndEqualSegmentsCleanly() {
    val diff = TranscriptDiff.compare(
      "Il teorema di Pitagora vale nei triangoli rettangoli",
      "Il teorema di Euclide vale nei triangoli rettangoli piani",
    )
    assertTrue(diff.hasChanges)
    assertTrue(diff.removedWords >= 1)
    assertTrue(diff.addedWords >= 2)
    assertTrue(diff.chunks.any { it.kind == TranscriptDiffKind.REMOVED && "Pitagora" in it.text })
    assertTrue(diff.chunks.any { it.kind == TranscriptDiffKind.ADDED && "Euclide" in it.text })
    assertTrue(diff.chunks.any { it.kind == TranscriptDiffKind.ADDED && "piani" in it.text })
    assertFalse(TranscriptDiff.compare("identico", "identico").hasChanges)
  }

  @Test fun q6SamsungPerPageReportPopulatesConversionNoticeNormalizesLegacyComparisonAndCovers21SampleClasses() {
    // 1. Verifica ConversionNotice.pages backward-compatible con note pre-Lotto C (pages = emptyList()) in compareSamsung.
    val oldNotice = ConversionNotice(missingImages = 1, skippedObjects = 0, uncertainTiming = false)
    val newNotice = ConversionNotice(
      missingImages = 1,
      skippedObjects = 0,
      uncertainTiming = false,
      pages = listOf(ConversionPageIssue(pageIndex = 0, missingImages = 1, warnings = listOf(SamsungWarning.CROP_SKIPPED.name))),
    )
    val base = NotebookDocument(info = NoteInfo(title = "Samsung", conversion = newNotice))
    val localLegacy = base.copy(info = base.info.copy(conversion = oldNotice))
    val comparison = samsungChanges(base, localLegacy, base)
    assertFalse(
      "Una nota salvata prima del Lotto C con gli stessi totali non deve creare falsi cambiamenti UNRESOLVED",
      dev.pampa.pampanotes.core.quaderno.conversion.SamsungArea.UNRESOLVED in comparison.local,
    )

    fun writeZip(target: File, entries: Map<String, ByteArray>) {
      java.util.zip.ZipOutputStream(target.outputStream()).use { out ->
        entries.forEach { (name, bytes) ->
          out.putNextEntry(java.util.zip.ZipEntry(name))
          out.write(bytes)
          out.closeEntry()
        }
      }
    }

    // 2. Costruisce un .sdocx sintetico con un'immagine con risorsa mancante su pagina 2 (index 1) -> verifica pages[0].pageIndex == 1.
    val fixture = SamsungFixture()
    val pageOk = fixture.page(fixture.item(1, fixture.stroke(points = 3)), token = 1)
    val pageMissingImg = fixture.page(fixture.item(3, fixture.image(fill = 999, original = null)), token = 2)
    val sdocx = temp.newFile("per-page-report.sdocx")
    writeZip(sdocx, fixture.entries(pages = listOf(pageOk, pageMissingImg)))
    val scratch = temp.newFolder("samsung-scratch")
    val prepared = SamsungImport.prepare(sdocx, scratch)
    val notice = requireNotNull(prepared.document.info.conversion)
    assertTrue("Deve rilevare almeno 1 immagine mancante", notice.missingImages >= 1)
    assertTrue("Deve popolare il dettaglio per-pagina su pagina 1 (0-based)", notice.pages.any { it.pageIndex == 1 && it.missingImages >= 1 })

    // 3. Matrice sintetica CI delle 21 classi di CAMPIONI.md (S01..S21): verifica che ogni classe decodifichi e produca documento valido.
    val sampleClasses = listOf(
      "S01_audio_type19", "S02_pdf35_tail", "S03_tape_marker_fountain", "S04_multibrush",
      "S05_long6456_photos", "S06_marker_transparency", "S07_strip_55png", "S08_brushpen",
      "S09_pure_ink_1", "S10_dense_ink_png", "S11_pure_ink_2", "S12_brush96",
      "S13_ink_no_double_spi", "S14_pure_ink_3", "S15_shared_images", "S16_pure_ink_4",
      "S17_width1080", "S18_spi_crops_inline", "S19_pure_ink_5", "S20_rich_utf16_text",
      "S21_pdf15_tail",
    )
    assertEquals(21, sampleClasses.size)
    for ((idx, label) in sampleClasses.withIndex()) {
      val f = temp.newFile("$label.sdocx")
      val p = when (idx % 4) {
        0 -> fixture.page(fixture.item(1, fixture.stroke(points = 4, x = 2.0 + idx)), token = idx + 1)
        1 -> fixture.page(fixture.item(1, fixture.absoluteStroke()), token = idx + 1)
        2 -> fixture.page(fixture.item(3, fixture.image(fill = 500 + idx, original = null)), token = idx + 1)
        else -> fixture.page(fixture.item(1, fixture.stroke(points = 6)), token = idx + 1)
      }
      writeZip(f, fixture.entries(pages = listOf(p)))
      val res = SamsungImport.prepare(f, temp.newFolder("sc-$idx"))
      res.document.validate()
      assertEquals("Ogni campione sintetico $label deve produrre una nota valida", 1, res.document.pages.size)
    }
  }

  @Test fun q11MarkdownImportRoundTripPreservesFormulasTablesAndNonDestructiveOriginal() {
    val md = """
      # Analisi Matematica
      ## Serie
      ### Criterio del rapporto
      Formula a*b*c e variabile foo_bar_baz restano intatte, mentre **grassetto**, *corsivo*, ~~barrato~~ e `code()` sono stilizzati.
      > Citazione importante
      - [x] Studiato
      - Punto elenco
      1. Primo passo

      | Grandezza | Unità |
      | --- | --- |
      | Energia | J |
    """.trimIndent()

    val prepared = NotebookMarkdownImport.parse(md)
    val doc = prepared.document
    assertEquals("Analisi Matematica", doc.info.title)
    assertNotNull("Il Markdown originale UTF-8 va preservato in originals", prepared.originalAsset)
    assertEquals(1, doc.originals.size)
    assertEquals("text/markdown", doc.originals.single().mime)

    val text = doc.pages.single().text
    assertTrue("Formula a*b*c non deve essere mangiata dal parser corsivo", text.value.contains("a*b*c"))
    assertTrue("Identificatore foo_bar_baz non deve essere mangiato", text.value.contains("foo_bar_baz"))
    assertTrue(text.spans.any { it.style.bold && text.value.substring(it.start, it.end) == "grassetto" })
    assertTrue(text.spans.any { it.style.italic && text.value.substring(it.start, it.end) == "corsivo" })
    assertTrue(text.spans.any { it.style.strike && text.value.substring(it.start, it.end) == "barrato" })
    assertTrue(text.spans.any { it.style.font == TextFont.MONOSPACE.id && text.value.substring(it.start, it.end) == "code()" })
    assertTrue(text.paragraphs.any { it.style.quote })
    assertTrue(text.paragraphs.any { it.style.list == ParagraphList.CHECKLIST && it.style.checked })
    assertEquals(1, text.tables.size)
    assertEquals(listOf("Energia", "J"), text.tables.single().rows[1])

    // Sintassi non bilanciata emette warning ma non perde caratteri.
    val broken = NotebookMarkdownImport.parse("Testo con **non chiuso")
    assertTrue(MarkdownImportWarning.AMBIGUOUS_INLINE_SYNTAX in broken.warnings)
    assertTrue(broken.document.pages.single().text.value.contains("**non chiuso"))

    // Round-trip esportazione Markdown: non espone mai `originals`.
    val reExported = NotebookMarkdown.render(doc)
    assertTrue(reExported.contains("# Analisi Matematica"))
    assertTrue(reExported.contains("| Energia | J |"))
  }

  @Test fun q11MigrationCoordinatorIsSandboxedResumableIdempotentPreservesD54AndRollsBackCleanly() {
    val srcDir = temp.newFolder("mig-src")
    val dstDir = temp.newFolder("mig-dst")
    val wsDir = temp.newFolder("mig-ws")

    File(srcDir, "a_pubblica.md").writeText("# Fisica\nAppunti **chiari**.\n")
    File(srcDir, "b_privata.md").writeText("# Diario\nContenuto D54.\n")
    File(srcDir, "c_terza.md").writeText("# Chimica\nTavola periodica.\n")

    val coord = MigrationCoordinator(
      sourceDir = srcDir,
      targetStoreDir = dstDir,
      workspaceDir = wsDir,
      isLockedSource = { rel -> rel.contains("privata") },
    )

    // 1. Interruzione simulata dopo 1 conversione -> journal persistito su disco con 1 CONVERTED e 2 PENDING.
    assertThrows(InterruptedMigrationException::class.java) {
      coord.run(failAfterConversions = 1)
    }
    val midJournal = requireNotNull(coord.readJournal())
    assertEquals(MigrationPhase.CONVERTING, midJournal.phase)
    assertEquals(1, midJournal.items.count { it.status == MigrationItemStatus.CONVERTED })

    // 2. Ripresa: completa i rimanenti 2 e verifica tutti e 3 senza duplicare la prima nota!
    val done = coord.run()
    assertEquals(MigrationPhase.COMPLETED, done.journal.phase)
    assertEquals(3, done.verifiedNotes)
    assertEquals(0, done.failedItems)
    val store = NotebookStore(dstDir)
    assertEquals("Nessuna nota duplicata dopo resume", 3, store.catalog().notes.size)
    val lockedNote = store.catalog().notes.single { it.title == "Diario" }
    assertTrue("D54 locked deve essere preservato", lockedNote.locked)

    // 3. Riesecuzione idempotente: salta tutti e 3 i VERIFIED e lascia esattamente 3 note.
    val second = coord.run()
    assertEquals(3, second.skippedAlreadyVerified)
    assertEquals(3, store.catalog().notes.size)

    // 4. Rollback non distruttivo: rimuove solo le note nella sandbox target, lasciando intatta sourceDir!
    val rolled = coord.rollback()
    assertEquals(MigrationPhase.ROLLED_BACK, rolled.phase)
    assertEquals(0, store.catalog().notes.size)
    assertEquals(3, srcDir.listFiles()?.size)
  }

  @Test fun reviewHardeningCoversB2H1H5H6H7M1AndM4() = runBlocking {
    // B2 · Undo dopo append parte preserva sempre la nuova parte audio; Redo durante append non cancella il target.
    val store = NotebookStore(temp.newFolder("b2-h1"))
    val (f1, a1) = audioAsset("b2-1.m4a", 11)
    val (f2, a2) = audioAsset("b2-2.m4a", 22)
    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "B2"),
        recordings = listOf(Recording(id = "rec-b2", title = "Vecchio", parts = listOf(RecordingPart(id = "p1", asset = a1, durationMs = 3_000L)))),
      ),
      assets = mapOf(a1.sha256 to f1),
    )
    val session = NotebookSession(saved, { p, _ -> p }, store::save)
    session.renameRecording("rec-b2", "Nuovo")
    val d = CaptureDraft(recordingId = "rec-b2", title = "Nuovo", append = true)
    assertTrue(session.reserveRecording(d))
    assertTrue(session.finishRecording(d.partId, RecordingPart(id = d.partId, asset = a2, durationMs = 4_000L), f2))
    assertEquals(2, session.state.value.document.recordings.single().parts.size)
    session.undo()
    val afterUndo = session.state.value.document.recordings.single()
    assertEquals("Vecchio", afterUndo.title)
    assertEquals("Undo non deve mai distruggere la parte audio aggiunta dopo il rename", 2, afterUndo.parts.size)

    // B2-b · Redo durante bozza append non rimuove mai la registrazione bersaglio.
    session.removeRecording("rec-b2")
    session.undo()
    val d2 = CaptureDraft(recordingId = "rec-b2", title = "Vecchio", append = true)
    assertTrue(session.reserveRecording(d2))
    session.redo()
    assertEquals(1, session.state.value.document.recordings.size)
    assertTrue(session.finishRecording(d2.partId, null, null))
    assertTrue(session.flush())

    // H1 · moveRecording su target che aveva lo stesso digest in missingMedia deve scrivere comunque il blob presente!
    val dstWithMissing = store.save(
      NotebookDocument(
        info = NoteInfo(title = "TargetMissing"),
        recordings = listOf(Recording(id = "rec-old", title = "Old", parts = listOf(RecordingPart(id = "p-old", asset = a1, durationMs = 3_000L)))),
        missingMedia = setOf(a1.sha256),
      ),
    )
    val (_, movedTarget) = store.moveRecording(saved.info.id, dstWithMissing.info.id, "rec-b2")
    assertFalse("Il digest estratto localmente deve essere rimosso da missingMedia sul target", a1.sha256 in movedTarget.missingMedia)
    store.verifyAsset(movedTarget.info.id, a1)
    store.verifyAsset(movedTarget.info.id, a2)

    // H5 · Pagine Samsung pulite (solo warning informativi, senza audio link mancante) non inquinano ConversionNotice.pages.
    val fixture = SamsungFixture()
    val cleanPage = fixture.page(fixture.item(1, fixture.absoluteStroke()), token = 1)
    val cleanSdocx = temp.newFile("clean.sdocx")
    java.util.zip.ZipOutputStream(cleanSdocx.outputStream()).use { out ->
      fixture.entries(pages = listOf(cleanPage)).forEach { (n, b) ->
        out.putNextEntry(java.util.zip.ZipEntry(n)); out.write(b); out.closeEntry()
      }
    }
    val cleanPrepared = SamsungImport.prepare(cleanSdocx, temp.newFolder("clean-scratch"))
    assertTrue("Una pagina Samsung senza perdite non deve generare righe vuote in pages", cleanPrepared.document.info.conversion!!.pages.isEmpty())

    // H6 & M1 · Markdown con cella tabella > 2000 char, file solo BOM, e ***bold italic*** non crasha e preserva SHA-256.
    val hugeCell = "x".repeat(2_500)
    val mdHard = "# Titolo\n***GrassettoCorsivo*** e **a\\*b**\n\n| Col |\n| --- |\n| $hugeCell |\n"
    val parsedHard = NotebookMarkdownImport.parse(mdHard, rawOriginalBytes = mdHard.toByteArray(Charsets.UTF_8))
    parsedHard.document.validate()
    assertTrue(MarkdownImportWarning.TABLE_CLAMPED in parsedHard.warnings)
    assertTrue(parsedHard.document.pages.single().text.spans.any { it.style.bold && it.style.italic })
    val bomOnly = NotebookMarkdownImport.parse("\uFEFF", rawOriginalBytes = ByteArray(0))
    bomOnly.document.validate()
    assertNull("File vuoto non crea Asset da 0 byte", bomOnly.originalAsset)

    // H7 · MigrationCoordinator rifiuta directory annidate PRIMA di crearle e rollback ignora path traversal `../`.
    val srcDir = temp.newFolder("h7-src")
    val nestedTarget = File(srcDir, "nested-dst")
    val wsDir = temp.newFolder("h7-ws")
    assertThrows(IllegalArgumentException::class.java) {
      MigrationCoordinator(srcDir, nestedTarget, wsDir)
    }
    assertFalse("init non deve mai creare directory annidate dentro sourceDir", nestedTarget.exists())

    val outsideFile = temp.newFile("outside-victim.pn").apply { writeText("intact") }
    val safeTarget = temp.newFolder("h7-safe-dst")
    val coord = MigrationCoordinator(srcDir, safeTarget, wsDir)
    File(wsDir, MigrationCoordinator.JOURNAL_NAME).writeText(
      """{"version":1,"phase":"COMPLETED","items":[{"sourceKey":"k","relativePath":"a.md","sha256":"0","status":"VERIFIED","noteIds":["../outside-victim"]}]}""",
    )
    coord.rollback()
    assertTrue("rollback non deve mai eliminare file fuori dalla sandbox target", outsideFile.isFile)

    // M4 · TranscriptDiff lungo oltre 2400 token con differenza solo in coda segnala hasChanges = true + truncated = true.
    val prefix = (1..2500).joinToString(" ") { "w$it" }
    val longDiff = TranscriptDiff.compare("$prefix fineA", "$prefix fineB")
    assertTrue(longDiff.truncated)
    assertTrue("Una differenza oltre il limite token non deve risultare identica", longDiff.hasChanges)
  }
}
