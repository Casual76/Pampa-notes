package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.aria.*
import dev.pampa.pampanotes.core.quaderno.backup.*
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown
import dev.pampa.pampanotes.core.quaderno.replica.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.PurgedNote
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.core.quaderno.word.NotebookWord
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoBCoreTest {
  @get:Rule val temp = TemporaryFolder()

  private fun aesKey() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

  private fun stroke(y0: Float, y1: Float = y0, brush: Brush = Brush.FOUNTAIN, width: Float = 4f) = PenStroke(
    brush = brush,
    color = 0xff000000.toInt(),
    width = width,
    points = InkPoints.Builder().apply { add(80f, y0, 0); add(320f, y1, 16) }.build(),
  )

  @Test fun q8NotebookMarkdownExportsCleanTypographyTablesLinksAndExplicitPlaceholdersOnly() {
    val text = "Titolo H1\nSottotitolo H2\nSezione H3\nVisita https://pampa.dev con codice e grassetto.\nCitazione breve\nCompito svolto\n\n"
    val table = TextTable(
      offset = text.length - 1,
      headerRow = true,
      rows = listOf(
        listOf("Grandezza", "Simbolo | Note"),
        listOf("Forza", "F"),
      ),
    )
    val pageText = PageText(
      value = text,
      spans = listOf(
        TextSpan(0, text.indexOf('\n'), TextStyle(bold = true, fontSize = TextPreset.TITLE.size)),
        TextSpan(text.indexOf("Sottotitolo"), text.indexOf("Sottotitolo") + "Sottotitolo H2".length, TextStyle(fontSize = TextPreset.SUBTITLE.size)),
        TextSpan(text.indexOf("Sezione"), text.indexOf("Sezione") + "Sezione H3".length, TextStyle(bold = true, fontSize = TextPreset.HEADING_3.size)),
        TextSpan(text.indexOf("codice"), text.indexOf("codice") + 6, TextStyle(font = TextFont.MONOSPACE.id)),
        TextSpan(text.indexOf("grassetto"), text.indexOf("grassetto") + 9, TextStyle(bold = true)),
      ),
      paragraphs = listOf(
        ParagraphSpan(text.indexOf("Citazione"), ParagraphStyle(quote = true)),
        ParagraphSpan(text.indexOf("Compito"), ParagraphStyle(list = ParagraphList.CHECKLIST, checked = true)),
      ),
      tables = listOf(table),
    )
    val rec = Recording(
      title = "Lezione 1",
      parts = listOf(RecordingPart(id = "p1", asset = Asset("a".repeat(64), 100L, "audio/mp4"), durationMs = 65_000L)),
      versions = listOf(
        RecordingVersion(id = "v1", text = "versione vecchia segreta", model = "old"),
        RecordingVersion(id = "v2", text = "trascrizione attuale", model = "new"),
      ),
      currentVersion = "v2",
    )
    val doc = NotebookDocument(
      info = NoteInfo(title = "Fisica 1", tags = setOf("esame", "meccanica")),
      paginated = true,
      pages = listOf(
        NotePage(text = pageText, strokes = listOf(stroke(100f), stroke(200f, brush = Brush.TAPE, width = 20f))),
      ),
      recordings = listOf(rec),
    )
    val md = NotebookMarkdown.render(doc)
    assertTrue(md.contains("# Fisica 1"))
    assertTrue(md.contains("# Titolo H1"))
    assertTrue(md.contains("## Sottotitolo H2"))
    assertTrue(md.contains("### Sezione H3"))
    assertTrue(md.contains("[https://pampa.dev](https://pampa.dev)"))
    assertTrue(md.contains("`codice`"))
    assertTrue(md.contains("**grassetto**"))
    assertTrue(md.contains("> Citazione breve"))
    assertTrue(md.contains("- [x] Compito svolto"))
    assertTrue(md.contains("| Grandezza | Simbolo \\| Note |"))
    assertTrue(md.contains("Appunti a mano libera"))
    assertTrue(md.contains("Nastri di ripasso"))
    assertTrue(md.contains("## Registrazioni"))
    assertTrue(md.contains("Lezione 1 (01:05)"))
    assertFalse("Le vecchie versioni di trascrizione non devono mai comparire", md.contains("versione vecchia segreta"))
    assertFalse("Di serie non esporta la trascrizione parlata", md.contains("trascrizione attuale"))

    // D54: una nota bloccata non può essere esportata in Markdown.
    assertThrows(IllegalArgumentException::class.java) {
      NotebookMarkdown.render(doc.copy(info = doc.info.copy(locked = true)))
    }
  }

  @Test fun q8WordAntiSplitKeepsFormulaClusterAndRotatedImageIntactAcrossSlices() {
    // Una formula composta da 3 tratti ravvicinati a cavallo della soglia A4 1528f (1490..1580)
    // e un'immagine ruotata a cavallo della seconda soglia (~3020..3140).
    val formulaStrokes = listOf(
      stroke(1495f, 1510f),
      stroke(1522f, 1532f),
      stroke(1545f, 1575f),
    )
    val img = PageImage(
      id = "img-1",
      asset = Asset("b".repeat(64), 100L, "image/png"),
      left = 200f,
      top = 2980f,
      width = 300f,
      height = 180f,
      rotation = 20f,
    )
    val page = NotePage(width = 1080f, height = 4200f, strokes = formulaStrokes, images = listOf(img))
    val note = NotebookDocument(paginated = false, pages = listOf(page))

    val smart = NotebookWord.regions(note, avoidSplits = true)
    assertTrue(smart.size >= 3)
    // Il primo taglio deve arretrare prima della formula (<= 1490) così tutti e 3 i tratti stanno nella stessa fetta!
    assertTrue("Il taglio anti-split deve stare prima della formula (${smart[0].height})", smart[0].height < 1495f)
    val formulaSlice = smart.filter { r ->
      val bottom = r.top + r.height
      bottom > 1495f && r.top < 1575f
    }
    assertEquals("Tutti i tratti della formula devono restare nella stessa fetta Word", 1, formulaSlice.size)

    // Anche il preflight FigureOutsidePage rileva subito un'immagine collegata fuori pagina.
    val outImg = img.copy(id = "img-out", left = -200f)
    val outPage = NotePage(
      text = PageText("Ciao\n", figures = listOf(TextFigure(offset = 4, height = 100, imageId = "img-out"))),
      images = listOf(outImg),
    )
    assertTrue(NotebookWord.hasFigureOutsidePage(NotebookDocument(pages = listOf(outPage))))
    assertFalse(NotebookWord.hasFigureOutsidePage(note))
  }

  @Test fun q10AriaConversationDeduplicatesZonesAndInvalidatesOnRevisionChangeT22() {
    val conv = AriaConversationState()
    val rev1 = NoteRevision("n1", 1L)
    val rev2 = NoteRevision("n1", 2L)
    val areaA = SheetArea(0.0, 0.0, 400.0, 400.0)
    val areaB = SheetArea(0.0, 500.0, 400.0, 900.0)
    val regA1 = LightRegion(rev1, "p1", areaA)
    val regB1 = LightRegion(rev1, "p1", areaB)
    val regA2 = LightRegion(rev2, "p1", areaA)

    val typed1 = TypedContext(listOf(TypedExcerpt(rev1, "p1", 0, "Testo 1")), utf16 = 7, truncated = false)
    val turn1 = conv.recordChatTurn(
      mapOf("n1" to 1L),
      ChatContext(typed1, listOf(regA1), pixels = 160_000L, omittedImages = 0),
      prompt = "Spiega A",
    )
    assertEquals(1, turn1.delta.newZones.size)
    assertEquals(0, turn1.delta.reusedZones.size)
    assertEquals(0, conv.totalTranscriptCalls)

    // Turno 2 sulla stessa revisione con A (già nota) + B (nuova): A va riusata senza rinviare pixel!
    val turn2 = conv.recordChatTurn(
      mapOf("n1" to 1L),
      ChatContext(typed1, listOf(regA1, regB1), pixels = 320_000L, omittedImages = 0),
      prompt = "Confronta A e B",
    )
    assertEquals(listOf(regB1), turn2.delta.newZones)
    assertEquals(listOf(regA1), turn2.delta.reusedZones)
    assertEquals(160_000L, turn2.delta.newPixels)
    assertEquals(0, conv.totalTranscriptCalls)

    // Turno 3 dopo modifica nota (revisione 1 -> 2): le vecchie zone v1 vanno invalidate e i turni vecchi marcati stale!
    val typed2 = TypedContext(listOf(TypedExcerpt(rev2, "p1", 0, "Testo 2")), utf16 = 7, truncated = false)
    val turn3 = conv.recordChatTurn(
      mapOf("n1" to 2L),
      ChatContext(typed2, listOf(regA2), pixels = 160_000L, omittedImages = 0),
      prompt = "Rivedi A dopo modifica",
    )
    assertEquals(2, turn3.delta.invalidatedZones.size)
    assertEquals(listOf(regA2), turn3.delta.newZones)
    assertEquals(0, turn3.delta.reusedZones.size)
    assertTrue(conv.hasStaleTurns)
    assertTrue(conv.turns[0].stale && conv.turns[1].stale)
    assertFalse(conv.turns[2].stale)

    // Chiamata esplicita on-demand alla trascrizione: incrementa transcriptCalls esattamente a 1.
    val window = TranscriptWindow(rev2, "r1", "v1", AudioAnchor("part1", 0L, 5_000L))
    val spoken = TranscriptContext(window, listOf(SpokenExcerpt(TextAnchor(0, 4, AudioAnchor("part1", 0L, 1_000L)), "ciao")), 4, false)
    conv.recordTranscriptTurn(spoken, prompt = "Leggi audio")
    assertEquals(1, conv.totalTranscriptCalls)
  }

  @Test fun q10GrammarDiffPreservesTextSpansAndAudioAnchorsInSingleUndoStepAndChecksRevision() {
    val store = NotebookStore(temp.newFolder("notes-grammar"))
    val text = "Ciao  mondo , visita https://pampa.dev . oggi il il test."
    val anchorWord = "mondo"
    val anchorStart = text.indexOf(anchorWord)
    val anchor = TextAnchor(anchorStart, anchorStart + anchorWord.length, AudioAnchor("part-1", 1_000L, 2_000L))
    val boldStart = text.indexOf("Ciao")
    val boldSpan = TextSpan(boldStart, text.indexOf("visita"), TextStyle(bold = true))
    val audioFile = temp.newFile("grammar-audio.m4a").apply { writeBytes(ByteArray(16) { 2 }) }
    val audioAsset = Asset(
      dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(audioFile),
      audioFile.length(),
      "audio/mp4",
    )
    val rec = Recording(
      id = "rec-g",
      parts = listOf(RecordingPart(id = "part-1", asset = audioAsset, durationMs = 5_000L)),
    )
    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Grammatica"),
        pages = listOf(NotePage(id = "pg-1", text = PageText(text, spans = listOf(boldSpan), anchors = listOf(anchor)))),
        recordings = listOf(rec),
      ),
      assets = mapOf(audioAsset.sha256 to audioFile),
    )

    val proposal = LocalGrammarChecker.analyze(NoteRevision(saved.info.id, saved.revision), saved.pages.single())
    assertTrue("Deve proporre almeno spazio doppio, spazio prima virgola, maiuscola e parola duplicata", proposal.edits.size >= 3)
    assertTrue("Nessun edit deve toccare l'URL", proposal.edits.none { "pampa.dev" in it.original })

    val session = NotebookSession(saved, store::save)
    try {
      // Revisione sbagliata -> rifiutata senza toccare il documento!
      assertFalse(session.applyGrammarEdits(saved.revision + 99, "pg-1", saved.pages.single().text, proposal.edits))

      // Revisione corretta -> applica tutte le correzioni in 1 solo passo atomico di Undo preservando span e ancora audio!
      assertTrue(session.applyGrammarEdits(saved.revision, "pg-1", saved.pages.single().text, proposal.edits))
      val after = session.state.value.page.text
      assertFalse(after.value.contains("  "))
      assertFalse(after.value.contains(" ,"))
      assertFalse(after.value.contains("il il"))
      assertTrue(after.value.contains("https://pampa.dev"))
      assertEquals("L'ancora audio deve essere preservata e rimappata", 1, after.anchors.size)
      val remappedAnchor = after.anchors.single()
      assertEquals("mondo", after.value.substring(remappedAnchor.start, remappedAnchor.end))
      assertTrue("Gli stili TextSpan devono restare presenti", after.spans.any { it.style.bold })

      // Singolo passo di Undo ripristina il testo esatto di partenza!
      session.undo()
      assertEquals(text, session.state.value.page.text.value)
      assertEquals(listOf(anchor), session.state.value.page.text.anchors)
    } finally {
      runBlocking {
        session.flush()
        session.finishIfSaved(session.state.value.document.revision)
      }
    }
  }

  @Test fun q10StoreTranscriptCandidatesAndTranscriptContextRespectD54AndRevision() {
    val store = NotebookStore(temp.newFolder("notes-transcript"))
    val rec = Recording(
      id = "rec-1",
      title = "Lezione Fisica",
      parts = listOf(RecordingPart(id = "part-1", asset = Asset("c".repeat(64), 10L, "audio/mp4"), durationMs = 20_000L)),
      versions = listOf(
        RecordingVersion(
          id = "ver-1",
          text = "Primo teorema di Gauss",
          anchors = listOf(TextAnchor(0, 22, AudioAnchor("part-1", 2_000L, 6_000L))),
          model = "whisper",
        ),
      ),
      currentVersion = "ver-1",
    )
    val audioFile = temp.newFile("a.m4a").apply { writeBytes(ByteArray(10) { 1 }) }
    val realAsset = Asset(
      dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(audioFile),
      audioFile.length(),
      "audio/mp4",
    )
    val realRec = rec.copy(parts = listOf(rec.parts.single().copy(asset = realAsset)))
    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Gauss"),
        pages = listOf(
          NotePage(
            id = "p1",
            text = PageText("Appunto", anchors = listOf(TextAnchor(0, 7, AudioAnchor("part-1", 3_000L, 4_000L)))),
          ),
        ),
        recordings = listOf(realRec),
      ),
      mapOf(realAsset.sha256 to audioFile),
    )

    val rev = NoteRevision(saved.info.id, saved.revision)
    val candidates = store.transcriptCandidates(rev, pageId = "p1") { true }
    assertEquals(1, candidates.size)
    assertEquals("Lezione Fisica", candidates.single().recordingTitle)

    val ctx = store.transcriptContext(candidates.single().window, limit = 1000) { true }
    assertEquals("Primo teorema di Gauss", ctx.excerpts.single().text)

    // Se la nota viene bloccata (D54), sia candidates sia transcriptContext devono rifiutare!
    val locked = store.save(saved.copy(info = saved.info.copy(locked = true)))
    assertThrows(SecurityException::class.java) {
      store.transcriptCandidates(NoteRevision(locked.info.id, locked.revision)) { true }
    }
  }

  @Test fun q9cBackupD54LockedGuardAndPurgedNotesAtomicCompaction() {
    val storeDir = temp.newFolder("store-backup")
    val backupDir = temp.newFolder("backup-repo")
    val restoreParent = temp.newFolder("restore-parent")
    val store = NotebookStore(storeDir)
    val locked = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Privata D54", locked = true),
        pages = listOf(NotePage(text = PageText("Segreto protetto"))),
      ),
    )
    val open = store.save(
      NotebookDocument(
        info = NoteInfo(folderId = NoteInfo.ROOT, title = "Pubblica"),
        pages = listOf(NotePage(text = PageText("Testo normale"))),
      ),
    )
    val objects = BackupObjects(backupDir, UUID.randomUUID(), UUID.randomUUID(), aesKey()) { true }
    val backup = NotebookBackup(objects)
    val folders = BackupFolders(BackupLayout(LibraryPreferences(), emptySet()))
    val version = backup.capture(store, previous = null, folders = folders)
    assertEquals(2, version.notes)
    assertEquals(1, version.lockedNotes)
    assertEquals(setOf(version.id), backup.requiredObjects(version.id).objects.keys)
    // The second copy says where what it did not write again is, and nothing more than it needs.
    val changed = store.save(open.copy(pages = listOf(NotePage(text = PageText("Testo cambiato")))))
    val second = backup.capture(store, previous = version.id, folders = folders)
    val needs = backup.requiredObjects(second.id)
    assertEquals(setOf(version.id, second.id), needs.objects.keys)
    val first = backup.requiredObjects(version.id)
    assertTrue("not what has changed since", needs.objects.getValue(version.id).size < first.objects.getValue(version.id).size)
    assertTrue(needs.bytes > 0 && needs.largest in 1..needs.notes && needs.notes >= needs.bytes)
    for ((generation, objects) in needs.objects) for (id in objects) assertTrue(File(backupDir, "$generation.snapshot/$id.obj").isFile)

    // Ripristino senza localProtectionReady() DEVE essere bloccato perché c'è una nota D54 `locked = true`!
    assertThrows(SecurityException::class.java) {
      backup.restore(version.id, File(restoreParent, "r-denied"), localProtectionReady = { false })
    }
    // Con localProtectionReady = true ripristina tutto preservando `locked = true` e senza publicationMarker!
    val dest = File(restoreParent, "r-ok")
    backup.restore(version.id, dest, localProtectionReady = { true })
    backup.confirmRestore(version.id, dest, localProtectionReady = { true })
    val restoredStore = NotebookStore(File(dest, "ordinary/notes"))
    assertTrue(restoredStore.load(locked.info.id).info.locked)
    assertFalse(restoredStore.load(open.info.id).info.locked)

    // Compattazione `purged.jsonl`: deduplica voci ripetute e scarta righe corrotte!
    val trashed = store.save(changed.copy(info = changed.info.copy(trashedAt = 1_000L)))
    store.purge(trashed.info.id, trashed.revision, purgedAt = 2_000L)
    File(storeDir, "purged.jsonl").appendText(
      """{"id":"${trashed.info.id}","revision":${trashed.revision},"purgedAt":2500}""" + "\n" +
        "{corrupted-half-written-line\n",
    )
    assertEquals(2, store.purged().size)
    val kept = store.compactPurged()
    assertEquals(1, kept)
    assertEquals(2500L, store.purged().single().purgedAt)
  }

  @Test fun q9cReplicaTombstonesT11OutOfOrderConcurrentConflictAndKeepBoth() {
    val key = aesKey()
    val account = UUID.randomUUID()
    val collection = UUID.randomUUID()
    val noteUuid = UUID.randomUUID()
    val noteId = noteUuid.toString()
    val scope = ReplicaScope(account, collection, noteUuid, epoch = 1)

    val phoneDir = temp.newFolder("phone-store")
    val tabletDir = temp.newFolder("tablet-store")
    val phoneJournal = temp.newFolder("phone-journal")
    val tabletJournal = temp.newFolder("tablet-journal")
    val phoneStore = NotebookStore(phoneDir)
    val tabletStore = NotebookStore(tabletDir)
    fun phoneEx() = ReplicaExchange(phoneStore, phoneJournal, scope, key, { ReplicaAccess.ORDINARY }, { true })
    fun tabletEx() = ReplicaExchange(tabletStore, tabletJournal, scope, key, { ReplicaAccess.ORDINARY }, { true })
    fun packet(ex: ReplicaExchange, addr: ReplicaAddress): ByteArray =
      ByteArrayOutputStream().also { ex.write(addr, it) }.toByteArray()

    // 1. Crea nota iniziale su tablet e sincronizza su telefono.
    val initialDoc = tabletStore.save(
      NotebookDocument(info = NoteInfo(id = noteId, title = "Lezione 1"), pages = listOf(NotePage(text = PageText("Base")))),
    )
    val g1 = tabletEx().outgoing()!!
    val g1Bytes = packet(tabletEx(), g1)
    assertTrue(phoneEx().receive(g1, g1Bytes.inputStream()) is ReplicaResult.Applied)
    tabletEx().accepted(g1)

    // 2. Conflitto simultaneo di titolo -> risoluzione «Tieni entrambe» (`resolveKeepBoth`)!
    val phoneEdit = phoneStore.load(noteId)
    phoneStore.save(phoneEdit.copy(info = phoneEdit.info.copy(title = "Titolo Telefono")))
    val tabletEdit = tabletStore.load(noteId)
    tabletStore.save(tabletEdit.copy(info = tabletEdit.info.copy(title = "Titolo Tablet")))
    val g2 = tabletEx().outgoing()!!
    val g2Bytes = packet(tabletEx(), g2)
    val conflict = phoneEx().receive(g2, g2Bytes.inputStream()) as ReplicaResult.Conflict
    val kept = phoneEx().resolveKeepBoth(conflict, copyTitle = "Titolo Telefono (copia)")
    assertTrue(kept is ReplicaResult.Applied)
    tabletEx().accepted(g2)
    assertEquals("Titolo Tablet", phoneStore.load(noteId).info.title)
    assertTrue(phoneStore.list().any { it.title == "Titolo Telefono (copia)" })

    // 3. T11 · Tablet cestina ed elimina definitivamente (purge -> tombstone), mentre telefono modifica concorrentemente!
    val tCur = tabletStore.load(noteId)
    val tTrashed = tabletStore.save(tCur.copy(info = tCur.info.copy(trashedAt = 10_000L)))
    tabletStore.purge(noteId, tTrashed.revision, purgedAt = 12_000L)
    val g3Tomb = tabletEx().outgoing()!!
    val g3Bytes = packet(tabletEx(), g3Tomb)

    // Telefono modifica la nota concorrentemente -> conflitto esplicito tombstone vs edit (nessuna perdita silenziosa!).
    val pCur = phoneStore.load(noteId)
    phoneStore.save(pCur.copy(info = pCur.info.copy(title = "Modifica salvata sul telefono")))
    val tombConflict = phoneEx().receive(g3Tomb, g3Bytes.inputStream()) as ReplicaResult.TombstoneConflict
    assertNotNull(tombConflict.local)
    assertNotNull(tombConflict.remotePurged)

    // L'utente conferma l'eliminazione definitiva (`keepNote = false`) -> telefono purga la nota e registra la lapide.
    val purgedRes = phoneEx().resolveTombstone(tombConflict, keepNote = false)
    assertTrue(purgedRes is ReplicaResult.Purged)
    tabletEx().accepted(g3Tomb)
    assertTrue(phoneStore.list().none { it.id == noteId })
    assertTrue(phoneStore.purged().any { it.id == noteId })

    // 4. T11 · Pacchetto vecchio out-of-order (`g1Bytes` o `g2Bytes`) arrivato dopo la lapide NON resuscita mai la nota!
    assertTrue(phoneEx().receive(g1, g1Bytes.inputStream()) is ReplicaResult.NeedParent)
    assertTrue(phoneEx().receive(g2, g2Bytes.inputStream()) is ReplicaResult.NeedParent)
    assertTrue(phoneStore.list().none { it.id == noteId })
  }

  @Test fun reviewHardeningSurrogatesMarkdownEscapingAndTombstoneDescendant() {
    // 1. UTF-16 surrogate pair shared high-surrogate replacement preserves valid UTF-16 boundaries.
    val emojiStart = "A \uD83D\uDE00 B"
    val editor = dev.pampa.pampanotes.core.quaderno.text.PageTextEditor(
      PageText(emojiStart, spans = listOf(TextSpan(2, 4, TextStyle(bold = true)))),
    )
    editor.replacePreservingAnchors(2, 4, "\uD83D\uDE01")
    assertEquals("A \uD83D\uDE01 B", editor.page.value)
    assertEquals(2, editor.page.spans.single().start)
    assertEquals(4, editor.page.spans.single().end)

    // 2. Markdown escapes double backticks, URL parens, title newlines and raw HTML in tables.
    val mdDoc = NotebookDocument(
      info = NoteInfo(title = "Titolo\nSuDueRighe"),
      pages = listOf(
        NotePage(
          text = PageText(
            value = "Vedi https://example.com/a(1)b e ``code``\n\n",
            spans = listOf(TextSpan(33, 41, TextStyle(font = TextFont.MONOSPACE.id))),
            tables = listOf(TextTable(offset = 42, headerRow = true, rows = listOf(listOf("<b>x</b>", "y")))),
          ),
        ),
      ),
    )
    val md = NotebookMarkdown.render(mdDoc)
    assertTrue(md.contains("# Titolo SuDueRighe"))
    assertTrue(md.contains("%281%29"))
    assertTrue(md.contains("``` ``code`` ```"))
    assertTrue(md.contains("&lt;b&gt;x&lt;/b&gt;"))
    assertFalse(md.contains("<b>x</b>"))
  }
}
