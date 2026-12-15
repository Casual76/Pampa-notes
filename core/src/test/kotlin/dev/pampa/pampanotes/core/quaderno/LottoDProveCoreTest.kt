package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.backup.BackupFolders
import dev.pampa.pampanotes.core.quaderno.backup.BackupLayout
import dev.pampa.pampanotes.core.quaderno.backup.BackupObjects
import dev.pampa.pampanotes.core.quaderno.backup.NotebookBackup
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationCoordinator
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.storage.AudioProjection
import dev.pampa.pampanotes.core.quaderno.storage.ImageProjection
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.ZipFile
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Lotto D · Suite di accettazione automatizzata per i criteri offline verificabili di `docs/quaderno/PROVE.md`:
 * - T24 · Confronto forense PN ripulito (singolo + raccolta) contro Backup completo + fail-closed su audio mancante.
 * - T21 · Isolamento cartelle protette, antenati mancanti/ciclici e note bloccate da ricerca/esportazione/backup.
 * - T08 · Cronologia vocale sintetica > 1 ora multi-parte con ancore inizio/metà/fine a deriva 0 ms e Undo segnalibri su disco.
 * - T10 · Resilienza a file `.pn` troncati e migrazione corrotta con rollback integrale senza toccare gli originali.
 * - T06 · Doppio ritaglio sullo stesso sorgente, riordino pagine, foglio bianco e assenza sorgente non distruttiva.
 */
class LottoDProveCoreTest {
  @get:Rule val temp = TemporaryFolder()

  private fun writeTempBlob(name: String, bytes: ByteArray): Pair<File, Asset> {
    val file = temp.newFile(name).apply { writeBytes(bytes) }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "application/octet-stream")
    return file to asset
  }

  private fun scanZipForMarkers(zipFile: File, markers: List<String>): Map<String, List<String>> {
    val hits = linkedMapOf<String, MutableList<String>>()
    ZipFile(zipFile).use { zip ->
      val entries = zip.entries()
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        val rawBytes = zip.getInputStream(entry).use { it.readBytes() }
        val text = String(rawBytes, StandardCharsets.ISO_8859_1)
        for (marker in markers) {
          if (text.contains(marker)) {
            hits.getOrPut(entry.name) { mutableListOf() }.add(marker)
          }
        }
      }
    }
    return hits
  }

  @Test fun t24ForensicCleanPnEliminatesAllExcludedCanariesWhileBackupRetainsHistory() {
    val storeDir = temp.newFolder("t24-store")
    val store = NotebookStore(storeDir)

    val cOldText = "CANARY_T24_DELETED_SENTENCE_881"
    val cOldStrokeId = "CANARY_T24_ERASED_STROKE_882"
    val cOutOfCrop = "CANARY_T24_OUT_OF_CROP_MARGIN_883"
    val cSamsungOrig = "CANARY_T24_SAMSUNG_ORIGINAL_884"
    val cOldTranscript = "CANARY_T24_SUPERSEDED_TRANSCRIPT_885"
    val cRemovedAudio = "CANARY_T24_REMOVED_RECORDING_886"
    val keepMarker = "KEEP_T24_CURRENT_EDITABLE_CONTENT"

    val (imgFile, imgBase) = writeTempBlob("photo.png", ("HEADER_VISIBLE_$cOutOfCrop").encodeToByteArray())
    val imgAsset = imgBase.copy(mime = "image/png")
    val (origFile, origBase) = writeTempBlob("orig.sdocx", cSamsungOrig.encodeToByteArray())
    val origAsset = origBase.copy(mime = "application/zip")
    val (keepAudio1File, keepAudio1Base) = writeTempBlob("keep1.m4a", "AUDIO_UNTRANSCRIBED_OK".encodeToByteArray())
    val keepAudio1 = keepAudio1Base.copy(mime = "audio/mp4")
    val (keepAudio2File, keepAudio2Base) = writeTempBlob("keep2.m4a", "AUDIO_TRANSCRIBED_OK".encodeToByteArray())
    val keepAudio2 = keepAudio2Base.copy(mime = "audio/mp4")
    val (removedAudioFile, removedAudioBase) = writeTempBlob("removed.m4a", cRemovedAudio.encodeToByteArray())
    val removedAudio = removedAudioBase.copy(mime = "audio/mp4")

    val keepStroke = PenStroke(
      id = "keep-stroke",
      brush = Brush.FOUNTAIN,
      color = 0xFF000000.toInt(),
      width = 4f,
      points = InkPoints.Builder().apply { add(40f, 40f, 0); add(200f, 90f, 20) }.build(),
      audio = AudioAnchor(partId = "p-keep-2", startMs = 42_000L),
    )
    val erasedStroke = PenStroke(
      id = cOldStrokeId,
      brush = Brush.FOUNTAIN,
      color = 0xFF000000.toInt(),
      width = 4f,
      points = InkPoints.Builder().apply { add(10f, 10f, 0); add(50f, 50f, 10) }.build(),
    )

    val croppedImg = PageImage(
      id = "img-cropped",
      asset = imgAsset,
      left = 40f,
      top = 120f,
      width = 200f,
      height = 160f,
      crop = Crop(left = 0.2f, top = 0.2f, right = 0.8f, bottom = 0.8f),
    )

    val vOld = RecordingVersion(id = "v-old", model = "Locale v1", text = cOldTranscript)
    val vCurrent = RecordingVersion(id = "v-cur", model = "Corretta", text = "Trascrizione finale $keepMarker")

    val recUntranscribed = Recording(
      id = "rec-untranscribed",
      title = "Solo audio",
      parts = listOf(RecordingPart(id = "p-keep-1", asset = keepAudio1, durationMs = 12_000L)),
    )
    val recEdited = Recording(
      id = "rec-edited",
      title = "Lezione corretta",
      parts = listOf(RecordingPart(id = "p-keep-2", asset = keepAudio2, durationMs = 95_000L)),
      versions = listOf(vOld, vCurrent),
      currentVersion = vCurrent.id,
    )
    val recRemoved = Recording(
      id = "rec-removed",
      title = "Da rimuovere",
      parts = listOf(RecordingPart(id = "p-rem", asset = removedAudio, durationMs = 8_000L)),
    )

    // Rev 1: include frase, tratto, audio da cancellare, originale Samsung e versione superata.
    val initial = store.save(
      NotebookDocument(
        info = NoteInfo(title = "T24 Principale"),
        pages = listOf(
          NotePage(
            text = PageText("$cOldText\n$keepMarker"),
            strokes = listOf(keepStroke, erasedStroke),
            images = listOf(croppedImg),
          ),
        ),
        recordings = listOf(recUntranscribed, recEdited, recRemoved),
        originals = listOf(origAsset),
      ),
      assets = mapOf(
        imgAsset.sha256 to imgFile,
        origAsset.sha256 to origFile,
        keepAudio1.sha256 to keepAudio1File,
        keepAudio2.sha256 to keepAudio2File,
        removedAudio.sha256 to removedAudioFile,
      ),
    )

    // Rev 2: cancella frase vecchia, tratto vecchio e registrazione rimossa (tenendo le due correnti).
    val updated = store.save(
      initial.copy(
        pages = listOf(
          initial.pages.single().copy(
            text = PageText(keepMarker),
            strokes = listOf(keepStroke),
          ),
        ),
        recordings = listOf(recUntranscribed, recEdited),
      ),
    )

    val secondNote = store.save(
      NotebookDocument(
        info = NoteInfo(title = "T24 Secondaria"),
        pages = listOf(NotePage(text = PageText("Seconda nota nella raccolta"))),
      ),
    )

    // Proiezione immagine ritagliata (con firma PNG reale) + proiezione audio pulita.
    val pngMagic = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
    val cleanCropProjection = ImageProjection { _, _, out ->
      out.write(pngMagic)
      out.write("CROPPED_PNG_CLEAN_PIXELS_ONLY".encodeToByteArray())
    }
    val cleanAudioProjection = AudioProjection { _, src, target ->
      src.copyTo(target, overwrite = true)
      "audio/mp4"
    }

    val singleOut = File(temp.newFolder("t24-out"), "single-clean.pn")
    store.export(listOf(updated.info.id), singleOut, audio = cleanAudioProjection, images = cleanCropProjection)
    val collectionOut = File(temp.newFolder("t24-coll"), "collection-clean.pn")
    store.export(listOf(updated.info.id, secondNote.info.id), collectionOut, audio = cleanAudioProjection, images = cleanCropProjection)

    val allExcludedCanaries = listOf(
      cOldText,
      cOldStrokeId,
      cOutOfCrop,
      cSamsungOrig,
      cOldTranscript,
      cRemovedAudio,
    )
    assertEquals(
      "T24 · Nessun marcatore escluso può sopravvivere nel PN singolo ripulito",
      emptyMap<String, List<String>>(),
      scanZipForMarkers(singleOut, allExcludedCanaries),
    )
    assertEquals(
      "T24 · Nessun marcatore escluso può sopravvivere nel PN raccolta ripulito",
      emptyMap<String, List<String>>(),
      scanZipForMarkers(collectionOut, allExcludedCanaries),
    )

    // Riapertura del PN ripulito su installazione pulita: resta modificabile, con entrambe le registrazioni e l'ancora!
    val cleanStore = NotebookStore(temp.newFolder("t24-clean-import"))
    val reimported = cleanStore.importCurrent(singleOut, NoteInfo.ROOT).single()
    val loaded = cleanStore.load(reimported.info.id)
    assertEquals(keepMarker, loaded.pages.single().text.value)
    assertEquals(1, loaded.pages.single().strokes.size)
    assertEquals(42_000L, loaded.pages.single().strokes.single().audio?.startMs)
    assertEquals(2, loaded.recordings.size)
    val reEditedRec = loaded.recordings.first { it.title == recEdited.title }
    assertEquals(1, reEditedRec.versions.size)
    assertEquals(vCurrent.text, reEditedRec.versions.single().text)
    assertTrue("Gli originali Samsung devono essere assenti dal PN ripulito", loaded.originals.isEmpty())
    assertEquals(Crop(), loaded.pages.single().images.single().crop)

    // Contrasto con il BACKUP completo: il backup DEVE invece conservare originale Samsung, ritaglio originale e versioni!
    val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    val backupDir = temp.newFolder("t24-backup")
    val backup = NotebookBackup(BackupObjects(backupDir, UUID.randomUUID(), UUID.randomUUID(), key) { true })
    val folders = BackupFolders(BackupLayout(LibraryPreferences(), emptySet()))
    val snapshot = backup.capture(store, folders = folders)
    val restoredDir = File(temp.newFolder("t24-restore-parent"), "restored-store")
    backup.restore(snapshot.id, restoredDir)
    val restoredStore = NotebookStore(File(restoredDir, "ordinary/notes"))
    val restoredDoc = restoredStore.load(updated.info.id)
    assertEquals("Il backup completo conserva l'originale Samsung", 1, restoredDoc.originals.size)
    assertEquals("Il backup completo conserva il ritaglio reversibile", croppedImg.crop, restoredDoc.pages.single().images.single().crop)
    assertEquals("Il backup completo conserva le versioni superate", 2, restoredDoc.recordings.first { it.id == recEdited.id }.versions.size)

    // Fail-closed su audio corrente mancante (dispositivo sorgente spento): l'export DEVE fallire senza pubblicare!
    val missingAudioDoc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Audio su peer spento"),
        recordings = listOf(
          Recording(parts = listOf(RecordingPart(id = "p-miss", asset = keepAudio1, durationMs = 5_000L))),
        ),
        missingMedia = setOf(keepAudio1.sha256),
      ),
    )
    val failedTarget = File(temp.newFolder("t24-fail"), "should-not-exist.pn")
    try {
      store.export(listOf(missingAudioDoc.info.id), failedTarget, audio = cleanAudioProjection)
      fail("T24 · L'export PN deve fallire se manca un audio corrente")
    } catch (_: Exception) {
      assertFalse("Nessun file parziale deve essere pubblicato", failedTarget.exists())
    }
  }

  @Test fun t21UncertainCyclicAndProtectedFoldersNeverLeakIntoSearchBackupOrExport() {
    val secretCanary = "CANARY_T21_PROTECTED_774"
    val store = NotebookStore(temp.newFolder("t21-store"))
    val index = NotebookSearchIndex(temp.newFolder("t21-index"))
    try {
      // 1. Gerarchia con cartella protetta, antenato mancante, ciclo A <-> B e cartella ricostruita.
      val prefs = LibraryPreferences(
        folders = mapOf(
          "prot-root" to LibraryFolder("Privata", NoteInfo.ROOT),
          "prot-child" to LibraryFolder("Esami", "prot-root"),
          "orphan-child" to LibraryFolder("Arrivata prima del genitore", "missing-parent"),
          "cyc-a" to LibraryFolder("Ciclo A", "cyc-b"),
          "cyc-b" to LibraryFolder("Ciclo B", "cyc-a"),
          "rebuilt" to LibraryFolder("Recuperata", NoteInfo.ROOT, reconstructed = true),
        ),
      )
      assertTrue(prefs.classified("prot-root"))
      assertTrue(prefs.classified("prot-child"))
      assertFalse("T21 · Antenato mancante è non classificato", prefs.classified("orphan-child"))
      assertFalse("T21 · Ciclo A<->B è non classificato", prefs.classified("cyc-a"))
      assertFalse("T21 · Cartella ricostruita è non classificata", prefs.classified("rebuilt"))

      val layout = BackupLayout(prefs, protectedRoots = setOf("prot-root"))
      assertTrue(layout.isProtected("prot-child"))
      assertThrows(IllegalArgumentException::class.java) { layout.isProtected("orphan-child") }
      assertThrows(IllegalArgumentException::class.java) { layout.isProtected("cyc-a") }
      assertThrows(IllegalArgumentException::class.java) { layout.validate() }

      // 2. Nota bloccata (D54) e nota con cartella incerta: MAI in ricerca, MAI esportate con policy stretta.
      val lockedDoc = store.save(
        NotebookDocument(
          info = NoteInfo(folderId = "prot-child", title = secretCanary, locked = true),
          pages = listOf(NotePage(text = PageText("Segreto $secretCanary"))),
        ),
      )
      val uncertainDoc = store.save(
        NotebookDocument(
          info = NoteInfo(folderId = "orphan-child", title = "Incerta"),
          pages = listOf(NotePage(text = PageText("Contenuto incerto"))),
        ),
      )
      index.upsert(lockedDoc)
      assertTrue("T21/D54 · Nota bloccata non deve mai comparire in NotebookSearchIndex", index.search(secretCanary).isEmpty)

      val exportOut = File(temp.newFolder("t21-out"), "blocked.pn")
      val strictAllowed: (NoteInfo) -> Boolean = { info -> !info.locked && prefs.classified(info.folderId) }
      assertThrows(SecurityException::class.java) { store.export(listOf(lockedDoc.info.id), exportOut, allowed = strictAllowed) }
      assertThrows(SecurityException::class.java) { store.export(listOf(uncertainDoc.info.id), exportOut, allowed = strictAllowed) }
      assertFalse(exportOut.exists())
    } finally {
      index.close()
    }
  }

  @Test fun t08OneHourMultiPartTimelineHasZeroDriftAndPreservesAnchorsAcrossEdits() {
    val store = NotebookStore(temp.newFolder("t08-store"))
    val (a1File, a1Base) = writeTempBlob("h1.m4a", ByteArray(64) { 1 })
    val (a2File, a2Base) = writeTempBlob("h2.m4a", ByteArray(64) { 2 })
    val p1 = RecordingPart(id = "part-1", asset = a1Base.copy(mime = "audio/mp4"), durationMs = 1_900_000L) // 31m 40s
    val p2 = RecordingPart(id = "part-2", asset = a2Base.copy(mime = "audio/mp4"), durationMs = 1_950_000L) // 32m 30s -> 64m 10s total
    val rec = Recording(
      id = "rec-1h",
      title = "Lezione Fisica 1h+",
      parts = listOf(p1, p2),
      bookmarks = listOf(
        Bookmark(id = "bm-start", label = "Inizio", audio = AudioAnchor(p1.id, 5_000L)),
        Bookmark(id = "bm-mid", label = "Metà", audio = AudioAnchor(p1.id, 1_850_000L)),
        Bookmark(id = "bm-end", label = "Fine", audio = AudioAnchor(p2.id, 1_910_000L)),
      ),
    )
    val sStart = PenStroke(
      id = "st-start", brush = Brush.FOUNTAIN, color = 0xFF000000.toInt(), width = 4f,
      points = InkPoints.Builder().apply { add(40f, 100f, 0); add(180f, 100f, 20) }.build(),
      audio = AudioAnchor(p1.id, 5_000L),
    )
    val sMid = PenStroke(
      id = "st-mid", brush = Brush.FOUNTAIN, color = 0xFF000000.toInt(), width = 4f,
      points = InkPoints.Builder().apply { add(40f, 300f, 0); add(180f, 300f, 20) }.build(),
      audio = AudioAnchor(p1.id, 1_850_000L),
    )
    val sEnd = PenStroke(
      id = "st-end", brush = Brush.FOUNTAIN, color = 0xFF000000.toInt(), width = 4f,
      points = InkPoints.Builder().apply { add(40f, 500f, 0); add(180f, 500f, 20) }.build(),
      audio = AudioAnchor(p2.id, 1_910_000L),
    )
    val doc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "T08 1h"),
        pages = listOf(NotePage(strokes = listOf(sStart, sMid, sEnd))),
        recordings = listOf(rec),
      ),
      assets = mapOf(p1.asset.sha256 to a1File, p2.asset.sha256 to a2File),
    )

    val totalDuration = doc.recordings.single().parts.sumOf { it.durationMs }
    assertTrue("T08 · Durata >= 1 ora", totalDuration >= 3_600_000L)
    val index = ListeningIndex(doc)
    val pageId = doc.pages.single().id
    val hitStart = index.hit(pageId, 100f, 100f, 24f)
    val hitMid = index.hit(pageId, 100f, 300f, 24f)
    val hitEnd = index.hit(pageId, 100f, 500f, 24f)
    assertEquals(AudioAnchor(p1.id, 5_000L), hitStart.single())
    assertEquals(AudioAnchor(p1.id, 1_850_000L), hitMid.single())
    assertEquals(AudioAnchor(p2.id, 1_910_000L), hitEnd.single())

    // Aggiunta segnalibro -> flush su disco -> Undo -> flush su disco: non alterano mai durate né ancore dei tratti.
    val session = NotebookSession(doc, { p, _ -> p }, store::save)
    try {
      assertTrue(session.addBookmark(rec.id, p2.id, 1_000_000L, "Formula finale"))
      runBlocking { assertTrue(session.flush()) }
      assertEquals(4, store.load(doc.info.id).recordings.single().bookmarks.size)
      session.undo()
      runBlocking { assertTrue(session.flush()) }
      val reloaded = store.load(doc.info.id)
      assertEquals(3, reloaded.recordings.single().bookmarks.size)
      assertEquals(totalDuration, reloaded.recordings.single().parts.sumOf { it.durationMs })
      assertEquals(1_910_000L, reloaded.pages.single().strokes.last().audio?.startMs)
    } finally {
      runBlocking { session.flush() }
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun t10TruncatedPnAndCorruptMigrationNeverCorruptCommittedNotesOrOriginals() {
    val storeDir = temp.newFolder("t10-store")
    val store = NotebookStore(storeDir)
    val committed = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Nota Confermata"),
        pages = listOf(NotePage(text = PageText("Stato durevole integro"))),
      ),
    )

    // 1. File .pn troncato a metà: l'import deve fallire pulito lasciando intatta la nota confermata.
    val goodExport = File(temp.newFolder("t10-src"), "good.pn")
    store.export(listOf(committed.info.id), goodExport)
    val truncated = File(temp.newFolder("t10-trunc"), "truncated.pn").apply {
      val all = goodExport.readBytes()
      writeBytes(all.copyOf(all.size / 2))
    }
    assertThrows(Exception::class.java) { store.importCurrent(truncated, NoteInfo.ROOT) }
    assertEquals("Stato durevole integro", store.load(committed.info.id).pages.single().text.value)

    // 2. Migrazione sandbox con un file valido + uno corrotto: nessun originale toccato, rollback integrale!
    val migSrc = temp.newFolder("t10-mig-src")
    val migTarget = temp.newFolder("t10-mig-target")
    val migWork = temp.newFolder("t10-mig-work")
    val goodMd = File(migSrc, "valida.md").apply { writeText("# Valida\nTesto ok") }
    val corruptPn = File(migSrc, "rotta.pn").apply { writeBytes(truncated.readBytes()) }
    val goodMdShaBefore = NotebookArchive.sha256(goodMd)
    val corruptPnShaBefore = NotebookArchive.sha256(corruptPn)

    val coordinator = MigrationCoordinator(migSrc, migTarget, migWork)
    val result = coordinator.run()
    assertEquals("Un file corrotto deve produrre 1 elemento fallito esplicito", 1, result.failedItems)
    assertEquals("L'originale valido resta bit-identico", goodMdShaBefore, NotebookArchive.sha256(goodMd))
    assertEquals("L'originale corrotto resta bit-identico", corruptPnShaBefore, NotebookArchive.sha256(corruptPn))

    coordinator.rollback()
    val targetStore = NotebookStore(migTarget)
    assertTrue("Dopo rollback il target deve risultare pulito", targetStore.catalog().notes.isEmpty())
  }

  @Test fun t06DualCropsOfSameAssetPageReorderAndMissingSourceNonDeletion() {
    val store = NotebookStore(temp.newFolder("t06-store"))
    val (imgFile, imgBase) = writeTempBlob("shared.png", ByteArray(128) { it.toByte() })
    val imgAsset = imgBase.copy(mime = "image/png")
    val (pdfFile, pdfBase) = writeTempBlob("slides.pdf", "%PDF-1.4\n%%EOF".encodeToByteArray())
    val pdfAsset = pdfBase.copy(mime = "application/pdf")

    val cropA = PageImage("img-a", imgAsset, 20f, 40f, 180f, 120f, crop = Crop(0f, 0f, 0.5f, 1f))
    val cropB = PageImage("img-b", imgAsset, 240f, 40f, 180f, 120f, crop = Crop(0.5f, 0f, 1f, 1f))
    val pdfStroke = PenStroke(
      id = "pdf-ink", brush = Brush.FOUNTAIN, color = 0xFF000000.toInt(), width = 3f,
      points = InkPoints.Builder().apply { add(50f, 50f, 0); add(150f, 120f, 16) }.build(),
    )
    val page1 = NotePage(id = "p-pdf", pdf = PdfBackground(pdfAsset, index = 0), strokes = listOf(pdfStroke), images = listOf(cropA, cropB))
    val blankPage = NotePage(id = "p-blank", paper = Paper.GRID)

    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "T06 Sorgenti"),
        paginated = true,
        pages = listOf(page1, blankPage),
      ),
      assets = mapOf(imgAsset.sha256 to imgFile, pdfAsset.sha256 to pdfFile),
    )

    // 1. Modifica ritaglio A e riordina mettendo il foglio bianco davanti alla pagina PDF:
    //    ritaglio B resta intatto e l'inchiostro resta solidale al suo fondale PDF!
    val modifiedA = cropA.copy(crop = Crop(0.1f, 0.1f, 0.4f, 0.9f))
    val reordered = store.save(
      saved.copy(
        pages = listOf(blankPage, page1.copy(images = listOf(modifiedA, cropB))),
      ),
    )
    val reloaded = store.load(reordered.info.id)
    assertEquals("p-blank", reloaded.pages[0].id)
    assertEquals("p-pdf", reloaded.pages[1].id)
    assertEquals(pdfAsset, reloaded.pages[1].pdf?.asset)
    assertEquals(listOf("pdf-ink"), reloaded.pages[1].strokes.map { it.id })
    assertEquals(Crop(0.1f, 0.1f, 0.4f, 0.9f), reloaded.pages[1].images.first { it.id == "img-a" }.crop)
    assertEquals("Il secondo ritaglio non si fonde né cambia", Crop(0.5f, 0f, 1f, 1f), reloaded.pages[1].images.first { it.id == "img-b" }.crop)

    // 2. Fonte PDF remota mancante (`missingMedia` su nota arrivata senza media):
    //    salvare una modifica non cancella mai il riferimento né l'annotazione!
    val remoteMissing = store.save(
      NotebookDocument(
        info = NoteInfo(title = "T06 Remota senza PDF"),
        paginated = true,
        pages = listOf(NotePage(id = "p-rem-pdf", pdf = PdfBackground(pdfAsset, index = 0), strokes = listOf(pdfStroke))),
        missingMedia = setOf(pdfAsset.sha256),
      ),
    )
    val afterMissingEdit = store.save(remoteMissing.copy(info = remoteMissing.info.copy(title = "T06 Aggiornato")))
    val verifiedMissing = store.load(afterMissingEdit.info.id)
    assertEquals(pdfAsset, verifiedMissing.pages.single().pdf?.asset)
    assertTrue(pdfAsset.sha256 in verifiedMissing.missingMedia)
    assertEquals(1, verifiedMissing.pages.single().strokes.size)
  }
}
