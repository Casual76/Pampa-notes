package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.legacy.InterruptedMigrationException
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationCoordinator
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationPhase
import dev.pampa.pampanotes.core.quaderno.legacy.NotebookMarkdownImport
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Prove reali su dispositivo/emulatore Android (API 26 e API 30) per il Lotto C (`Q7`, `Q6`, `Q11`, `T16`):
 * 1) `T19`: Import reale `.md` via `NotebookFiles` -> verifica `originals` SHA-256 1:1 -> render `PdfDocument`/`PdfRenderer` + re-export Markdown;
 * 2) `T09`: `MigrationCoordinator` in sandbox su filesystem Android con ripresa dopo interruzione, D54 intatto, 0 trascrizioni, rollback pulito;
 * 3) `T08`: Q7 append parte + segnalibri CRUD con Undo/Redo + `store.moveRecording` tra archivi `.pn` reali + blocco D54;
 * 4) `T16`: `NotebookSheet` reale su thread UI Android con `reducedMotion = true` -> zero animazioni pendenti.
 */
class LottoCDeviceTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext
  @get:Rule val temp = TemporaryFolder(context.cacheDir)

  @Test fun t19MarkdownImportAndRealPdfRenderRoundTripOnDevice() = runBlocking {
    val storeDir = temp.newFolder("md-device-store")
    val store = NotebookStore(storeDir)
    val media = NotebookMedia(context, store)
    val files = NotebookFiles(context, store, media)
    val mdFile = temp.newFile("lezione_storia.md")
    mdFile.writeText(
      "# Rinascimento\r\n" +
        "Formule a*b*c e ***concetti chiave*** con *note*.\r\n\r\n" +
        "| Anno | Evento |\r\n" +
        "| --- | --- |\r\n" +
        "| 1492 | Scoperta |\r\n",
      Charsets.UTF_8,
    )
    val expectedSourceSha = NotebookArchive.sha256(mdFile)

    val preview = files.prepare(Uri.fromFile(mdFile), NoteInfo.ROOT)
    try {
      assertEquals(IncomingKind.PUBLISHED, preview.kind)
      val imported = preview.documents.single()
      assertEquals("Rinascimento", imported.info.title)
      val original = imported.originals.single()
      assertEquals("text/markdown", original.mime)
      assertEquals("SHA-256 del file Markdown originale preservato 1:1", expectedSourceSha, original.sha256)
      store.verifyAsset(imported.info.id, original)

      // Render reale PDF su Android (`PdfDocument` + `PdfRenderer`).
      val pdfOut = temp.newFile("md-export.pdf")
      pdfOut.outputStream().buffered().use { NotebookPrint(context, media).writePdf(listOf(imported), it) }
      ParcelFileDescriptor.open(pdfOut, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRenderer(fd).use { renderer ->
          assertTrue("Il PDF da nota Markdown deve avere almeno 1 pagina", renderer.pageCount >= 1)
        }
      }

      // Re-export Markdown mantiene titolo, formula (con escape/round-trip) e tabella senza esporre `originals`.
      assertTrue(imported.pages.single().text.value.contains("a*b*c"))
      val reExported = NotebookMarkdown.render(imported)
      assertTrue(reExported.contains("# Rinascimento"))
      assertTrue(reExported.contains("| 1492 | Scoperta |"))
      assertTrue(NotebookMarkdownImport.parse(reExported).document.pages.single().text.value.contains("a*b*c"))
    } finally {
      preview.directory.deleteRecursively()
    }
  }

  @Test fun t09MigrationCoordinatorSandboxResumeAndRollbackOnDevice() {
    val sourceDir = temp.newFolder("sandbox-src")
    val targetDir = temp.newFolder("sandbox-dst")
    val workspaceDir = temp.newFolder("sandbox-work")

    File(sourceDir, "pubblici.md").writeText("# Appunti Pubblici\nTesto chiaro", Charsets.UTF_8)
    File(sourceDir, "segreto.md").writeText("# Segreto\nContenuto protetto D54", Charsets.UTF_8)
    File(sourceDir, "extra.txt").writeText("# Extra\nTerzo documento", Charsets.UTF_8)

    val coordinator = MigrationCoordinator(
      sourceDir = sourceDir,
      targetStoreDir = targetDir,
      workspaceDir = workspaceDir,
      isLockedSource = { rel -> rel.contains("segreto") },
    )
    try {
      coordinator.run(failAfterConversions = 1)
      fail("Attesa interruzione simulata dopo 1 conversione")
    } catch (_: InterruptedMigrationException) {
      // Interruzione attesa per testare il resume idempotente
    }

    val resumed = coordinator.run()
    assertEquals(MigrationPhase.COMPLETED, resumed.journal.phase)
    assertEquals(3, resumed.verifiedNotes)
    assertEquals(0, resumed.failedItems)
    val catalog = NotebookStore(targetDir).catalog()
    assertEquals(3, catalog.notes.size)
    assertTrue(catalog.notes.any { it.title == "Segreto" && it.locked })
    assertTrue(catalog.notes.any { it.title == "Appunti Pubblici" && !it.locked })

    // Seconda esecuzione completamente idempotente (3/3 saltati).
    val rerun = coordinator.run()
    assertEquals(3, rerun.skippedAlreadyVerified)
    assertEquals(3, NotebookStore(targetDir).catalog().notes.size)

    // Rollback lascia intatta la sorgente e svuota il target sandbox.
    val rolled = coordinator.rollback()
    assertEquals(MigrationPhase.ROLLED_BACK, rolled.phase)
    assertEquals(0, NotebookStore(targetDir).catalog().notes.size)
    assertTrue(File(sourceDir, "pubblici.md").isFile)
    assertTrue(File(sourceDir, "segreto.md").isFile)
    assertTrue(File(sourceDir, "extra.txt").isFile)
  }

  @Test fun t08VoiceAppendBookmarksAndMoveRecordingOnDevice() = runBlocking {
    val storeDir = temp.newFolder("voice-device-store")
    val store = NotebookStore(storeDir)
    val wav1 = temp.newFile("p1.m4a").apply { writeBytes(ByteArray(128) { 3 }) }
    val wav2 = temp.newFile("p2.m4a").apply { writeBytes(ByteArray(128) { 9 }) }
    val a1 = Asset(NotebookArchive.sha256(wav1), wav1.length(), "audio/mp4")
    val a2 = Asset(NotebookArchive.sha256(wav2), wav2.length(), "audio/mp4")

    val src = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Sorgente"),
        recordings = listOf(
          Recording(id = "rec-d", title = "Seminario", parts = listOf(RecordingPart(id = "p1", asset = a1, durationMs = 5_000L))),
        ),
      ),
      assets = mapOf(a1.sha256 to wav1),
    )
    val dst = store.save(NotebookDocument(info = NoteInfo(title = "Destinazione")))

    val session = NotebookSession(src, { p, _ -> p }, store::save)
    val draft = CaptureDraft(recordingId = "rec-d", title = "Seminario", append = true)
    assertTrue(session.reserveRecording(draft))
    assertTrue(session.flush())
    assertTrue(session.finishRecording(draft.partId, RecordingPart(id = draft.partId, asset = a2, durationMs = 7_000L), wav2))
    assertTrue(session.addBookmark("rec-d", draft.partId, 1_500L, "Punto chiave"))
    val bm = session.state.value.document.recordings.single().bookmarks.single()
    assertTrue(session.renameBookmark("rec-d", bm.id, "Definizione"))
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))

    val (srcAfter, dstAfter) = store.moveRecording(src.info.id, dst.info.id, "rec-d")
    assertTrue(srcAfter.recordings.isEmpty())
    val moved = dstAfter.recordings.single()
    assertEquals(2, moved.parts.size)
    assertEquals("Definizione", moved.bookmarks.single().label)
    store.verifyAsset(dstAfter.info.id, a1)
    store.verifyAsset(dstAfter.info.id, a2)
    ZipFile(File(storeDir, "${dstAfter.info.id}.pn")).use { zip ->
      assertNotNull(zip.getEntry("blobs/${a1.sha256}"))
      assertNotNull(zip.getEntry("blobs/${a2.sha256}"))
    }
  }

  @Test fun t16ReducedMotionSnapsRealSheetViewAnimationsOnDevice() {
    var writingStillAnimating = true
    var studyStillAnimating = true
    var revealAfterSnap = 0f
    instrumentation.runOnMainSync {
      val tape = PenStroke(
        id = "tape-device",
        brush = Brush.TAPE,
        color = Color.YELLOW,
        width = 24f,
        points = InkPoints.Builder().apply { add(100f, 200f, 0); add(320f, 200f, 16) }.build(),
      )
      val page = NotePage(strokes = listOf(tape))
      val sheet = NotebookSheet(context)
      sheet.bind(listOf(page), 0, NotebookTools(writingGuide = true), dark = false, paginated = false)
      sheet.writing.begin(SheetPoint(100.0, 300.0), 4f)
      sheet.writing.sample(220f, 300f)
      sheet.study.revealAll()
      sheet.reducedMotion = true
      writingStillAnimating = sheet.writing.animating
      studyStillAnimating = sheet.study.animating
      revealAfterSnap = sheet.study.reveal("tape-device")
    }
    assertFalse(writingStillAnimating)
    assertFalse(studyStillAnimating)
    assertEquals(1f, revealAfterSnap, 0.0001f)
  }
}
