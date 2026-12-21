package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import dev.pampa.pampanotes.core.quaderno.aria.TextRange
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.aria.AriaAction
import dev.pampa.pampanotes.quaderno.aria.AriaFocus
import dev.pampa.pampanotes.quaderno.aria.NotebookAria
import dev.pampa.pampanotes.quaderno.aria.NotebookAriaPanel
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.ExportPreflightAnalyzer
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.OversizedPolicy
import dev.pampa.pampanotes.quaderno.output.PdfPaginationPreviewSheet
import dev.pampa.pampanotes.quaderno.output.QuadernoExportSheet
import dev.pampa.pampanotes.quaderno.output.a4Capacity
import dev.pampa.pampanotes.quaderno.output.findOversizedElements
import dev.pampa.pampanotes.quaderno.output.printSlices
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1040dp-h800dp-xhdpi")
class LottoBAppTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

  private fun stroke(y0: Float, y1: Float = y0, brush: Brush = Brush.FOUNTAIN): PenStroke = PenStroke(
    brush = brush,
    color = Color.BLACK,
    width = 4f,
    points = InkPoints.Builder().apply { add(80f, y0, 0); add(320f, y1, 16) }.build(),
  )

  private fun parseStringKeys(xmlFile: File): Set<String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
    val nodes = doc.getElementsByTagName("string")
    return buildSet {
      for (i in 0 until nodes.length) {
        add(nodes.item(i).attributes.getNamedItem("name").nodeValue)
      }
    }
  }

  private fun parsePluralKeys(xmlFile: File): Map<String, Set<String>> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
    val nodes = doc.getElementsByTagName("plurals")
    return buildMap {
      for (i in 0 until nodes.length) {
        val plural = nodes.item(i) as org.w3c.dom.Element
        val items = plural.getElementsByTagName("item")
        val quantities = buildSet {
          for (j in 0 until items.length) {
            add(items.item(j).attributes.getNamedItem("quantity").nodeValue)
          }
        }
        put(plural.getAttribute("name"), quantities)
      }
    }
  }

  @Test fun itAndEnLottoBStringsHaveFullKeyParity() {
    val candidates = listOf(
      File("src/main/res"),
      File("app/src/main/res"),
    ).first { File(it, "values/quaderno_lottob.xml").isFile }
    val itKeys = parseStringKeys(File(candidates, "values/quaderno_lottob.xml"))
    val enKeys = parseStringKeys(File(candidates, "values-en/quaderno_lottob.xml"))
    assertTrue("Devono esistere chiavi Lotto B", itKeys.size >= 40)
    assertEquals("Parità 1:1 chiavi IT/EN in quaderno_lottob.xml", itKeys, enKeys)
    val itPlurals = parsePluralKeys(File(candidates, "values/quaderno_lottob.xml"))
    val enPlurals = parsePluralKeys(File(candidates, "values-en/quaderno_lottob.xml"))
    assertTrue("Devono esistere plurali Lotto B", itPlurals.size >= 7)
    assertEquals("Parità 1:1 plurali IT/EN in quaderno_lottob.xml", itPlurals, enPlurals)
  }

  @Test fun q8PreflightDistinguishesRequiredMissingVisualVsOptionalMissingAudioAndFigureOutsideWord() = runBlocking {
    val store = NotebookStore(temp.newFolder("preflight-store"))
    val media = NotebookMedia(context, store)
    val fakePdf = Asset("1".repeat(64), 100L, "application/pdf")
    val fakeAudio = Asset("2".repeat(64), 200L, "audio/mp4")
    val fakeImg = Asset("3".repeat(64), 150L, "image/png")

    // Nota con solo audio mancante: blocca .pn, ma consente PDF/Word/Markdown segnalando l'audio non incluso.
    val audioMissingDoc = NotebookDocument(
      info = NoteInfo(title = "Lezione Audio"),
      pages = listOf(NotePage(text = PageText("Appunti scritti"))),
      recordings = listOf(Recording(parts = listOf(RecordingPart(id = "p1", asset = fakeAudio, durationMs = 5_000L)))),
      missingMedia = setOf(fakeAudio.sha256),
    )
    val pnPre = ExportPreflightAnalyzer.analyzeDocuments(context, media, listOf(audioMissingDoc), NotebookFormat.PN)
    assertFalse(".pn deve bloccare se manca audio", pnPre.canExport)
    assertEquals(1, pnPre.missingRequiredMediaCount)
    val pdfPre = ExportPreflightAnalyzer.analyzeDocuments(context, media, listOf(audioMissingDoc), NotebookFormat.PDF)
    assertTrue("PDF deve restare esportabile con audio mancante", pdfPre.canExport)
    assertEquals(0, pdfPre.missingRequiredMediaCount)
    assertEquals(1, pdfPre.missingOptionalAudioCount)
    val mdPre = ExportPreflightAnalyzer.analyzeDocuments(context, media, listOf(audioMissingDoc), NotebookFormat.MARKDOWN)
    assertTrue("Markdown deve restare esportabile con audio mancante", mdPre.canExport)
    assertEquals(1, mdPre.missingOptionalAudioCount)

    // Nota con PDF mancante: blocca sia .pn sia PDF/Word, mentre Markdown segnala esplicitamente il segnaposto.
    val pdfMissingDoc = NotebookDocument(
      info = NoteInfo(title = "Slide PDF"),
      pages = listOf(NotePage(pdf = PdfBackground(fakePdf, 0), text = PageText("Nota su slide"))),
      missingMedia = setOf(fakePdf.sha256),
    )
    val pdfBlocked = ExportPreflightAnalyzer.analyzeDocuments(context, media, listOf(pdfMissingDoc), NotebookFormat.PDF)
    assertFalse("PDF deve bloccare su sfondo PDF mancante", pdfBlocked.canExport)
    assertEquals(1, pdfBlocked.missingRequiredMediaCount)
    assertTrue("PDF con sfondo PDF deve segnalare rasterizzazione", pdfBlocked.willRasterizePdf)
    val pnPdfPre = ExportPreflightAnalyzer.analyzeDocuments(context, media, listOf(pdfMissingDoc), NotebookFormat.PN)
    assertFalse(".pn non rasterizza i PDF", pnPdfPre.willRasterizePdf)

    // Nota con figura fuori bordo: blocca Word (`FigureOutsidePage`), ma passa in PDF.
    val outImg = PageImage(id = "img-out", asset = fakeImg, left = -200f, top = 50f, width = 180f, height = 120f)
    val outDoc = NotebookDocument(
      info = NoteInfo(title = "Figura fuori"),
      pages = listOf(
        NotePage(
          text = PageText("Testo\n", figures = listOf(TextFigure(offset = 5, height = 100, imageId = "img-out"))),
          images = listOf(outImg),
        ),
      ),
    )
    val wordBlocked = ExportPreflightAnalyzer.analyzeDocuments(context, media, listOf(outDoc), NotebookFormat.WORD)
    assertFalse("Word deve bloccare FigureOutsidePage in preflight", wordBlocked.canExport)
    assertEquals(listOf(outDoc.info.id), wordBlocked.figureOutsidePageNotes)
  }

  @Test fun q8ContinuousPaginationSupportsManualBreaksAndOversizedFitPageAndMarkdownExport() = runBlocking {
    val store = NotebookStore(temp.newFolder("q8-store"))
    val media = NotebookMedia(context, store)
    val files = NotebookFiles(context, store, media)

    val cap = a4Capacity(1080f) // ~1527.5f
    val tallImg = PageImage(
      id = "tall-img",
      asset = Asset("4".repeat(64), 100L, "image/png"),
      left = 80f,
      top = 100f,
      width = 500f,
      height = cap + 350f,
    )
    val tallPage = NotePage(width = 1080f, height = 3600f, images = listOf(tallImg), strokes = listOf(stroke(2600f)))
    val oversized = findOversizedElements("tall", tallPage, paginated = false, lines = emptyList())
    assertEquals("Deve rilevare l'immagine più alta di A4", 1, oversized.size)

    val fitSlices = printSlices(tallPage, paginated = false, lines = emptyList(), oversizedPolicy = OversizedPolicy.FIT_PAGE)
    assertTrue("FIT_PAGE deve marcare la fetta dell'elemento fuori misura", fitSlices.any { it.fitToPage })
    assertTrue("Il margine superiore vuoto non deve generare una pagina 0 bianca", fitSlices.first().fitToPage)

    val manual = printSlices(
      NotePage(width = 1080f, height = 3600f, strokes = listOf(stroke(200f), stroke(2400f))),
      paginated = false,
      lines = emptyList(),
      manualBreaks = listOf(1200f, 2500f),
    )
    assertEquals(3, manual.size)
    assertEquals(0f, manual[0].top, 0.5f)
    assertEquals(1200f, manual[0].bottom, 0.5f)
    assertEquals(1200f, manual[1].top, 0.5f)
    assertEquals(2500f, manual[1].bottom, 0.5f)

    // Esportazione Markdown reale via NotebookFiles su file Uri (T24 + D54).
    val doc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Riassunto Reti"),
        pages = listOf(NotePage(text = PageText("Livello IP e TCP"))),
      ),
    )
    val outMd = temp.newFile("riassunto.md")
    files.export(ExportRequest(listOf(doc.info.id), separate = false, format = NotebookFormat.MARKDOWN), Uri.fromFile(outMd))
    val mdText = outMd.readText()
    assertTrue(mdText.contains("# Riassunto Reti"))
    assertTrue(mdText.contains("Livello IP e TCP"))

    // D54: nota bloccata rifiutata in preflight ed export Markdown.
    val locked = store.save(NotebookDocument(info = NoteInfo(title = "Segreta", locked = true)))
    try {
      ExportPreflightAnalyzer.analyze(context, store, media, listOf(locked.info.id), NotebookFormat.MARKDOWN)
      fail("Una nota D54 bloccata deve essere rifiutata in preflight")
    } catch (_: LockedNoteActionBlocked) {
      // Atteso
    }
  }

  @Test fun q10AriaUsesSearchIndexMultiTurnOnDemandTranscriptAndGrammarDiffWithUndo() = runBlocking {
    val store = NotebookStore(temp.newFolder("aria-store"))
    val searchIndex = NotebookSearchIndex(temp.newFolder("aria-index"))

    val audioFile = temp.newFile("lezione.m4a").apply { writeBytes(ByteArray(32) { 7 }) }
    val audioAsset = Asset(NotebookArchive.sha256(audioFile), audioFile.length(), "audio/mp4")
    val rec = Recording(
      id = "rec-aria",
      title = "Lezione 2",
      parts = listOf(RecordingPart(id = "part-aria", asset = audioAsset, durationMs = 12_000L)),
      versions = listOf(
        RecordingVersion(
          id = "v1",
          text = "Teorema di Bernoulli nel parlato",
          anchors = listOf(TextAnchor(0, 20, AudioAnchor("part-aria", 0L, 4_000L))),
          model = "whisper",
        ),
      ),
      currentVersion = "v1",
    )
    val noteText = "Ciao  mondo , oggi il il principio di Archimede."
    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Fluidi"),
        pages = listOf(NotePage(id = "p-fluidi", text = PageText(noteText), strokes = listOf(stroke(150f)))),
        recordings = listOf(rec),
      ),
      assets = mapOf(audioAsset.sha256 to audioFile),
    )
    val locked = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Bloccata", locked = true),
        pages = listOf(NotePage(text = PageText("Archimede segreto"))),
      ),
    )
    searchIndex.upsert(saved)
    // D54: anche se per errore qualcuno provasse a cercarla, l'indice esclude locked e la ricerca Aria usa writtenOnly=true!
    searchIndex.upsert(locked)

    val aria = NotebookAria(this, store, searchIndex) { { info -> !info.locked } }
    suspend fun ready() = withTimeout(5_000) { requireNotNull(aria.state.first { it?.busy == false }) }

    // 1) Ricerca via NotebookSearchIndex: trova testo scritto, NON trova la trascrizione parlata né la nota D54!
    aria.show(emptyList())
    aria.search("Bernoulli")
    assertTrue("La ricerca Aria non deve mai rivelare la trascrizione", ready().results.isEmpty())
    aria.search("Archimede")
    assertEquals(listOf(saved.info.id), ready().results.map { it.id })

    // 2) Chat multi-turno + 0 chiamate trascrizione automatiche + richiesta esplicita on-demand!
    val session = NotebookSession(saved, store::save)
    try {
      val focus = AriaFocus("p-fluidi", null, SheetArea(0.0, 0.0, 500.0, 500.0), null, sourceText = noteText)
      aria.show(listOf(saved.info.id), focus, session)
      val chat1 = ready()
      assertEquals("Nessuna chiamata trascrizione nei turni ordinari", 0, chat1.transcriptCalls)
      assertEquals("Deve proporre il candidato trascrizione on-demand", 1, chat1.transcriptCandidates.size)
      assertFalse(chat1.excerpt.contains("Bernoulli"))

      aria.recordCurrentTurn("Turno 1")
      val afterTurn1 = ready()
      assertEquals(1, afterTurn1.turnCount)
      assertEquals(1, afterTurn1.newZoneCount)
      assertEquals(0, afterTurn1.reusedZoneCount)

      aria.recordCurrentTurn("Turno 2 stessa zona")
      val afterTurn2 = ready()
      assertEquals(2, afterTurn2.turnCount)
      assertEquals(1, afterTurn2.newZoneCount)
      assertEquals(1, afterTurn2.reusedZoneCount)
      assertEquals(0, aria.conversation.turns.last().delta.newZones.size)
      assertEquals(0, afterTurn2.transcriptCalls)

      // Richiesta esplicita on-demand della trascrizione -> 1 chiamata esatta + testo caricato!
      aria.requestTranscript(0)
      val withTranscript = ready()
      assertEquals(1, withTranscript.transcriptCalls)
      assertTrue(withTranscript.transcriptRequested)
      assertTrue(withTranscript.transcriptExcerpt.contains("Teorema di Bernoulli"))

      // 3) Grammar Diff -> Accetta tutte in 1 passo Undo + pulizia testo!
      aria.select(AriaAction.GRAMMAR)
      val grammarState = ready()
      val proposal = requireNotNull(grammarState.grammarProposal)
      assertTrue(proposal.edits.size >= 3)

      assertTrue(aria.acceptAllGrammarEdits())
      val updatedText = session.state.value.page.text.value
      assertFalse(updatedText.contains("  "))
      assertFalse(updatedText.contains(" ,"))
      assertFalse(updatedText.contains("il il"))

      session.undo()
      assertEquals("Un solo Undo deve ripristinare tutte le correzioni applicate insieme", noteText, session.state.value.page.text.value)
    } finally {
      aria.dismiss()
      session.flush()
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun q9cLocalBackupEncryptsVerifiesRejectsWrongPassphraseAndRestoresD54CleanlyT20T21() {
    val sourceStore = NotebookStore(temp.newFolder("backup-src"))
    val backupDir = temp.newFolder("backup-vault")
    val stagingDir = temp.newFolder("backup-staging")

    val openNote = sourceStore.save(
      NotebookDocument(
        info = NoteInfo(title = "Analisi 1", folderId = "f-uni"),
        pages = listOf(NotePage(text = PageText("Serie di Taylor"))),
      ),
    )
    val lockedNote = sourceStore.save(
      NotebookDocument(
        info = NoteInfo(title = "Diario protetto", locked = true),
        pages = listOf(NotePage(text = PageText("Contenuto D54 privato"))),
      ),
    )
    val folders = LibraryPreferences(folders = mapOf("f-uni" to LibraryFolder(name = "Università")))

    val version = LocalBackupManager.captureToDirectory(
      targetDir = backupDir,
      privateStagingParent = stagingDir,
      store = sourceStore,
      folders = folders,
      passphrase = "frase-segreta-quaderno".toCharArray(),
    )
    assertEquals(2, version.notes)
    assertEquals(1, version.lockedNotes)

    // Verifica con passphrase corretta PASS, con passphrase sbagliata FAIL!
    val verified = LocalBackupManager.verifyDirectory(backupDir, "frase-segreta-quaderno".toCharArray())
    assertEquals(version.id, verified.latest.id)
    assertThrows(Exception::class.java) {
      LocalBackupManager.verifyDirectory(backupDir, "frase-errata-999".toCharArray())
    }

    // Ripristino su dispositivo pulito con protezione locale NON pronta -> deve bloccare D54!
    val cleanBlocked = NotebookStore(temp.newFolder("restore-blocked"))
    assertThrows(SecurityException::class.java) {
      LocalBackupManager.restoreFromDirectory(
        targetDir = backupDir,
        privateStagingParent = stagingDir,
        store = cleanBlocked,
        passphrase = "frase-segreta-quaderno".toCharArray(),
        localProtectionReady = { false },
      )
    }

    // Ripristino su dispositivo pulito con protezione locale pronta -> 100% PASS, D54 intatto, 0 publicationMarker!
    val cleanTarget = NotebookStore(temp.newFolder("restore-ok"))
    val restored = LocalBackupManager.restoreFromDirectory(
      targetDir = backupDir,
      privateStagingParent = stagingDir,
      store = cleanTarget,
      passphrase = "frase-segreta-quaderno".toCharArray(),
      localProtectionReady = { true },
    )
    assertEquals(2, restored.restoredNotes)
    assertEquals(1, restored.lockedNotes)
    assertEquals(listOf("Università"), restored.folders.folders.values.map { it.name })
    val restoredOpen = cleanTarget.load(openNote.info.id)
    val restoredLocked = cleanTarget.load(lockedNote.info.id)
    assertEquals("Serie di Taylor", restoredOpen.pages.single().text.value)
    assertTrue("D54 locked deve restare true dopo restore", restoredLocked.info.locked)
    assertTrue("Il restore non deve lasciare ordini di trascrizione pendenti", restoredOpen.recordings.all { it.deferred.isEmpty() })
    assertTrue("Il restore D54 non deve lasciare ordini di trascrizione pendenti", restoredLocked.recordings.all { it.deferred.isEmpty() })
  }

  @Test fun q9cMissingPdfDrawGuardPromptsBeforeDrawingAndAllowsAfterAcknowledge() {
    val missingSha = "9".repeat(64)
    val page = NotePage(width = 1080f, height = 1528f, pdf = PdfBackground(Asset(missingSha, 100L, "application/pdf"), 0))
    val sheet = NotebookSheet(context).apply {
      wet.enabled = false
      missingMedia = setOf(missingSha)
      bind(page, NotebookTools(selected = EditorTool.PEN), dark = false, paginated = true)
      measure(
        View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(1528, View.MeasureSpec.EXACTLY),
      )
      layout(0, 0, 1080, 1528)
    }
    var guardTriggers = 0
    var drawnStrokes = 0
    sheet.onMissingPdfDrawAttempt = { guardTriggers++ }
    sheet.onChange = { drawnStrokes = it.strokes.size }

    fun touch(action: Int, x: Float, y: Float, t: Long): MotionEvent {
      val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
      val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 0.6f })
      return MotionEvent.obtain(10L, t, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
    }

    // Primo tentativo di disegno su pagina con PDF mancante: avvisa e blocca il tratto.
    val d1 = touch(MotionEvent.ACTION_DOWN, 200f, 300f, 10L)
    val m1 = touch(MotionEvent.ACTION_MOVE, 300f, 350f, 20L)
    val u1 = touch(MotionEvent.ACTION_UP, 320f, 360f, 30L)
    try {
      sheet.dispatchTouchEvent(d1)
      sheet.dispatchTouchEvent(m1)
      sheet.dispatchTouchEvent(u1)
    } finally {
      d1.recycle(); m1.recycle(); u1.recycle()
    }
    assertEquals("Deve attivare l'avviso sfondo PDF mancante", 1, guardTriggers)
    assertEquals("Il tratto non deve essere commesso prima della conferma", 0, drawnStrokes)

    // Dopo conferma esplicita dell'utente, la scrittura sulla stessa pagina funziona normalmente.
    sheet.acknowledgeMissingPdfDraw(page.id)
    val d2 = touch(MotionEvent.ACTION_DOWN, 200f, 300f, 100L)
    val m2 = touch(MotionEvent.ACTION_MOVE, 300f, 350f, 110L)
    val u2 = touch(MotionEvent.ACTION_UP, 320f, 360f, 120L)
    try {
      sheet.dispatchTouchEvent(d2)
      sheet.dispatchTouchEvent(m2)
      sheet.dispatchTouchEvent(u2)
    } finally {
      d2.recycle(); m2.recycle(); u2.recycle()
    }
    assertEquals(1, guardTriggers)
    assertEquals("Dopo conferma esplicita il tratto viene disegnato", 1, drawnStrokes)
  }

  @Test fun q8AndQ9cSheetsRenderAndDispatchActionsCleanly() {
    val store = NotebookStore(temp.newFolder("ui-sheets"))
    val media = NotebookMedia(context, store)
    val doc = NotebookDocument(
      info = NoteInfo(title = "Foglio lungo"),
      paginated = false,
      pages = listOf(NotePage(width = 1080f, height = 3600f, strokes = listOf(stroke(200f), stroke(2400f)))),
    )
    val preflight = runBlocking {
      ExportPreflightAnalyzer.analyzeDocuments(context, media, listOf(doc), NotebookFormat.PDF)
    }
    var confirmed = false
    var paginationOpened = false
    var keepBoth = false

    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val backdrop = rememberGlassBackdrop()
        val modal = rememberFluidGlassModalHostState()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modal) {
          Box(Modifier.fillMaxSize()) {
            QuadernoExportSheet(
              ids = listOf(doc.info.id),
              format = NotebookFormat.PDF,
              separate = false,
              preflight = preflight,
              loading = false,
              oversizedPolicy = OversizedPolicy.SPLIT,
              onSelectFormat = {},
              onSelectSeparate = {},
              onSelectOversizedPolicy = {},
              onOpenOrder = {},
              onOpenPaginationPreview = { paginationOpened = true },
              onConfirm = { confirmed = true },
              onDismiss = {},
            )
            ConflictResolutionSheet(
              visible = false,
              noteTitle = "Nota",
              onKeepLocal = {},
              onKeepBoth = { keepBoth = true },
              onUseDisk = {},
              onDismiss = {},
            )
            FluidGlassModalHost(state = modal, backdrop = backdrop)
          }
        }
      }
    }

    rule.onNodeWithTag("qexport:pagination").performClick()
    assertTrue(paginationOpened)
    rule.onNodeWithTag("qexport:confirm").assertIsEnabled().performClick()
    assertTrue(confirmed)
    assertFalse(keepBoth)
  }

  @Test fun reviewHardeningLocalBackupCorruptMetaCycleFreeFoldersAndSequentialGrammarEdits() = runBlocking {
    // 1. Corrupt backup-meta.json fails hard instead of silently creating a new unsaved key.
    val corruptDir = temp.newFolder("corrupt-backup")
    File(corruptDir, "backup-meta.json").writeText("{broken-json")
    val srcStore = NotebookStore(temp.newFolder("corrupt-src"))
    srcStore.save(NotebookDocument(info = NoteInfo(title = "Test")))
    assertThrows(java.io.IOException::class.java) {
      LocalBackupManager.captureToDirectory(
        targetDir = corruptDir,
        privateStagingParent = temp.newFolder("corrupt-stage"),
        store = srcStore,
        folders = LibraryPreferences(),
        passphrase = "frase-valida-123".toCharArray(),
      )
    }

    // 2. Folder merge keeps local precedence and breaks cyclic parent references cleanly.
    val localPrefs = LibraryPreferences(
      folders = mapOf(
        "f1" to LibraryFolder(name = "Locale 1", parentId = "f2"),
      ),
    )
    val restoredPrefs = LibraryPreferences(
      folders = mapOf(
        "f1" to LibraryFolder(name = "Vecchio 1", parentId = NoteInfo.ROOT),
        "f2" to LibraryFolder(name = "Ripristinata 2", parentId = "f1"),
      ),
    )
    val merged = LocalBackupManager.mergeLibraryPreferencesSafely(localPrefs, restoredPrefs)
    assertEquals("Locale 1", merged.folders["f1"]?.name)
    assertTrue("Nessun ciclo deve restare dopo il merge delle cartelle", merged.folders.values.any { it.parentId == NoteInfo.ROOT })

    // 3. Sequential one-by-one Grammar Diff edits succeed without spurious CHANGED after flush.
    val gStore = NotebookStore(temp.newFolder("seq-grammar"))
    val saved = gStore.save(
      NotebookDocument(
        info = NoteInfo(title = "Sequenziale"),
        pages = listOf(NotePage(id = "p1", text = PageText("Uno  due , tre  quattro."))),
      ),
    )
    val session = NotebookSession(saved, gStore::save)
    val aria = NotebookAria(this, gStore) { { true } }
    try {
      aria.show(listOf(saved.info.id), AriaFocus("p1", null, null, null, sourceText = saved.pages.single().text.value), session)
      aria.select(AriaAction.GRAMMAR)
      val s1 = withTimeout(5_000) { requireNotNull(aria.state.first { it?.busy == false && it.grammarProposal != null }) }
      val firstId = s1.grammarProposal!!.edits.first().id
      assertTrue(aria.acceptGrammarEdit(firstId))
      // Attende che il flush post-edit aggiorni la revisione della proposta e liberi `busy`.
      val s2 = withTimeout(5_000) {
        requireNotNull(aria.state.first { it?.busy == false && it.grammarProposal != null && it.grammarProposal.note.revision > saved.revision })
      }
      assertTrue(s2.grammarProposal!!.edits.isNotEmpty())
      val secondId = s2.grammarProposal.edits.first().id
      assertTrue("Il 2° edit consecutivo deve riuscire senza falso CHANGED", aria.acceptGrammarEdit(secondId))
      assertNull(aria.state.value?.issue)
    } finally {
      aria.dismiss()
      session.flush()
      session.finishIfSaved(session.state.value.document.revision)
    }
  }
}
