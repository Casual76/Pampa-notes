package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.Context
import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.FluidCurve
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SamsungConversionReportSheet
import dev.pampa.pampanotes.quaderno.editor.VoiceEditing
import dev.pampa.pampanotes.quaderno.editor.VoicePanel
import dev.pampa.pampanotes.quaderno.library.LibraryExtras
import dev.pampa.pampanotes.quaderno.library.NotebookLibrary
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.runBlocking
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
class LottoCAppTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val context: Context get() = app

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

  @Test fun itAndEnLottoCStringsHaveFullKeyParity() {
    val candidates = listOf(
      File("src/main/res"),
      File("app/src/main/res"),
    ).first { File(it, "values/quaderno_lottoc.xml").isFile }
    val itKeys = parseStringKeys(File(candidates, "values/quaderno_lottoc.xml"))
    val enKeys = parseStringKeys(File(candidates, "values-en/quaderno_lottoc.xml"))
    assertTrue("Devono esistere almeno 25 chiavi Lotto C", itKeys.size >= 25)
    assertEquals("Parità 1:1 chiavi IT/EN in quaderno_lottoc.xml", itKeys, enKeys)
    val itPlurals = parsePluralKeys(File(candidates, "values/quaderno_lottoc.xml"))
    val enPlurals = parsePluralKeys(File(candidates, "values-en/quaderno_lottoc.xml"))
    assertTrue("Devono esistere plurali Lotto C", itPlurals.size >= 2)
    assertEquals("Parità 1:1 plurali IT/EN in quaderno_lottoc.xml", itPlurals, enPlurals)
  }

  @Test fun q7VoicePanelSupportsBookmarkCrudTranscriptDiffAppendAndD54MoveFilter() = runBlocking {
    val store = NotebookStore(temp.newFolder("voice-ui"))
    val wav = temp.newFile("part.m4a").apply { writeBytes(ByteArray(32) { 7 }) }
    val asset = Asset(NotebookArchive.sha256(wav), wav.length(), "audio/mp4")
    val v1 = RecordingVersion(id = "v1", model = "Locale v1", text = "Il teorema di Pitagora vale sempre")
    val v2 = RecordingVersion(id = "v2", model = "Locale v2", text = "Il teorema di Euclide vale nei piani")
    val rec = Recording(
      id = "rec-ui",
      title = "Lezione fisica",
      parts = listOf(RecordingPart(id = "p1", asset = asset, durationMs = 15_000L)),
      versions = listOf(v1, v2),
      currentVersion = v1.id,
    )
    val lockedDoc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Privata", locked = true),
        recordings = listOf(rec),
      ),
      assets = mapOf(asset.sha256 to wav),
    )
    val session = NotebookSession(lockedDoc, { p, _ -> p }, store::save)
    val player = NotebookPlayer(app, store)
    val voiceEdits = VoiceEditing().apply {
      visible = true
      recordingId = rec.id
    }
    val unlockedTarget = NoteInfo(id = "target-unlocked", title = "Pubblica", locked = false)
    val lockedTarget = NoteInfo(id = "target-locked", title = "Archivio Protetto", locked = true)
    var appendedId: String? = null
    var movedPair: Pair<String, String>? = null

    try {
      rule.setContent {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              val state by session.state.collectAsState()
              VoicePanel(
                note = state.document,
                session = session,
                player = player,
                visible = true,
                onDismiss = {},
                onRecord = {},
                play = {},
                onTranscribe = null,
                correction = voiceEdits,
                onAppendPart = { appendedId = it },
                onMoveRecording = { rId, tId -> movedPair = rId to tId },
                moveCandidates = listOf(unlockedTarget, lockedTarget),
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }

      // 1. Aggiunta segnalibro -> rename -> delete -> Undo
      rule.onNodeWithTag("qvoice:bookmark-add").performClick()
      rule.waitForIdle()
      val addedBm = session.state.value.document.recordings.single().bookmarks.single()

      rule.onNodeWithTag("qvoice:bookmark-rename:${addedBm.id}").performClick()
      rule.waitForIdle()
      val bmField = rule.onNode(
        hasSetTextAction() and hasAnyAncestor(hasTestTag("qvoice:bookmark-input:${addedBm.id}")),
      )
      bmField.performTextClearance()
      bmField.performTextInput("Formula chiave")
      rule.onNodeWithTag("qvoice:bookmark-save:${addedBm.id}").performClick()
      rule.waitForIdle()
      assertEquals("Formula chiave", session.state.value.document.recordings.single().bookmarks.single().label)

      rule.onNodeWithTag("qvoice:bookmark-delete:${addedBm.id}").performClick()
      rule.waitForIdle()
      assertTrue(session.state.value.document.recordings.single().bookmarks.isEmpty())
      session.undo()
      rule.waitForIdle()
      assertEquals("Formula chiave", session.state.value.document.recordings.single().bookmarks.single().label)

      // 2. Confronto diff trascrizioni (seleziona v2 e attiva diff)
      rule.onNodeWithText("Locale v2").performScrollTo().performClick()
      rule.waitForIdle()
      rule.onNodeWithTag("qvoice:diff-toggle").performScrollTo().performClick()
      rule.waitUntil(timeoutMillis = 5_000L) {
        rule.onAllNodesWithTag("qvoice:diff-view").fetchSemanticsNodes().isNotEmpty()
      }
      rule.onNodeWithTag("qvoice:diff-view").performScrollTo().assertIsDisplayed()

      // 3. Sposta registrazione: verifica filtro D54 (esclude nota sbloccata, consente nota bloccata)
      rule.onNodeWithTag("qvoice:move-recording").performScrollTo().performClick()
      rule.waitForIdle()
      rule.onNodeWithTag("qvoice:move-target:${unlockedTarget.id}").assertDoesNotExist()
      rule.onNodeWithTag("qvoice:move-target:${lockedTarget.id}").performScrollTo().performClick()
      rule.waitForIdle()
      assertEquals(rec.id to lockedTarget.id, movedPair)

      // 4. Riapre dettagli e verifica «Aggiungi parte»
      voiceEdits.recordingId = rec.id
      rule.waitForIdle()
      rule.onNodeWithTag("qvoice:append-part").performScrollTo().performClick()
      rule.waitForIdle()
      assertEquals(rec.id, appendedId)
    } finally {
      player.close()
    }
  }

  @Test fun q7LibraryRecordingsViewOffersQuickRecordAction() {
    var recordedInFolder: String? = null
    rule.setContent {
      PampaTheme(EngineSettings()) {
        NotebookLibrary(
          catalog = NotebookCatalog(emptyList(), 0),
          onNew = { _, _ -> },
          onOpen = {},
          onImport = {},
          onExport = {},
          onCover = { _, _ -> },
          preview = {},
          extras = LibraryExtras(
            onRecord = { recordedInFolder = it },
          ),
        )
      }
    }

    val recordingsTabLabel = context.getString(R.string.qnav_recordings)
    rule.waitUntil(timeoutMillis = 5_000L) {
      rule.onAllNodesWithText(recordingsTabLabel).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onAllNodesWithText(recordingsTabLabel)[0].performClick()
    rule.waitForIdle()
    val recordLabel = context.getString(R.string.qlottoc_record_quick)
    rule.waitUntil(timeoutMillis = 5_000L) {
      rule.onAllNodesWithText(recordLabel).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onAllNodesWithText(recordLabel)[0].performClick()
    rule.waitForIdle()
    assertEquals(NoteInfo.ROOT, recordedInFolder)
  }

  @Test fun q6SamsungConversionReportSheetListsPerPageIssuesAndEnforcesD54() {
    val notice = ConversionNotice(
      missingImages = 2,
      skippedObjects = 1,
      uncertainTiming = false,
      pages = listOf(
        ConversionPageIssue(pageIndex = 0, missingImages = 1, skippedObjects = 0),
        ConversionPageIssue(pageIndex = 2, missingImages = 1, skippedObjects = 1),
      ),
    )
    var jumpedTo: Int? = null
    var retried = false
    var attachedImage = false
    var attachedPdf = false
    val lockedFlag = false

    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            SamsungConversionReportSheet(
              visible = true,
              notice = notice,
              hasSource = true,
              readingOnly = false,
              locked = lockedFlag,
              placeOf = { page -> page.takeIf { it < 4 } },
              onGoToPage = { jumpedTo = it },
              onRetryConversion = { retried = true },
              onAttachImage = { attachedImage = true },
              onAttachPdf = { attachedPdf = true },
              onDismiss = {},
            )
          }
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }

    rule.onNodeWithTag("qsamsung:page:2").performClick()
    rule.onNodeWithTag("qsamsung:retry").performClick()
    rule.onNodeWithTag("qsamsung:attach-image").performClick()
    rule.onNodeWithTag("qsamsung:attach-pdf").performClick()
    rule.waitForIdle()

    assertEquals(2, jumpedTo)
    assertTrue(retried)
    assertTrue(attachedImage)
    assertTrue(attachedPdf)
  }

  @Test fun q6SamsungConversionReportSheetHidesRetryOnLockedNote() {
    val notice = ConversionNotice(
      missingImages = 1,
      pages = listOf(ConversionPageIssue(pageIndex = 0, missingImages = 1)),
    )
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            SamsungConversionReportSheet(
              visible = true,
              notice = notice,
              hasSource = true,
              readingOnly = false,
              locked = true,
              placeOf = { page -> page.takeIf { it < 1 } },
              onGoToPage = {},
              onRetryConversion = {},
              onAttachPdf = {},
              onDismiss = {},
            )
          }
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
    rule.onNodeWithTag("qsamsung:retry").assertDoesNotExist()
    rule.onNodeWithTag("qsamsung:attach-pdf").assertDoesNotExist()
  }

  @Test fun q11NotebookFilesImportsRealMarkdownFileAndPreservesOriginal() = runBlocking {
    val store = NotebookStore(temp.newFolder("md-store"))
    val media = NotebookMedia(app, store)
    val files = NotebookFiles(app, store, media)
    val mdFile = temp.newFile("appunti_fisica.md")
    mdFile.writeText(
      "# Termodinamica\r\n" +
        "Energia a*b*c e costante k_B_0 con **principio**.\r\n\r\n" +
        "| Legge | Stato |\r\n" +
        "| --- | --- |\r\n" +
        "| Prima | OK |\r\n",
      Charsets.UTF_8,
    )

    val preview = files.prepare(Uri.fromFile(mdFile), NoteInfo.ROOT)
    try {
      assertEquals(IncomingKind.PUBLISHED, preview.kind)
      val imported = preview.documents.single()
      assertEquals("Termodinamica", imported.info.title)
      val original = imported.originals.single()
      assertEquals("text/markdown", original.mime)
      store.verifyAsset(imported.info.id, original)
      val text = imported.pages.single().text
      assertTrue(text.value.contains("a*b*c"))
      assertTrue(text.value.contains("k_B_0"))
      assertEquals(1, text.tables.size)
      assertEquals(listOf("Prima", "OK"), text.tables.single().rows[1])
    } finally {
      preview.directory.deleteRecursively()
    }
  }

  @Test fun t16ReducedMotionSnapsAnimationsAndPersistsInSettings() {
    // 1. FluidCurve con reducedMotion = true ritorna subito 1f e non anima.
    val curve = FluidCurve(FluidMotion.standard())
    assertEquals(1f, curve.at(10L, reducedMotion = true), 0.0001f)
    assertFalse(curve.running(10L, reducedMotion = true))

    // 2. NotebookSheet: TapeStudy + WritingLine rispettano reducedMotion e snappano subito sul cambio.
    val tape1 = PenStroke(
      id = "tape-1",
      brush = Brush.TAPE,
      color = Color.YELLOW,
      width = 24f,
      points = InkPoints.Builder().apply { add(100f, 200f, 0); add(320f, 200f, 16) }.build(),
    )
    val tape2 = PenStroke(
      id = "tape-2",
      brush = Brush.TAPE,
      color = Color.YELLOW,
      width = 24f,
      points = InkPoints.Builder().apply { add(100f, 280f, 0); add(320f, 280f, 16) }.build(),
    )
    val page = NotePage(strokes = listOf(tape1, tape2))
    val sheet = NotebookSheet(context)
    sheet.bind(listOf(page), 0, NotebookTools(writingGuide = true), dark = false, paginated = false)
    sheet.writing.begin(SheetPoint(100.0, 300.0), 4f)
    sheet.writing.sample(220f, 300f)
    sheet.study.revealAll()
    sheet.reducedMotion = true
    assertFalse("Passando a movimento ridotto, WritingLine deve fermare le animazioni", sheet.writing.animating)
    assertFalse("Passando a movimento ridotto, TapeStudy deve fermare le animazioni", sheet.study.animating)
    assertEquals(1f, sheet.study.reveal("tape-1"), 0.0001f)

    // Nuove transizioni con reducedMotion = true sono istantanee.
    sheet.study.coverAll()
    assertFalse(sheet.study.animating)
    assertEquals(0f, sheet.study.reveal("tape-1"), 0.0001f)
    sheet.study.next()
    assertFalse(sheet.study.animating)
    assertEquals(1f, sheet.study.reveal("tape-1"), 0.0001f)

    // 3. Persistenza in DevicePreferences + toggle visibile in QuadernoSettingsPage.
    val prefs = context.getSharedPreferences("lottoc-t16-test", Context.MODE_PRIVATE)
    prefs.edit().clear().commit()
    val device = DevicePreferences(prefs)
    assertFalse(device.reducedMotion)
    device.chooseReducedMotion(true)
    assertTrue(DevicePreferences(prefs).reducedMotion)

    var toggledValue: Boolean? = null
    rule.setContent {
      PampaTheme(EngineSettings(reducedMotion = device.reducedMotion)) {
        QuadernoSettingsPage(
          previewTypes = false,
          onPreviewTypes = {},
          onClose = {},
          reducedMotion = device.reducedMotion,
          onReducedMotion = { toggledValue = it },
        )
      }
    }
    rule.onNodeWithTag("qsettings:section:PaperAppearance").performClick()
    rule.waitForIdle()
    rule.onNodeWithTag("qsettings:reduced-motion").assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(false, toggledValue)
  }
}
