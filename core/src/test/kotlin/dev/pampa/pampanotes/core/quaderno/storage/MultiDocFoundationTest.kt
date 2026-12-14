package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MultiDocFoundationTest {

  private fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

  private fun writeFutureArchive(
    target: File,
    id: String,
    kind: String,
    title: String,
    version: Int = 2,
    headerKind: String? = kind,
    profile: String = "PRIVATE",
    bodyJson: String = """{"futureSchema":true,"cells":[["A1","42"]]}""",
    extraHeaderField: String = "",
    extraInfoField: String = "",
    folderId: String = NoteInfo.ROOT,
    trashedAt: Long? = null,
    revision: Long = 3L,
  ) {
    val bodyBytes = bodyJson.toByteArray(Charsets.UTF_8)
    val bodyHash = sha256(bodyBytes)
    val trashPart = if (trashedAt == null) "" else ""","trashedAt":$trashedAt"""
    val kindPart = if (kind == DocumentKind.NOTE) "" else ""","kind":"$kind""""
    val infoJson = """{"id":"$id","title":"$title","folderId":"$folderId","createdAt":1000,"updatedAt":2000,"pinned":false,"tags":[],"cover":null,"conversion":null$trashPart$kindPart$extraInfoField}"""
    val indexLine = """{"info":$infoJson,"revision":$revision,"content":"$bodyHash"}""" + "\n"
    val headerKindPart = if (headerKind == null) "" else ""","kind":"$headerKind""""
    val headerJson = """{"format":"${PampaNoteContainer.MAGIC}","version":$version,"profile":"$profile","notes":1,"blobs":1$headerKindPart$extraHeaderField}"""
    ZipOutputStream(target.outputStream().buffered()).use { zip ->
      zip.putNextEntry(ZipEntry(PampaNoteContainer.chunk(0)))
      zip.write(indexLine.toByteArray(Charsets.UTF_8))
      zip.closeEntry()
      zip.putNextEntry(ZipEntry("blobs/$bodyHash"))
      zip.write(bodyBytes)
      zip.closeEntry()
      zip.putNextEntry(ZipEntry(PampaNoteContainer.HEADER))
      zip.write(headerJson.toByteArray(Charsets.UTF_8))
      zip.closeEntry()
    }
  }

  @Test fun noteKindDefaultsToNoteAndOmitsKindFieldForByteCompatibility() {
    val dir = Files.createTempDirectory("pn-multidoc-compat-").toFile()
    try {
      val store = NotebookStore(dir)
      val saved = store.save(NotebookDocument(info = NoteInfo(title = "Appunti")))
      assertEquals(DocumentKind.NOTE, saved.info.kind)
      val file = File(dir, "${saved.info.id}.pn")
      ZipFile(file).use { zip ->
        val chunk = zip.getInputStream(zip.getEntry(PampaNoteContainer.chunk(0))).readBytes().decodeToString()
        val header = zip.getInputStream(zip.getEntry(PampaNoteContainer.HEADER)).readBytes().decodeToString()
        assertFalse("Il tipo predefinito 'note' deve restare omesso dal JSON", chunk.contains("\"kind\""))
        assertFalse("L'intestazione di una nota v2 deve restare compatibile al byte", header.contains("\"kind\""))
      }
      val loaded = store.load(saved.info.id)
      assertEquals(saved, loaded)
      val inspection = store.inspect(saved.info.id)
      assertTrue(inspection.supported)
      assertEquals(2, inspection.containerVersion)
      assertEquals(DocumentKind.NOTE, inspection.info.kind)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test fun futureKindsAndContainerVersionsAreCatalogedUntouchedAndNeverOverwritten() {
    val dir = Files.createTempDirectory("pn-multidoc-forward-").toFile()
    val indexDir = Files.createTempDirectory("pn-multidoc-index-").toFile()
    val exportOut = File.createTempFile("pn-multidoc-export-", ".pn")
    try {
      val store = NotebookStore(dir)
      val note = store.save(NotebookDocument(info = NoteInfo(title = "Lezione Fisica")))

      val sheetId = newId()
      val sheetFile = File(dir, "$sheetId.pn")
      writeFutureArchive(
        target = sheetFile,
        id = sheetId,
        kind = DocumentKind.SHEET,
        title = "Bilancio Laboratorio",
        extraHeaderField = ""","engineFeature":"sheets-v1"""",
        extraInfoField = ""","sheetCount":3""",
      )
      val sheetShaBefore = NotebookArchive.sha256(sheetFile)

      val slidesId = newId()
      val slidesFile = File(dir, "$slidesId.pn")
      writeFutureArchive(
        target = slidesFile,
        id = slidesId,
        kind = DocumentKind.SLIDES,
        title = "Seminario Meccanica",
        bodyJson = """{"slides":[{"aspect":"16:9","objects":[]}]}""",
      )
      val slidesShaBefore = NotebookArchive.sha256(slidesFile)

      val v3NoteId = newId()
      val v3File = File(dir, "$v3NoteId.pn")
      writeFutureArchive(
        target = v3File,
        id = v3NoteId,
        kind = DocumentKind.NOTE,
        headerKind = DocumentKind.NOTE,
        title = "Nota Futura V3",
        version = 3,
        extraHeaderField = ""","futureHeaderFlag":true""",
      )
      val v3ShaBefore = NotebookArchive.sha256(v3File)

      val catalog = store.catalog()
      assertEquals("Nessun documento futuro deve finire in unreadable", 0, catalog.unreadable)
      assertEquals(setOf(note.info.id, sheetId, slidesId, v3NoteId), catalog.notes.map { it.id }.toSet())
      assertEquals(setOf(sheetId, slidesId, v3NoteId), catalog.unsupported)
      assertEquals(DocumentKind.SHEET, catalog.notes.single { it.id == sheetId }.kind)
      assertEquals(DocumentKind.SLIDES, catalog.notes.single { it.id == slidesId }.kind)
      assertEquals(3L, catalog.revisions[sheetId])

      // Lettura leggera di sola intestazione/indice.
      val sheetInspection = store.inspect(sheetId)
      assertFalse(sheetInspection.supported)
      assertEquals(DocumentKind.SHEET, sheetInspection.info.kind)
      assertEquals(2, sheetInspection.containerVersion)
      val v3Inspection = store.inspect(v3NoteId)
      assertFalse(v3Inspection.supported)
      assertEquals(3, v3Inspection.containerVersion)

      // Qualunque operazione di lettura/modifica/export/anteprima/sovrascrittura deve rifiutare con UnsupportedDocument.
      for (unsupportedId in listOf(sheetId, slidesId, v3NoteId)) {
        val info = catalog.notes.single { it.id == unsupportedId }
        assertThrows(UnsupportedDocument::class.java) { store.load(unsupportedId) }
        assertThrows(UnsupportedDocument::class.java) { store.duplicate(unsupportedId, "Copia") }
        assertThrows(UnsupportedDocument::class.java) { store.revisions(listOf(unsupportedId)) }
        assertThrows(UnsupportedDocument::class.java) { store.previewWithMedia(info) }
        assertThrows(UnsupportedDocument::class.java) { store.export(listOf(unsupportedId), exportOut) }
        assertThrows(UnsupportedDocument::class.java) {
          store.save(NotebookDocument(info = NoteInfo(id = unsupportedId, title = "Sovrascritta"), revision = 3L))
        }
      }

      // Ricerca, indice N5 e scansione registrazioni saltano in modo pulito i documenti futuri senza errori.
      assertEquals(setOf(note.info.id), store.search("Fisica"))
      assertEquals(emptySet<String>(), store.search("Bilancio"))
      assertNull(store.loadSearchable(sheetId))
      assertNull(store.loadSearchable(v3NoteId))
      assertEquals(emptySet<String>(), store.recordingsOnly(listOf(sheetId, slidesId, v3NoteId)))
      NotebookSearchIndex(indexDir).use { index ->
        val report = index.sync(store)
        assertEquals(0, report.unreadable)
        assertEquals(1, report.indexedCount)
        assertEquals(setOf(note.info.id), report.eligibleIds)
      }

      // Backup integrale non puo pubblicare una generazione parziale o corrompere il file futuro.
      assertThrows(UnsupportedDocument::class.java) { store.backupRevisions() }

      // Anche un file portatile CURRENT con versione 3 o kind=sheet viene riconosciuto come futuro e non legacy.
      val portableV3 = File(dir.parentFile, "portable-v3-${newId()}.pn")
      try {
        writeFutureArchive(
          target = portableV3,
          id = newId(),
          kind = DocumentKind.SHEET,
          title = "Export Futuro",
          version = 3,
          profile = "CURRENT",
          revision = 0L,
        )
        assertTrue(NotebookArchive.isNativeVersionTwoOrNewer(portableV3))
        assertEquals(3, NotebookArchive.containerVersion(portableV3))
        assertThrows(UnsupportedDocument::class.java) { NotebookArchive.readCurrent(portableV3) }
      } finally {
        portableV3.delete()
      }

      // Verifica finale: 0 byte toccati su tutti i documenti futuri!
      assertEquals(sheetShaBefore, NotebookArchive.sha256(sheetFile))
      assertEquals(slidesShaBefore, NotebookArchive.sha256(slidesFile))
      assertEquals(v3ShaBefore, NotebookArchive.sha256(v3File))
    } finally {
      dir.deleteRecursively()
      indexDir.deleteRecursively()
      exportOut.delete()
    }
  }

  @Test fun malformedKindsAndMismatchedHeadersAreRejectedAsUnreadable() {
    val dir = Files.createTempDirectory("pn-multidoc-bad-").toFile()
    try {
      val badKindId = newId()
      writeFutureArchive(
        target = File(dir, "$badKindId.pn"),
        id = badKindId,
        kind = "../escape",
        headerKind = "../escape",
        title = "Bad Kind",
      )
      val mismatchId = newId()
      writeFutureArchive(
        target = File(dir, "$mismatchId.pn"),
        id = mismatchId,
        kind = DocumentKind.SHEET,
        headerKind = DocumentKind.SLIDES,
        title = "Header Mismatch",
      )
      val oldVerId = newId()
      writeFutureArchive(
        target = File(dir, "$oldVerId.pn"),
        id = oldVerId,
        kind = DocumentKind.NOTE,
        headerKind = null,
        title = "Old V1",
        version = 1,
      )
      val catalog = NotebookStore(dir).catalog()
      assertEquals(emptyList<NoteInfo>(), catalog.notes)
      assertEquals(3, catalog.unreadable)
      assertThrows(IllegalArgumentException::class.java) { NoteInfo(kind = "UPPER") }
      assertThrows(IllegalArgumentException::class.java) { NoteInfo(kind = "") }
      assertThrows(IllegalArgumentException::class.java) {
        NotebookDocument(info = NoteInfo(kind = DocumentKind.SHEET)).validate()
      }
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test fun insertPageAndContinueTextPreserveLandscapeAndWidescreenDimensions() = runBlocking {
    val slide = NotePage(width = 1920f, height = 1080f, paper = Paper.GRID).withShortSideRuling()
    val doc = NotebookDocument(pages = listOf(slide), paginated = true)
    val session = NotebookSession(doc) { value, _ -> value.copy(revision = value.revision + 1) }

    session.insertPage()
    val afterInsert = session.state.value.document.pages
    assertEquals(2, afterInsert.size)
    assertEquals(1920f, afterInsert[1].width, 0.01f)
    assertEquals(1080f, afterInsert[1].height, 0.01f)
    assertEquals(Paper.GRID, afterInsert[1].paper)
    assertEquals(PaperSpacing.SHORT_SIDE, afterInsert[1].attributes[PaperSpacing.BASIS])

    // continueText con offset > 0 conserva anch'esso il formato 16:9 / orizzontale.
    val landscapeWithText = NotePage(
      width = 1528f,
      height = 1080f,
      paper = Paper.RULED,
      text = PageText("Riga uno\nRiga due"),
    ).withShortSideRuling()
    val textSession = NotebookSession(NotebookDocument(pages = listOf(landscapeWithText), paginated = true)) { v, _ ->
      v.copy(revision = v.revision + 1)
    }
    textSession.continueText(9)
    val continued = textSession.state.value.document.pages
    assertEquals(2, continued.size)
    assertEquals(1528f, continued[1].width, 0.01f)
    assertEquals(1080f, continued[1].height, 0.01f)

    // Convertendo una nota continua alta 5000 in pagine, la nuova pagina nasce nel formato A4 standard (1528).
    val continuous = NotePage(width = 1080f, height = 5000f)
    val scrollSession = NotebookSession(NotebookDocument(pages = listOf(continuous), paginated = false)) { v, _ ->
      v.copy(revision = v.revision + 1)
    }
    scrollSession.insertPage()
    val converted = scrollSession.state.value.document.pages
    assertEquals(2, converted.size)
    assertEquals(1080f, converted[1].width, 0.01f)
    assertEquals(1528f, converted[1].height, 0.01f)
  }

  @Test fun orderedObjectsReturnsCanonicalLayerOrder() {
    val img = PageImage(asset = Asset("a".repeat(64), 100L, "image/png"), left = 0f, top = 0f, width = 100f, height = 100f)
    val pts = InkPoints.Builder().apply { add(10f, 10f, 0, 0.5f) }.build()
    val pen = PenStroke(brush = Brush.FOUNTAIN, points = pts)
    val tape = PenStroke(brush = Brush.TAPE, points = pts)
    val page = NotePage(images = listOf(img), strokes = listOf(tape, pen))
    val ordered = page.orderedObjects()
    assertEquals(listOf(img.id, pen.id, tape.id), ordered.map { it.id })
    assertEquals(
      listOf(PageObjectLayer.IMAGE, PageObjectLayer.INK_BEHIND_TEXT, PageObjectLayer.INK_FOREGROUND),
      ordered.map { it.layer },
    )
  }

  @Test fun pendingAndRollbackSidecarsOnFutureDocumentLeaveDiskUntouchedAndVisible() {
    val dir = Files.createTempDirectory("pn-multidoc-recover-").toFile()
    try {
      val sheetId = newId()
      val sheetFile = File(dir, "$sheetId.pn")
      writeFutureArchive(sheetFile, sheetId, DocumentKind.SHEET, "Bilancio Interrotto")
      val shaBefore = NotebookArchive.sha256(sheetFile)
      // Simula sidecar `.pending` e `.next` lasciati da un salvataggio interrotto di una versione più nuova.
      val pendingFile = File(sheetFile.path + ".pending").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
      val nextFile = File(sheetFile.path + ".next").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }
      val pendingBefore = NotebookArchive.sha256(pendingFile)
      val nextBefore = NotebookArchive.sha256(nextFile)

      val store = NotebookStore(dir)
      val catalog = store.catalog()
      assertEquals(0, catalog.unreadable)
      assertEquals(setOf(sheetId), catalog.unsupported)
      assertEquals(1, catalog.notes.size)
      assertFalse(store.inspect(sheetId).supported)

      // Zero byte mutati né sul `.pn` né sui sidecar `.pending` / `.next`.
      assertEquals(shaBefore, NotebookArchive.sha256(sheetFile))
      assertEquals(pendingBefore, NotebookArchive.sha256(pendingFile))
      assertEquals(nextBefore, NotebookArchive.sha256(nextFile))
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test fun securityChecksRunBeforeUnsupportedDocumentAndBackupChecksHeaderKind() {
    val dir = Files.createTempDirectory("pn-multidoc-sec-").toFile()
    try {
      val lockedSheetId = newId()
      val lockedSheetFile = File(dir, "$lockedSheetId.pn")
      writeFutureArchive(
        target = lockedSheetFile,
        id = lockedSheetId,
        kind = DocumentKind.SHEET,
        title = "Segreto",
        extraInfoField = ""","locked":true,"cover":"FUTURE_COVER_2027"""",
        version = 105,
      )
      val store = NotebookStore(dir)
      val catalog = store.catalog()
      assertEquals("Anche con cover enum sconosciuto e version > 99 deve restare leggibile in catalogo", 0, catalog.unreadable)
      val info = catalog.notes.single()
      assertTrue(info.locked)
      assertNull(info.cover)
      assertEquals(105, store.inspect(lockedSheetId).containerVersion)

      // High #3: `allowed` / `locked` / `trashedAt` devono scattare PRIMA di `UnsupportedDocument`.
      assertThrows(SecurityException::class.java) {
        store.revisions(listOf(lockedSheetId)) { !it.locked }
      }
      assertThrows(SecurityException::class.java) {
        store.previewWithMedia(info)
      }
      assertThrows(SecurityException::class.java) {
        ZipFile(lockedSheetFile).use { zip ->
          NotebookArchive.orderSummary(zip, lockedSheetId, allowed = { !it.locked })
        }
      }

      // High #4: `readBackup` rifiuta mismatch `header.kind != info.kind` e lancia `UnsupportedDocument` su tipi futuri.
      val savedNote = store.save(NotebookDocument(info = NoteInfo(title = "Normale")))
      val noteFile = File(dir, "${savedNote.info.id}.pn")
      val entries = linkedMapOf<String, ByteArray>()
      ZipFile(noteFile).use { zip ->
        for (e in zip.entries()) entries[e.name] = zip.getInputStream(e).readBytes()
      }
      val tamperedHeader = entries.getValue(PampaNoteContainer.HEADER).decodeToString()
        .replace("}", ""","kind":"slides"}""").toByteArray(Charsets.UTF_8)
      val tampered = entries.toMutableMap().apply { put(PampaNoteContainer.HEADER, tamperedHeader) }
      assertThrows(IllegalArgumentException::class.java) {
        NotebookArchive.readBackup(tampered.mapValues { it.value.size.toLong() }) { tampered.getValue(it) }
      }
      val futureEntries = linkedMapOf<String, ByteArray>()
      ZipFile(lockedSheetFile).use { zip ->
        for (e in zip.entries()) futureEntries[e.name] = zip.getInputStream(e).readBytes()
      }
      assertThrows(UnsupportedDocument::class.java) {
        NotebookArchive.readBackup(futureEntries.mapValues { it.value.size.toLong() }) { futureEntries.getValue(it) }
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
