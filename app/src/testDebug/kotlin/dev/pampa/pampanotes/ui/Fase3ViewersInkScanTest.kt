package dev.pampa.pampanotes.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.feedback.FluidFeedbackModules
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ink.FluidInkEditorTags
import dev.antigravity.fluidengine.ink.FluidInkExport
import dev.antigravity.fluidengine.ink.FluidInkInput
import dev.antigravity.fluidengine.ink.FluidInkLicenses
import dev.antigravity.fluidengine.ink.FluidInkPointsBuilder
import dev.antigravity.fluidengine.ink.FluidInkSheet
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.antigravity.fluidengine.ink.FluidInkTool
import dev.antigravity.fluidengine.scan.FluidScanLicenses
import dev.antigravity.fluidengine.scan.FluidScanResult
import dev.antigravity.fluidengine.scan.FluidScanTags
import dev.antigravity.fluidengine.scan.FluidStillScanCamera
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLanguage
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPagePassword
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageSource
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.antigravity.fluidengine.viewer.FluidViewerExtensions
import dev.antigravity.fluidengine.viewer.FluidViewerRegistry
import dev.antigravity.fluidengine.viewer.office.FluidOfficeLicenses
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfLicenses
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.importing.PdfTextExtractor
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.importing.FluidPdfTextBackend
import dev.pampa.pampanotes.ui.ink.InkAnnotationController
import dev.pampa.pampanotes.ui.ink.InkAnnotationScreen
import dev.pampa.pampanotes.ui.ink.InkAnnotationUiState
import dev.pampa.pampanotes.ui.ink.InkSessionStore
import dev.pampa.pampanotes.ui.ink.InkTarget
import dev.pampa.pampanotes.ui.nav.Routes
import dev.pampa.pampanotes.ui.scan.DocumentScanController
import dev.pampa.pampanotes.ui.scan.DocumentScanEvent
import dev.pampa.pampanotes.ui.scan.DocumentScanScreen
import dev.pampa.pampanotes.ui.scan.ScanSaveFormat
import dev.pampa.pampanotes.ui.settings.PampaLicenses
import dev.pampa.pampanotes.ui.theme.PampaTheme
import dev.pampa.pampanotes.ui.viewer.InkSidecarPayload
import dev.pampa.pampanotes.ui.viewer.NoteAttachmentSaver
import dev.pampa.pampanotes.ui.viewer.SourceViewerScreen
import dev.pampa.pampanotes.ui.viewer.SourceViewerUiState
import dev.pampa.pampanotes.ui.viewer.SourceViewerViewModel
import dev.pampa.pampanotes.ui.viewer.VIEWER_CURRENT_SOURCE_ID
import dev.pampa.pampanotes.ui.viewer.ViewerSourceItem
import dev.pampa.pampanotes.ui.viewer.isAnnotatableSource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Fase3ViewersInkScanTest {

  @get:Rule
  val rule = createComposeRule()

  // -----------------------------------------------------------------------------------------------
  // 1. Famiglie viewer, D-03 (niente OCR), rimozione PdfBox, feedback+ink e licenze IT/EN
  // -----------------------------------------------------------------------------------------------

  @Test
  fun viewerRegistry_registersPdfOfficeDataAndExcludesOcrPerD03() {
    val familyIds = FluidViewerRegistry.families.map { it.id }.toSet()
    assertTrue("Manca famiglia pdf: $familyIds", "pdf" in familyIds)
    assertTrue("Manca famiglia office: $familyIds", "office" in familyIds)
    assertTrue("Manca famiglia data: $familyIds", "data" in familyIds)

    val extensionIds = FluidViewerExtensions.extensions.map { it.id }.toSet()
    assertFalse("engine-viewer-ocr deve restare escluso (D-03)", "ocr" in extensionIds)
  }

  @Test
  fun pdfBoxRemovedAndFeedbackInkAutoActivatedAndLicensesLocalized() {
    val hasPdfBox = runCatching { Class.forName("com.tom_roush.pdfbox.pdmodel.PDDocument") }.isSuccess
    assertFalse("pdfbox-android deve essere rimosso dal classpath", hasPdfBox)

    assertTrue("engine-feedback deve attivare automaticamente src/ink/kotlin", FluidFeedbackModules.hasInk)
    assertTrue("engine-feedback deve attivare automaticamente src/diagnostics/kotlin", FluidFeedbackModules.hasDiagnostics)

    val names = PampaLicenses.map { it.name }.toSet()
    FluidPdfLicenses.forEach { assertTrue("Manca licenza PDF: ${it.name}", it.name in names) }
    FluidOfficeLicenses.forEach { assertTrue("Manca licenza Office: ${it.name}", it.name in names) }
    FluidInkLicenses.forEach { assertTrue("Manca licenza Ink: ${it.name}", it.name in names) }
    FluidScanLicenses.forEach { assertTrue("Manca licenza Scan: ${it.name}", it.name in names) }

    val previous = Locale.getDefault()
    try {
      Locale.setDefault(Locale.US)
      val enLicenses = PampaLicenses
      val inkRole = enLicenses.first { it.name.contains("Jetpack Ink", ignoreCase = true) }.role
      val camRole = enLicenses.first { it.name.contains("CameraX", ignoreCase = true) }.role
      assertTrue("Ruolo Jetpack Ink in EN deve essere inglese: $inkRole", inkRole.contains("Low-latency"))
      assertTrue("Ruolo CameraX in EN deve essere inglese: $camRole", camRole.contains("document scanner"))
    } finally {
      Locale.setDefault(previous)
    }
  }

  // -----------------------------------------------------------------------------------------------
  // 2. FluidPdfTextBackend: multi-pagina, paragrafi da box, pagina densa saltata, limite 300
  // -----------------------------------------------------------------------------------------------

  @Test
  fun pdfTextBackend_handlesMultiPageParagraphsDenseSkipPartialLockedScannedAndCorrupt() = runBlocking {
    val dummy = File("/tmp/test.pdf")

    // Multi-pagina con CRLF normalizzato e separatore di paragrafo
    val multiBackend = FluidPdfTextBackend.forTesting {
      fakePdfHandle(pages = listOf("Pagina 1\r\nRiga 2", "  ", "Pagina 3"))
    }
    val ok = PdfTextExtractor(multiBackend).extract(dummy, "test.pdf")
    assertEquals(SourceStatus.OK, ok.status)
    assertEquals("Pagina 1\nRiga 2\n\nPagina 3", ok.text)

    // Interruzioni di paragrafo ricostruite dalle coordinate verticali dei glifi
    val paragraphLayout = layoutWithLineRects(
      listOf(
        "Prima riga" to (0.10f to 0.13f),
        "Seconda riga vicina" to (0.14f to 0.17f),
        "Nuovo paragrafo" to (0.24f to 0.27f),
      ),
    )
    assertEquals(
      "Prima riga\nSeconda riga vicina\n\nNuovo paragrafo",
      FluidPdfTextBackend.formatPageLayout(paragraphLayout),
    )

    // Una pagina molto densa che fallisce (es. Binder limit) NON fa perdere le altre pagine
    val denseSkipHandle = object : FluidPdfTextBackend.PdfPagesHandle {
      override val pageCount: Int = 3
      override val locked: Boolean = false
      override suspend fun pageLayout(index: Int): FluidPageTextLayout = when (index) {
        0 -> plainLayout("Capitolo 1")
        1 -> throw RuntimeException("TransactionTooLargeException")
        else -> plainLayout("Capitolo 3")
      }
      override fun close() = Unit
    }
    val denseSkip = PdfTextExtractor(FluidPdfTextBackend.forTesting { denseSkipHandle }).extract(dummy, "denso.pdf")
    assertEquals(SourceStatus.PARTIAL, denseSkip.status)
    assertEquals("Capitolo 1\n\nCapitolo 3", denseSkip.text)
    assertEquals("1 pagina saltata", denseSkip.detail)

    // Oltre MAX_PAGES -> PARTIAL
    val hugePages = List(305) { i -> "Testo pagina ${i + 1}" }
    val partial = PdfTextExtractor(FluidPdfTextBackend.forTesting { fakePdfHandle(pages = hugePages) })
      .extract(dummy, "lungo.pdf")
    assertEquals(SourceStatus.PARTIAL, partial.status)
    assertEquals("Prime 300 pagine di 305", partial.detail)
    assertTrue(partial.text.contains("Testo pagina 300"))
    assertFalse(partial.text.contains("Testo pagina 301"))

    // PDF cifrato con password -> FAILED
    val locked = PdfTextExtractor(FluidPdfTextBackend.forTesting { fakePdfHandle(pages = emptyList(), locked = true) })
      .extract(dummy, "protetto.pdf")
    assertEquals(SourceStatus.FAILED, locked.status)
    assertTrue(locked.detail.orEmpty().contains("password", ignoreCase = true))

    // PDF di sole scansioni (senza testo) -> FAILED
    val scanned = PdfTextExtractor(FluidPdfTextBackend.forTesting { fakePdfHandle(pages = listOf("", "   ")) })
      .extract(dummy, "scansione.pdf")
    assertEquals(SourceStatus.FAILED, scanned.status)
    assertEquals("", scanned.text)

    // PDF corrotto -> FAILED senza propagare eccezione
    val corrupt = PdfTextExtractor(FluidPdfTextBackend.forTesting { throw IOException("corrotto") })
      .extract(dummy, "rotto.pdf")
    assertEquals(SourceStatus.FAILED, corrupt.status)
    assertTrue(corrupt.detail.orEmpty().contains("corrotto"))
  }

  // -----------------------------------------------------------------------------------------------
  // 3. NoteAttachmentSaver, InkSessionStore (.ink sidecar + PDF condiviso), sweep orphan/cache
  // -----------------------------------------------------------------------------------------------

  @Test
  fun attachmentSaverAndInkSessionStore_handleAtomicitySidecarsSharedPdfAndSweep() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appFiles = AppFiles(context)
    val inUse = FilesInUse()
    val sourceDao = mockk<SourceDao>(relaxed = true)
    val noteRepo = mockk<NoteRepository>(relaxed = true)
    val savedEntities = mutableListOf<SourceEntity>()
    var heldDuringWrite = false

    coEvery { sourceDao.upsert(any()) } answers {
      val entity = firstArg<SourceEntity>()
      heldDuringWrite = inUse.current().contains(FilesInUse.source(entity.storedFileName!!))
      savedEntities += entity
    }

    val saver = NoteAttachmentSaver(appFiles, sourceDao, noteRepo, inUse)
    val sampleStroke = FluidInkStroke(
      id = 1L,
      tool = FluidInkTool.Pen,
      color = Color.Black,
      size = 4f,
      points = FluidInkPointsBuilder(2).apply {
        add(10f, 15f, 0f)
        add(20f, 30f, 100f)
      }.build(),
      input = FluidInkInput.Stylus,
    )
    var sidecarReadyBeforeUpsert = false
    coEvery { sourceDao.upsert(any()) } answers {
      val entity = firstArg<SourceEntity>()
      heldDuringWrite = inUse.current().contains(FilesInUse.source(entity.storedFileName!!))
      sidecarReadyBeforeUpsert = appFiles.inkFile(entity.id).exists() && appFiles.inkMetaFile(entity.id).exists()
      savedEntities += entity
    }
    val created = saver.saveNewSource(
      noteId = "n1",
      displayName = "appunti (annotato).png",
      mime = "image/png",
      kind = SourceKind.IMAGE,
      inkSidecar = InkSidecarPayload(strokes = listOf(sampleStroke), baseSourceId = "orig-1"),
    ) { out ->
      out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4))
    }

    assertTrue("FilesInUse deve proteggere il file durante la scrittura/upsert", heldDuringWrite)
    assertTrue("Sidecar .ink e .base devono esistere prima dell'upsert in Room", sidecarReadyBeforeUpsert)
    assertTrue("FilesInUse deve essere rilasciato al termine", inUse.current().isEmpty())
    assertEquals(1, savedEntities.size)
    val storedFile = appFiles.sourceFile(created.storedFileName!!)
    assertTrue(storedFile.exists())
    assertEquals(8L, created.sizeBytes)
    assertTrue(created.sha256.length == 64)
    coVerify(exactly = 1) { noteRepo.touch("n1") }

    // Nome annotato non raddoppia il suffisso e preserva JPEG per foto lossy
    assertEquals(
      "lezione (annotato).pdf",
      NoteAttachmentSaver.annotatedDisplayName("lezione.pdf", "annotato", "pdf"),
    )
    assertEquals(
      "lezione (annotato).pdf",
      NoteAttachmentSaver.annotatedDisplayName("lezione (annotato).pdf", "annotato", "pdf"),
    )
    assertTrue(InkAnnotationController.isLossyPhotoSource(created.copy(mime = "image/jpeg", originalName = "foto.jpg")))
    assertFalse(InkAnnotationController.isLossyPhotoSource(created))

    // Sidecar `.ink` + `.base` obbligatori, bozza vuota vs assente, ordine revisioni e lease PDF
    val store = InkSessionStore(appFiles)
    val loadedSidecar = store.loadEditableSidecar(created.id)
    assertNotNull(loadedSidecar)
    assertEquals("orig-1", loadedSidecar!!.baseSourceId)
    assertEquals(1, loadedSidecar.strokes.size)

    // Se `.base` manca, il sidecar viene scartato (mai riaperto per errore come foglio bianco)
    val metaBackup = appFiles.inkMetaFile(created.id).readText()
    assertTrue(appFiles.inkMetaFile(created.id).delete())
    assertNull("Sidecar senza .base non deve essere caricato come schizzo bianco", store.loadEditableSidecar(created.id))
    appFiles.inkMetaFile(created.id).writeText(metaBackup)

    assertNull("Senza bozza salvata loadDraft deve restituire null", store.loadDraft("sess-1"))
    store.saveDraft("sess-1", revision = 1, strokes = listOf(sampleStroke))
    assertEquals(1, store.loadDraft("sess-1")?.size)
    // Una bozza esplicitamente svuotata resta non-null (`emptyList()`) e ignora revisioni piu' vecchie
    store.saveDraft("sess-1", revision = 2, strokes = emptyList())
    store.saveDraft("sess-1", revision = 1, strokes = listOf(sampleStroke))
    val emptyDraft = store.loadDraft("sess-1")
    assertNotNull("Cancellare tutti i tratti deve restare una bozza vuota non-null", emptyDraft)
    assertTrue(emptyDraft!!.isEmpty())
    store.clearDraft("sess-1")
    assertNull(store.loadDraft("sess-1"))

    val lockedPageSource = fakeSharedPageSource(locked = true)
    store.registerSharedPdf("n1", "pdf-1", lockedPageSource)
    assertNull("Un PDF bloccato da password non deve essere condiviso", store.sharedPdf("n1", "pdf-1"))
    val unlockedPageSource = fakeSharedPageSource(locked = false)
    store.registerSharedPdf("n1", "pdf-1", unlockedPageSource)
    assertNotNull("Un PDF sbloccato deve essere condiviso dal visore a Ink", store.sharedPdf("n1", "pdf-1"))
    var invalidated = false
    val lease = store.acquireSharedPdfLease("n1", "pdf-1") { invalidated = true }
    assertNotNull(lease)
    assertTrue(InkSessionStore.SharedKey("n1", "pdf-1") in store.leasedKeys.value)
    store.unregisterSharedPdf("n1", "pdf-1", unlockedPageSource)
    assertTrue("Smontare il visore deve notificare il lease attivo", invalidated)
    lease!!.release()
    assertFalse(InkSessionStore.SharedKey("n1", "pdf-1") in store.leasedKeys.value)
    assertNull(store.sharedPdf("n1", "pdf-1"))
    store.registerSharedPdf("n1", "pdf-1", unlockedPageSource)
    store.unregisterSharedPdf("n1", "pdf-1")
    assertNull("clearSharedPdf senza istanza deve rimuovere voci stantie", store.sharedPdf("n1", "pdf-1"))

    // Errore in scrittura -> nessun file orfano ne' riga DB
    var threw = false
    try {
      saver.saveNewSource("n1", "vuoto.pdf", "application/pdf", SourceKind.PDF) { /* vuoto */ }
    } catch (_: IOException) {
      threw = true
    }
    assertTrue(threw)
    assertTrue(inUse.current().isEmpty())
    assertEquals(1, savedEntities.size)

    // Se `notes.touch` fallisce dopo `sources.upsert`, il file committato resta su disco
    coEvery { noteRepo.touch("n1") } throws IOException("touch failed")
    val kept = saver.saveNewSource("n1", "schizzo.png", "image/png", SourceKind.IMAGE) { out ->
      out.write(byteArrayOf(1, 2, 3, 4))
    }
    val keptFile = appFiles.sourceFile(kept.storedFileName!!)
    assertTrue("Il file committato in Room non deve essere cancellato se touch fallisce", keptFile.exists())
    assertTrue(inUse.current().isEmpty())

    // Sweep cache scansioni abbandonate
    val staleScanDir = File(context.cacheDir, "fluid-scan/abandoned-session").apply {
      mkdirs()
      File(this, "foto-1.jpg").writeBytes(byteArrayOf(1, 2, 3))
      setLastModified(System.currentTimeMillis() - 48 * 60 * 60_000L)
    }
    assertTrue(appFiles.sweepCaptureCaches() >= 1)
    assertFalse("Le scansioni abbandonate >24h devono essere pulite", staleScanDir.exists())

    storedFile.delete()
    keptFile.delete()
    appFiles.inkFile(created.id).delete()
    appFiles.inkMetaFile(created.id).delete()
    Unit
  }

  // -----------------------------------------------------------------------------------------------
  // 4. SourceViewerViewModel: scope stabile, chiusura se mancante, niente salti pager su sync
  // -----------------------------------------------------------------------------------------------

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun sourceViewerViewModel_keepsStableOrderAnchorsOnDeleteAndClosesWhenMissing() = runBlocking {
    val testMain = UnconfinedTestDispatcher()
    Dispatchers.setMain(testMain)
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appFiles = AppFiles(context)
    val inUse = FilesInUse()
    val inkStore = InkSessionStore(appFiles)
    val f1 = appFiles.sourceFile("vm-doc1.pdf").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46)) }
    val f2 = appFiles.sourceFile("vm-doc2.pdf").apply { writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46)) }
    val fNew = appFiles.sourceFile("vm-docNew.pdf").apply { writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46)) }
    val hw1File = appFiles.sourceFile("vm-hw1.png").apply { writeBytes(byteArrayOf(1, 2)) }
    val hw2File = appFiles.sourceFile("vm-hw2.png").apply { writeBytes(byteArrayOf(3, 4)) }
    try {
      withTimeout(10_000L) {
      val doc1 = SourceEntity("doc-1", "n1", SourceKind.PDF, "doc1.pdf", "application/pdf", 4L, "a".repeat(64), f1.name, importedAt = 10L)
      val doc2 = SourceEntity("doc-2", "n1", SourceKind.PDF, "doc2.pdf", "application/pdf", 4L, "b".repeat(64), f2.name, importedAt = 20L)
      val docNew = SourceEntity("doc-new", "n1", SourceKind.PDF, "new.pdf", "application/pdf", 4L, "c".repeat(64), fNew.name, importedAt = 30L)
      val hw1 = SourceEntity("hw-1", "n1", SourceKind.IMAGE, "p1.png", "image/png", 2L, "d".repeat(64), hw1File.name, importedAt = 2L, derivedFromId = "sdocx-1")
      val hw2 = SourceEntity("hw-2", "n1", SourceKind.IMAGE, "p2.png", "image/png", 2L, "e".repeat(64), hw2File.name, importedAt = 3L, derivedFromId = "sdocx-1")

      // 1) Se `initialSourceId` manca gia' al primo evento, chiude invece di aprire un altro allegato
      val daoMissing = mockk<SourceDao>()
      every { daoMissing.observeByNote("n1") } returns MutableStateFlow(listOf(doc1))
      val vmMissing = SourceViewerViewModel(
        SavedStateHandle(mapOf("noteId" to "n1", "sourceId" to "deleted-id")),
        daoMissing,
        appFiles,
        inUse,
        inkStore,
      )
      assertTrue(vmMissing.uiState.first { !it.loading }.items.isEmpty())

      // 2) Nuovo allegato in testa da sync (DESC): entra in coda e non sposta il pager corrente
      val flowDocs = MutableStateFlow(listOf(doc2, doc1))
      val daoDocs = mockk<SourceDao>()
      every { daoDocs.observeByNote("n1") } returns flowDocs
      val docsHandle = SavedStateHandle(mapOf("noteId" to "n1", "sourceId" to "doc-1"))
      val vmDocs = SourceViewerViewModel(
        docsHandle,
        daoDocs,
        appFiles,
        inUse,
        inkStore,
      )
      val firstState = vmDocs.uiState.first { !it.loading }
      assertEquals(listOf("doc-2", "doc-1"), firstState.items.map { it.source.id })
      assertEquals(1, firstState.initialIndex)
      assertEquals("doc-1", docsHandle.get<String>(VIEWER_CURRENT_SOURCE_ID))
      val initialAnchor = firstState.anchorRevision

      // Finche' Ink tiene un lease su un PDF della nota, uno sync che rimuove allegati NON
      // cambia la lista esposta (impedendo la chiusura del renderer PDFium condiviso)
      val sharedPdf = fakeSharedPageSource(locked = false)
      vmDocs.replaceSharedPdf("doc-1", sharedPdf)
      val activeLease = inkStore.acquireSharedPdfLease("n1", "doc-1")!!
      flowDocs.value = emptyList()
      assertEquals(
        "Con lease Ink attivo la lista del visore deve restare congelata",
        listOf("doc-2", "doc-1"),
        vmDocs.uiState.value.items.map { it.source.id },
      )
      flowDocs.value = listOf(docNew, doc2, doc1)
      activeLease.release()
      val afterSyncInsert = vmDocs.uiState.first { it.items.size == 3 }
      assertEquals(listOf("doc-2", "doc-1", "doc-new"), afterSyncInsert.items.map { it.source.id })
      assertEquals(1, afterSyncInsert.initialIndex)
      assertEquals("Nuovo elemento in coda non deve cambiare anchorRevision", initialAnchor, afterSyncInsert.anchorRevision)

      // Sostituire o cambiare pagina pulisce le vecchie registrazioni, ma un `settledPage` sulla
      // stessa fonte conserva la registrazione attiva (non revoca il lease del PDF appena selezionato)
      vmDocs.clearSharedPdfsExcept("doc-1")
      val keptLease = inkStore.acquireSharedPdfLease("n1", "doc-1")
      assertNotNull("settledPage sulla stessa fonte deve mantenere la registrazione", keptLease)
      keptLease!!.release()

      val otherPdf = fakeSharedPageSource(locked = false)
      vmDocs.replaceSharedPdf("doc-new", otherPdf)
      assertNull(
        "La registrazione precedente deve essere rimossa per evitare PDF chiusi dal pager",
        inkStore.acquireSharedPdfLease("n1", "doc-1"),
      )
      val newLease = inkStore.acquireSharedPdfLease("n1", "doc-new")
      assertNotNull(newLease)
      newLease!!.release()
      vmDocs.clearSharedPdfsExcept("doc-1")
      assertNull("Passare a un'altra pagina deve rimuovere la registrazione della pagina precedente", inkStore.acquireSharedPdfLease("n1", "doc-new"))

      vmDocs.onPageChanged(2)
      assertEquals("doc-new", docsHandle.get<String>(VIEWER_CURRENT_SOURCE_ID))
      vmDocs.onPageChanged(1)
      assertEquals("doc-1", docsHandle.get<String>(VIEWER_CURRENT_SOURCE_ID))

      // 3) Se un elemento PRIMA del corrente viene eliminato, `anchorRevision` sale e mantiene `doc-1`
      flowDocs.value = listOf(docNew, doc1)
      val afterEarlierDelete = vmDocs.uiState.first { it.items.size == 2 }
      assertEquals(listOf("doc-1", "doc-new"), afterEarlierDelete.items.map { it.source.id })
      assertEquals(0, afterEarlierDelete.initialIndex)
      assertTrue("Rimozione prima del documento aperto deve riancorare il pager", afterEarlierDelete.anchorRevision > initialAnchor)

      // 4) Scope scrittura a mano preservato anche dopo la rimozione della prima pagina
      val flowHw = MutableStateFlow(listOf(doc1, hw1, hw2))
      val daoHw = mockk<SourceDao>()
      every { daoHw.observeByNote("n1") } returns flowHw
      val vmHw = SourceViewerViewModel(
        SavedStateHandle(mapOf("noteId" to "n1", "sourceId" to "hw-1")),
        daoHw,
        appFiles,
        inUse,
        inkStore,
      )
      assertEquals(listOf("hw-1", "hw-2"), vmHw.uiState.first { !it.loading }.items.map { it.source.id })
      flowHw.value = listOf(doc1, hw2)
      assertEquals(listOf("hw-2"), vmHw.uiState.first { it.items.size == 1 }.items.map { it.source.id })
      }
    } finally {
      listOf(f1, f2, fNew, hw1File, hw2File).forEach { it.delete() }
      Dispatchers.resetMain()
    }
    Unit
  }

  // -----------------------------------------------------------------------------------------------
  // 5. SourceViewerScreen: apertura in-app + tasto Annota solo sui tipi annotabili
  // -----------------------------------------------------------------------------------------------

  @Test
  fun sourceViewer_showsAnnotateForPdfAndImageAndHidesForPlainText() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val annotateLabel = context.getString(R.string.viewer_annotate)

    val pdfSource = SourceEntity(
      id = "src-pdf",
      noteId = "n1",
      kind = SourceKind.PDF,
      originalName = "dispensa.pdf",
      mime = "application/pdf",
      sizeBytes = 128L,
      sha256 = "a".repeat(64),
      storedFileName = "src-pdf.pdf",
      importedAt = 1_000L,
    )
    val csvSource = SourceEntity(
      id = "src-csv",
      noteId = "n1",
      kind = SourceKind.TEXT,
      originalName = "dati.csv",
      mime = "text/csv",
      sizeBytes = 32L,
      sha256 = "b".repeat(64),
      storedFileName = "src-csv.csv",
      importedAt = 1_000L,
    )
    assertTrue(isAnnotatableSource(pdfSource))
    assertFalse(isAnnotatableSource(csvSource))

    val imgFile = File(context.cacheDir, "viewer-test.png").apply {
      outputStream().use { out ->
        Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, out)
      }
    }
    val imgSource = SourceEntity(
      id = "src-img",
      noteId = "n1",
      kind = SourceKind.IMAGE,
      originalName = "lavagna.png",
      mime = "image/png",
      sizeBytes = imgFile.length(),
      sha256 = "c".repeat(64),
      storedFileName = imgFile.name,
      importedAt = 1_000L,
    )
    var annotatedId: String? = null

    rule.setContent {
      TestFluidRoot {
        SourceViewerScreen(
          state = SourceViewerUiState(
            noteId = "n1",
            items = listOf(ViewerSourceItem(imgSource, imgFile)),
            initialIndex = 0,
            loading = false,
          ),
          onBack = {},
          onAnnotate = { id, _ -> annotatedId = id },
        )
      }
    }

    rule.onNodeWithContentDescription(annotateLabel).assertIsDisplayed().performClick()
    assertEquals("src-img", annotatedId)
    imgFile.delete()
  }

  // -----------------------------------------------------------------------------------------------
  // 6. InkAnnotationScreen (`engine-ink`): foglio bianco A4 + export PNG valido
  // -----------------------------------------------------------------------------------------------

  @Test
  fun inkAnnotationScreen_opensBlankSketchEditorAndExportsValidPng() {
    var doneSheet: FluidInkSheet? = null
    var doneStrokes: List<FluidInkStroke>? = null

    rule.setContent {
      TestFluidRoot {
        InkAnnotationScreen(
          state = InkAnnotationUiState(noteId = "n1", target = InkTarget.BlankSketch()),
          onCancel = {},
          onDone = { sheet, strokes ->
            doneSheet = sheet
            doneStrokes = strokes
          },
        )
      }
    }

    rule.onNodeWithTag(FluidInkEditorTags.Editor).assertIsDisplayed()
    rule.onNodeWithTag(FluidInkEditorTags.Done).assertIsDisplayed().performClick()
    rule.waitForIdle()

    assertNotNull(doneSheet)
    assertNotNull(doneStrokes)

    val png = ByteArrayOutputStream()
    val exported = runBlocking {
      FluidInkExport.drawing(
        strokes = doneStrokes!!,
        output = png,
        size = doneSheet!!.size,
        scale = 1f,
        background = Color.White,
        cropToContent = false,
      )
    }
    assertEquals("image/png", exported.mimeType)
    assertTrue(png.size() > 0)
  }

  // -----------------------------------------------------------------------------------------------
  // 7. DocumentScanScreen & Controller: scanner incorporato + creazione nuova nota + PDF/Immagini
  // -----------------------------------------------------------------------------------------------

  @Test
  fun documentScanScreen_embedsScannerAndControllerCreatesNewNoteForPdfOrImages() {
    assertTrue(Routes.isDetail(Routes.SOURCE_VIEWER))
    assertTrue(Routes.isDetail(Routes.INK))
    assertTrue(Routes.isDetail(Routes.SCAN))
    assertEquals("note/n1/source/s1", Routes.sourceViewer("n1", "s1"))
    assertEquals("note/n1/ink", Routes.ink("n1"))
    assertEquals("note/n1/ink?sourceId=s1", Routes.ink("n1", "s1"))
    assertEquals("note/n1/scan", Routes.scan("n1"))

    var cancelled = false
    val stillCamera = FluidStillScanCamera(
      sheets = listOf { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888) },
      dispatcher = Dispatchers.Main.immediate,
    )

    rule.setContent {
      TestFluidRoot {
        DocumentScanScreen(
          camera = stillCamera,
          onCancel = { cancelled = true },
          onDone = {},
        )
      }
    }

    rule.onNodeWithTag(FluidScanTags.Scanner).assertIsDisplayed()
    rule.onNodeWithTag(FluidScanTags.Shutter).assertIsDisplayed()
    rule.onNodeWithTag(FluidScanTags.Cancel).assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertTrue(cancelled)

    // Controller senza noteId crea una nuova nota nella cartella di ripiego e salva JPEG o PDF
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appFiles = AppFiles(context)
    val inUse = FilesInUse()
    val sourceDao = mockk<SourceDao>(relaxed = true)
    val noteRepo = mockk<NoteRepository>(relaxed = true)
    val folderRepo = mockk<FolderRepository>(relaxed = true)
    val saved = mutableListOf<SourceEntity>()
    coEvery { sourceDao.upsert(any()) } answers { saved += firstArg<SourceEntity>() }
    coEvery { folderRepo.all() } returns emptyList()
    coEvery { folderRepo.create(any(), any(), any(), any(), any(), any()) } returns FolderEntity(
      id = "f-scan",
      name = "Scansioni",
      createdAt = 1L,
      updatedAt = 1L,
    )
    coEvery { noteRepo.create("f-scan", any(), any(), any(), any()) } returns NoteEntity(
      id = "n-new",
      folderId = "f-scan",
      title = "Lavagna",
      createdAt = 1L,
      updatedAt = 1L,
    )
    val img1 = File(context.cacheDir, "scan-page-1.jpg").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2)) }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    try {
      // Fallimento in copia durante scansione dalla Home: ZERO note/cartelle/fonti create
      val missingFile = File(context.cacheDir, "scan-missing-page.jpg").apply { delete() }
      val failingNoteRepo = mockk<NoteRepository>(relaxed = true)
      val failingFolderRepo = mockk<FolderRepository>(relaxed = true)
      val failingSourceDao = mockk<SourceDao>(relaxed = true)
      val failingController = DocumentScanController(
        noteId = null,
        folderId = null,
        attachmentSaver = NoteAttachmentSaver(appFiles, failingSourceDao, failingNoteRepo, inUse),
        notes = failingNoteRepo,
        folders = failingFolderRepo,
        scope = scope,
      )
      failingController.saveScan(
        context = context,
        result = FluidScanResult(
          pdf = null,
          images = emptyList(),
          pageCount = 2,
          title = "Scansione rotta",
          pdfFile = null,
          imageFiles = listOf(img1, missingFile),
        ),
        fallbackTitle = "Scansione",
        defaultFolderName = "Scansioni",
        pageSummary = "2 pagine scansionate",
      )
      val failedEvent = runBlocking { failingController.events.first() }
      assertTrue("Errore di lettura deve emettere SaveFailed", failedEvent is DocumentScanEvent.SaveFailed)
      coVerify(exactly = 0) { failingFolderRepo.create(any(), any(), any(), any(), any(), any()) }
      coVerify(exactly = 0) { failingNoteRepo.create(any(), any(), any(), any(), any()) }
      coVerify(exactly = 0) { failingSourceDao.upsert(any()) }
      assertTrue(inUse.current().isEmpty())

      // Anche un secondo file vuoto (0 byte) durante lo staging annulla l'intero batch: zero note e zero file orfani
      val emptyPage = File(context.cacheDir, "scan-empty-page.jpg").apply { writeBytes(ByteArray(0)) }
      val sourcesBefore = appFiles.sources.listFiles()?.map { it.name }?.toSet().orEmpty()
      try {
        failingController.saveScan(
          context = context,
          result = FluidScanResult(
            pdf = null,
            images = emptyList(),
            pageCount = 2,
            title = "Scansione vuota",
            pdfFile = null,
            imageFiles = listOf(img1, emptyPage),
          ),
          fallbackTitle = "Scansione",
          defaultFolderName = "Scansioni",
          pageSummary = "2 pagine scansionate",
        )
        val emptyEvent = runBlocking { failingController.events.first() }
        assertTrue("Seconda pagina vuota deve annullare tutto il batch", emptyEvent is DocumentScanEvent.SaveFailed)
        coVerify(exactly = 0) { failingFolderRepo.create(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { failingNoteRepo.create(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { failingSourceDao.upsert(any()) }
        assertEquals(
          "Nessun file sorgente parziale deve restare su disco",
          sourcesBefore,
          appFiles.sources.listFiles()?.map { it.name }?.toSet().orEmpty(),
        )
        assertTrue(inUse.current().isEmpty())
      } finally {
        emptyPage.delete()
      }

      val scanPdf = File(context.cacheDir, "scan-doc.pdf").apply { writeBytes(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D)) }
      val dualResult = FluidScanResult(
        pdf = null,
        images = emptyList(),
        pageCount = 1,
        title = "Lavagna",
        pdfFile = scanPdf,
        imageFiles = listOf(img1),
      )
      try {
        val controller = DocumentScanController(
          noteId = null,
          folderId = null,
          attachmentSaver = NoteAttachmentSaver(appFiles, sourceDao, noteRepo, inUse),
          notes = noteRepo,
          folders = folderRepo,
          scope = scope,
        )
        // Scelta esplicita Immagini da risultato PdfAndImages
        controller.offerResult(dualResult)
        assertNotNull(controller.pendingResult.value)
        controller.saveScan(
          context = context,
          result = dualResult,
          fallbackTitle = "Scansione",
          defaultFolderName = "Scansioni",
          pageSummary = "1 pagina scansionata",
          format = ScanSaveFormat.IMAGES,
        )
        assertNull(controller.pendingResult.value)
        val imgEvent = runBlocking { controller.events.first() } as DocumentScanEvent.Saved
        assertEquals("n-new", imgEvent.noteId)
        assertTrue(imgEvent.createdNewNote)
        assertEquals(1, saved.size)
        assertEquals(SourceKind.IMAGE, saved.first().kind)
        appFiles.sourceFile(saved.first().storedFileName!!).delete()

        // Scelta esplicita PDF dallo stesso risultato PdfAndImages
        controller.saveScan(
          context = context,
          result = dualResult,
          fallbackTitle = "Scansione",
          defaultFolderName = "Scansioni",
          pageSummary = "1 pagina scansionata",
          format = ScanSaveFormat.PDF,
        )
        val pdfEvent = runBlocking { controller.events.first() } as DocumentScanEvent.Saved
        assertEquals("n-new", pdfEvent.noteId)
        assertEquals(2, saved.size)
        assertEquals(SourceKind.PDF, saved.last().kind)
        appFiles.sourceFile(saved.last().storedFileName!!).delete()
      } finally {
        scanPdf.delete()
      }
    } finally {
      scope.cancel()
      img1.delete()
    }
  }

  // -----------------------------------------------------------------------------------------------
  // Helpers
  // -----------------------------------------------------------------------------------------------

  private fun plainLayout(text: String): FluidPageTextLayout =
    FluidPageTextLayout(text, FloatArray(text.length * 4))

  private fun layoutWithLineRects(lines: List<Pair<String, Pair<Float, Float>>>): FluidPageTextLayout {
    val full = lines.joinToString("\n") { it.first }
    val boxes = FloatArray(full.length * 4)
    var cursor = 0
    for ((text, yRange) in lines) {
      val (top, bottom) = yRange
      for (i in text.indices) {
        val at = (cursor + i) * 4
        boxes[at] = 0.1f
        boxes[at + 1] = top
        boxes[at + 2] = 0.2f
        boxes[at + 3] = bottom
      }
      cursor += text.length + 1
    }
    return FluidPageTextLayout(full, boxes)
  }

  private fun fakePdfHandle(
    pages: List<String>,
    locked: Boolean = false,
  ): FluidPdfTextBackend.PdfPagesHandle = object : FluidPdfTextBackend.PdfPagesHandle {
    override val pageCount: Int = pages.size
    override val locked: Boolean = locked
    override suspend fun pageLayout(index: Int): FluidPageTextLayout = plainLayout(pages[index])
    override fun close() = Unit
  }

  private fun fakeSharedPageSource(locked: Boolean): FluidPageSource =
    object : FluidPageSource, FluidPagePassword {
      override val count: Int = if (locked) 0 else 2
      override val countFinal: Boolean = !locked
      override val locked: Boolean = locked
      override suspend fun unlock(password: String): Boolean = false
      override suspend fun size(index: Int): IntSize = IntSize(595, 842)
      override suspend fun render(index: Int, target: IntSize): ImageBitmap = error("unused in unit test")
    }

  @androidx.compose.runtime.Composable
  private fun TestFluidRoot(content: @androidx.compose.runtime.Composable () -> Unit) {
    val modalHostState = rememberFluidGlassModalHostState()
    val backdrop = rememberGlassBackdrop()
    PampaTheme(settings = EngineSettings()) {
      CompositionLocalProvider(
        LocalFluidLanguage provides FluidLanguage.Italian,
        LocalFluidLabels provides FluidLabels(),
        LocalFluidGlassModalHostState provides modalHostState,
      ) {
        Box(modifier = Modifier.fillMaxSize()) {
          content()
          FluidGlassModalHost(state = modalHostState, backdrop = backdrop)
        }
      }
    }
  }
}
