package dev.pampa.pampanotes.quaderno

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.aria.AriaStructuredSummary
import dev.pampa.pampanotes.core.quaderno.aria.GrammarEdit
import dev.pampa.pampanotes.core.quaderno.aria.GrammarProposal
import dev.pampa.pampanotes.core.quaderno.aria.GrammarReason
import dev.pampa.pampanotes.core.quaderno.aria.NoteRevision
import dev.pampa.pampanotes.core.quaderno.aria.SummaryHeading
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.ConflictDiffSummary
import dev.pampa.pampanotes.core.quaderno.storage.ConflictSideStats
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.quaderno.aria.AriaAction
import dev.pampa.pampanotes.quaderno.aria.AriaGrammarNote
import dev.pampa.pampanotes.quaderno.aria.AriaReview
import dev.pampa.pampanotes.quaderno.aria.NotebookAriaPanel
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoSelfCheck
import dev.pampa.pampanotes.quaderno.diagnostics.SelfCheckItem
import dev.pampa.pampanotes.quaderno.diagnostics.SelfCheckKind
import dev.pampa.pampanotes.quaderno.editor.MissingMediaSheet
import dev.pampa.pampanotes.quaderno.editor.WaitingMedia
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.voiceexport.AudioWaveform
import dev.pampa.pampanotes.quaderno.voiceexport.inspectWave
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = android.app.Application::class)
class LottoFAppTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val context get() = ApplicationProvider.getApplicationContext<Context>()

  private fun parseResKeys(file: File): Pair<Set<String>, Set<String>> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    val strings = (0 until doc.getElementsByTagName("string").length)
      .mapTo(linkedSetOf()) { doc.getElementsByTagName("string").item(it).attributes.getNamedItem("name").nodeValue }
    val plurals = (0 until doc.getElementsByTagName("plurals").length)
      .mapTo(linkedSetOf()) { doc.getElementsByTagName("plurals").item(it).attributes.getNamedItem("name").nodeValue }
    return strings to plurals
  }

  private fun writePcmWav(file: File, durationMs: Int, sampleRate: Int = 16_000) {
    val samples = (sampleRate * durationMs) / 1000
    val dataSize = samples * 2
    val out = ByteArrayOutputStream(44 + dataSize)
    fun intLE(v: Int) {
      out.write(v and 0xFF); out.write((v shr 8) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
    }
    fun shortLE(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
    out.write("RIFF".toByteArray(Charsets.US_ASCII))
    intLE(36 + dataSize)
    out.write("WAVE".toByteArray(Charsets.US_ASCII))
    out.write("fmt ".toByteArray(Charsets.US_ASCII))
    intLE(16); shortLE(1); shortLE(1); intLE(sampleRate); intLE(sampleRate * 2); shortLE(2); shortLE(16)
    out.write("data".toByteArray(Charsets.US_ASCII))
    intLE(dataSize)
    for (i in 0 until samples) {
      val amp = if (i < samples / 2) 4000 else 18000
      shortLE(if (i % 2 == 0) amp else -amp)
    }
    file.writeBytes(out.toByteArray())
  }

  @Test fun lottoFStringResourcesHaveExactItEnParity() {
    val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
    val resDir = candidates.first { File(it, "values/quaderno_lottof.xml").isFile }
    val (itStrings, itPlurals) = parseResKeys(File(resDir, "values/quaderno_lottof.xml"))
    val (enStrings, enPlurals) = parseResKeys(File(resDir, "values-en/quaderno_lottof.xml"))
    assertTrue("Servono >= 45 stringhe Lotto F", itStrings.size >= 45)
    assertTrue("Servono >= 3 plurali Lotto F", itPlurals.size >= 3)
    assertEquals("Parità IT/EN stringhe quaderno_lottof.xml", itStrings, enStrings)
    assertEquals("Parità IT/EN plurali quaderno_lottof.xml", itPlurals, enPlurals)
  }

  @Test fun pcmWaveWriteSliceAndAudioWaveformExtractValidPeaks() {
    val src = File(temp.root, "full.wav").also { writePcmWav(it, durationMs = 2000) }
    val dst = File(temp.root, "sliced.wav")
    RandomAccessFile(src, "r").use { raf ->
      raf.seek(4L)
      val wav = inspectWave(raf, 2000L)
      dst.outputStream().use { out -> wav.writeSlice(raf, out, startMs = 500L, endMs = 1500L) }
    }
    RandomAccessFile(dst, "r").use { raf ->
      raf.seek(4L)
      val sliced = inspectWave(raf, 0L)
      assertEquals(16_000, sliced.format.rate)
      val expectedBytes = 16_000L * 2L // 1 secondo, 16-bit mono
      assertEquals(expectedBytes, sliced.bytes)
    }

    val peaks = AudioWaveform.extractFromFile(src, durationMs = 2000L, barCount = 64)
    assertEquals(64, peaks.size)
    assertTrue(peaks.all { it.isFinite() && it in 0f..1f })
    assertTrue("La seconda metà più forte deve avere picco maggiore della prima", peaks.last() > peaks.first())
  }

  @Test fun notebookSharePreparesTrimmedAudioAndTranscriptAndRefusesLockedNotes() = runBlocking {
    val store = NotebookStore(temp.newFolder("share-store"))
    val wavFile = File(temp.root, "voice.wav").also { writePcmWav(it, durationMs = 3000) }
    val asset = Asset(NotebookArchive.sha256(wavFile), wavFile.length(), "audio/wav")
    val rec = Recording(
      id = "r1",
      title = "Appunto vocale",
      parts = listOf(RecordingPart("p1", asset, durationMs = 3000L, trimStartMs = 1000L, trimEndMs = 2000L)),
      versions = listOf(RecordingVersion("v1", text = "Testo trascritto pulito.", model = "locale")),
      currentVersion = "v1",
    )
    val open = store.save(
      NotebookDocument(info = NoteInfo(title = "Seminario"), recordings = listOf(rec)),
      assets = mapOf(asset.sha256 to wavFile),
    )
    val locked = store.save(
      NotebookDocument(info = NoteInfo(title = "Segreta", locked = true), recordings = listOf(rec)),
      assets = mapOf(asset.sha256 to wavFile),
    )
    val share = NotebookShare(context, NotebookMedia(context, store), store = store)

    val audioShare = share.prepareAudio(open, "r1", "p1", "Seminario")
    try {
      assertEquals("audio/wav", audioShare.mime)
      assertTrue(audioShare.file.isFile)
      assertTrue("File ritagliato deve pesare meno dell'originale", audioShare.file.length() < wavFile.length())
    } finally {
      audioShare.file.delete()
    }

    val mdShare = share.prepareTranscript(open, "r1", "v1", TranscriptExportFormat.MARKDOWN, "Seminario")
    try {
      assertEquals("text/markdown", mdShare.mime)
      assertTrue(mdShare.file.readText().contains("Testo trascritto pulito."))
    } finally {
      mdShare.file.delete()
    }

    // D54 fail-closed: rifiuta sempre note bloccate!
    var audioBlocked = false
    try {
      share.prepareAudio(locked, "r1", "p1", "Segreta")
    } catch (_: IllegalArgumentException) {
      audioBlocked = true
    }
    assertTrue("prepareAudio deve rifiutare note bloccate D54", audioBlocked)

    var transcriptBlocked = false
    try {
      share.prepareTranscript(locked, "r1", "v1", TranscriptExportFormat.PLAIN_TEXT, "Segreta")
    } catch (_: IllegalArgumentException) {
      transcriptBlocked = true
    }
    assertTrue("prepareTranscript deve rifiutare note bloccate D54", transcriptBlocked)
  }

  @Test fun localBackupManagerListsGenerationsAndVerifiesAndRestoresChosenGeneration() {
    val storeDir = temp.newFolder("bk-store")
    val backupDir = temp.newFolder("bk-archive")
    val stageDir = temp.newFolder("bk-stage")
    val store = NotebookStore(storeDir)
    val pass = "chiave-segreta-2026".toCharArray()

    // Generazione 1: 1 nota ("Prima versione")
    val n1 = store.save(NotebookDocument(info = NoteInfo(title = "Prima versione"), pages = listOf(NotePage(text = PageText("Uno")))))
    val gen1 = LocalBackupManager.captureToDirectory(backupDir, stageDir, store, LibraryPreferences(), pass.copyOf())

    // Generazione 2: modifica n1 + aggiunge n2
    store.save(n1.copy(pages = listOf(NotePage(text = PageText("Due")))))
    store.save(NotebookDocument(info = NoteInfo(title = "Seconda nota"), pages = listOf(NotePage(text = PageText("Altra")))))
    val gen2 = LocalBackupManager.captureToDirectory(backupDir, stageDir, store, LibraryPreferences(), pass.copyOf())

    val catalog = LocalBackupManager.listGenerationsDirectory(backupDir, pass.copyOf())
    assertEquals(2, catalog.versions.size)
    assertEquals(gen2.id, catalog.versions[0].id)
    assertEquals(gen1.id, catalog.versions[1].id)

    // H4 · Frase segreta errata su `listGenerationsDirectory` deve lanciare IOException (mai restituire "0 generazioni").
    assertThrows(java.io.IOException::class.java) {
      LocalBackupManager.listGenerationsDirectory(backupDir, "frase-errata-999".toCharArray())
    }

    val verifiedGen1 = LocalBackupManager.verifyDirectory(backupDir, pass.copyOf(), generationId = gen1.id)
    assertEquals(gen1.id, verifiedGen1.latest.id)
    assertEquals(1, verifiedGen1.latest.notes)

    // Ripristina la generazione #1 in un nuovo store pulito: deve contenere solo "Prima versione" con testo "Uno".
    val restoreStore = NotebookStore(temp.newFolder("bk-restore"))
    val restored = LocalBackupManager.restoreFromDirectory(
      targetDir = backupDir,
      privateStagingParent = stageDir,
      store = restoreStore,
      passphrase = pass.copyOf(),
      generationId = gen1.id,
      localProtectionReady = { true },
    )
    assertEquals(gen1.id, restored.version.id)
    assertEquals(1, restored.restoredNotes)
    assertEquals("Uno", restoreStore.load(n1.info.id).pages.single().text.value)
  }

  @Test fun conflictResolutionSheetDisplaysDiffAndRespectsD54ProtectedFlag() {
    val openDiff = ConflictDiffSummary(
      session = ConflictSideStats(revision = 5, paginated = true, pageCount = 3, wordCount = 120, strokeCount = 14, recordingCount = 1, updatedAt = 1_700_000_000_000L, locked = false),
      disk = ConflictSideStats(revision = 6, paginated = true, pageCount = 4, wordCount = 150, strokeCount = 18, recordingCount = 1, updatedAt = 1_700_000_060_000L, locked = false),
    )
    var currentDiff by mutableStateOf(openDiff)
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            ConflictResolutionSheet(
              visible = true,
              noteTitle = "Esame",
              onKeepLocal = {},
              onKeepBoth = {},
              onUseDisk = {},
              onDismiss = {},
              diff = currentDiff,
            )
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    rule.onNodeWithTag("qconflict:diff").performScrollTo().assertIsDisplayed()
    rule.onNodeWithText("120", substring = true).performScrollTo().assertIsDisplayed()
    rule.onNodeWithText("150", substring = true).performScrollTo().assertIsDisplayed()

    // D54 protected: mostra avviso protetto invece dei contatori di contenuto!
    currentDiff = openDiff.copy(contentProtected = true)
    rule.waitForIdle()
    rule.onNodeWithTag("qconflict:protected").performScrollTo().assertIsDisplayed()
  }

  @Test fun waitingMediaBannerOpensActionableMissingMediaSheet() {
    val missingSha = "a".repeat(64)
    val missingPdf = Asset(missingSha, 204_800L, "application/pdf")
    val page = NotePage(pdf = PdfBackground(missingPdf, 0))
    val doc = NotebookDocument(pages = listOf(page), missingMedia = setOf(missingSha))
    var openSheet by mutableStateOf(false)
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            WaitingMedia(page = page, missingMedia = doc.missingMedia, noteMissingCount = 1, onClick = { openSheet = true })
            MissingMediaSheet(note = doc, visible = openSheet, onDismiss = { openSheet = false })
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    rule.onNodeWithTag("qmissing:banner").assertIsDisplayed().performClick()
    rule.waitForIdle()
    rule.onNodeWithTag("qmissing:item:aaaaaaaa").performScrollTo().assertIsDisplayed()
    rule.onNodeWithText("aaaaaaaa", substring = true).performScrollTo().assertIsDisplayed()
  }

  @Test fun notebookAriaPanelDisplaysStructuredSummaryAndMultiNoteGrammarWithOpenAction() {
    var review by mutableStateOf(
      AriaReview(
        action = AriaAction.SUMMARY,
        notes = 2,
        characters = 40,
        excerpt = "Riepilogo testo",
        structuredSummary = AriaStructuredSummary(
          noteCount = 2,
          pageCount = 5,
          wordCount = 420,
          strokeCount = 30,
          tapeCount = 4,
          checklistDone = 2,
          checklistTotal = 3,
          recordingCount = 1,
          voiceDurationMs = 95_000L,
          headings = listOf(SummaryHeading("n1", "Fisica", 0, 1, "Leggi di Gauss")),
        ),
      ),
    )
    var openedNoteId: String? = null
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            NotebookAriaPanel(
              state = review,
              select = {},
              search = {},
              open = { openedNoteId = it },
              toggleImage = {},
              dismiss = {},
            )
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("qaria:summary"))
    rule.onNodeWithTag("qaria:summary").assertIsDisplayed()
    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Leggi di Gauss", substring = true))
    rule.onNodeWithText("Leggi di Gauss", substring = true).assertIsDisplayed()

    // Passa a Grammatica multi-nota in sola lettura e verifica il bottone «Apri nota».
    review = AriaReview(
      action = AriaAction.GRAMMAR,
      notes = 2,
      characters = 30,
      excerpt = "ciao  mondo",
      grammarNotes = listOf(
        AriaGrammarNote(
          noteId = "note-multi-1",
          noteTitle = "Appunti Storia",
          pageNumber = 1,
          proposal = GrammarProposal(
            note = NoteRevision("note-multi-1", 1L),
            pageId = "p1",
            sourceText = PageText("ciao  mondo"),
            edits = listOf(GrammarEdit("e1", 4, 6, "  ", " ", GrammarReason.DOUBLE_SPACE)),
          ),
        ),
      ),
    )
    rule.waitForIdle()
    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("qaria:grammar-multi-open:note-multi-1"))
    rule.onNodeWithTag("qaria:grammar-multi-open:note-multi-1").performClick()
    assertEquals("note-multi-1", openedNoteId)
  }

  @Test fun quadernoSelfCheckPassesAndCleansUpSandboxDirectory() = runBlocking {
    val report = QuadernoSelfCheck.run(context)
    assertTrue("Self-check N7+Q11 deve passare: ${report.items}", report.passed)
    assertEquals(setOf(SelfCheckKind.SPATIAL_INDEX, SelfCheckKind.INCREMENTAL_SAVE, SelfCheckKind.Q11_MIGRATION),
      report.items.map { it.kind }.toSet())
    // I dettagli riportano i conteggi misurati, non una frase di successo scritta fissa.
    val byKind = report.items.associateBy { it.kind }
    assertTrue(byKind.getValue(SelfCheckKind.INCREMENTAL_SAVE).detail, byKind.getValue(SelfCheckKind.INCREMENTAL_SAVE).detail.startsWith("105/105 "))
    assertTrue(byKind.getValue(SelfCheckKind.Q11_MIGRATION).detail, byKind.getValue(SelfCheckKind.Q11_MIGRATION).detail.startsWith("2/2 "))
    val leftovers = context.cacheDir.listFiles()?.filter { it.name.startsWith("quaderno-selfcheck-") }.orEmpty()
    assertTrue("Nessuna cartella sandbox residua in cacheDir: $leftovers", leftovers.isEmpty())
  }

  @Test fun selfCheckDetailsCarryTheMeasuredCountsInBothLanguages() {
    // Prima le stringhe dicevano «105/105» e «2/2 … D54 OK … rollback=0» scritti fissi, anche a verifica fallita.
    val english = context.createConfigurationContext(
      android.content.res.Configuration(context.resources.configuration).apply { setLocale(java.util.Locale.ENGLISH) },
    )
    val italian = context.createConfigurationContext(
      android.content.res.Configuration(context.resources.configuration).apply { setLocale(java.util.Locale.ITALIAN) },
    )
    // La parola propria di ogni lingua prova che sono stati letti tutti e due i file, non due volte il predefinito.
    for ((localized, words) in listOf(italian to ("tratti" to "verificate"), english to ("strokes" to "verified"))) {
      val save = localized.getString(R.string.qlottof_diag_selfcheck_save_detail, 42, "612.3", 500)
      assertTrue(save, save.startsWith("42/105 ${words.first} ") && "612.3" in save && "500" in save)
      val q11 = localized.getString(R.string.qlottof_diag_selfcheck_q11_detail, 1, 0, 3, 77)
      assertTrue(q11, q11.startsWith("1/2 ${words.second} ") && "D54 0/1" in q11 && "rollback=3" in q11 && "77 ms" in q11)
    }
    assertTrue(SelfCheckItem(SelfCheckKind.Q11_MIGRATION, passed = false, elapsedMs = 1, detail = "x").let { !it.functional })
    assertTrue(SelfCheckItem(SelfCheckKind.SPATIAL_INDEX, passed = false, elapsedMs = 600, detail = "x", functional = true).functional)
  }

  @Test fun quadernoSettingsPageExposesQ7LocalTranscriptionControlsAndDevicePreferencesPersist() {
    val prefs = context.getSharedPreferences("lottof-device-test-${System.nanoTime()}", Context.MODE_PRIVATE)
    val device = DevicePreferences(prefs)
    assertEquals(LocalMode.OFF, device.transcribeLocalMode)
    assertFalse(device.transcriptionPreferences(paired = false).available)

    device.chooseTranscribeLocalMode(LocalMode.CHARGING)
    assertTrue(device.transcriptionPreferences(paired = false).available)
    device.rememberBackupTree("content://test/tree/backup", "Backup Quaderno")

    val reloaded = DevicePreferences(prefs)
    assertEquals(LocalMode.CHARGING, reloaded.transcribeLocalMode)
    assertEquals("content://test/tree/backup", reloaded.backupTreeUri)
    assertEquals("Backup Quaderno", reloaded.backupTreeLabel)

    reloaded.clearBackupTree()
    assertNull(DevicePreferences(prefs).backupTreeUri)
  }
}
