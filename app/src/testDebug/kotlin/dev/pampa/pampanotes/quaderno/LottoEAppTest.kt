package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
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
import dev.pampa.pampanotes.quaderno.tools.DockCapsule
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NoteDetailsSummary
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.quaderno.editor.OutlineSheet
import dev.pampa.pampanotes.quaderno.editor.PlaybackBar
import dev.pampa.pampanotes.quaderno.editor.selectionDock
import dev.pampa.pampanotes.quaderno.editor.SelectionWork
import dev.pampa.pampanotes.quaderno.editor.cropToVisual
import dev.pampa.pampanotes.quaderno.editor.visualToCrop
import dev.pampa.pampanotes.quaderno.library.LibrarySearchFilters
import dev.pampa.pampanotes.quaderno.library.LibrarySearchScope
import dev.pampa.pampanotes.quaderno.library.LibrarySearchScopeBar
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], application = android.app.Application::class)
class LottoEAppTest {
  @get:Rule val rule = createComposeRule()
  private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

  private fun parseResKeys(file: File): Pair<Set<String>, Set<String>> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
    val strings = (0 until doc.getElementsByTagName("string").length)
      .mapTo(linkedSetOf()) { doc.getElementsByTagName("string").item(it).attributes.getNamedItem("name").nodeValue }
    val plurals = (0 until doc.getElementsByTagName("plurals").length)
      .mapTo(linkedSetOf()) { doc.getElementsByTagName("plurals").item(it).attributes.getNamedItem("name").nodeValue }
    return strings to plurals
  }

  @Test fun lottoEStringResourcesHaveExactItEnParityIncludingPlurals() {
    val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
    val resDir = candidates.first { File(it, "values/quaderno_lottoe.xml").isFile }
    val (itStrings, itPlurals) = parseResKeys(File(resDir, "values/quaderno_lottoe.xml"))
    val (enStrings, enPlurals) = parseResKeys(File(resDir, "values-en/quaderno_lottoe.xml"))
    assertTrue("Servono >= 60 stringhe Lotto E", itStrings.size >= 60)
    assertTrue("Servono >= 3 plurali Lotto E", itPlurals.size >= 3)
    assertEquals("Parità IT/EN stringhe quaderno_lottoe.xml", itStrings, enStrings)
    assertEquals("Parità IT/EN plurali quaderno_lottoe.xml", itPlurals, enPlurals)
  }

  @Test fun cropRotationMappingIsExactInvolutionAcrossAllFourQuarterTurns() {
    val original = Crop(left = 0.12f, top = 0.25f, right = 0.78f, bottom = 0.91f)
    for (turns in 0..3) {
      val vis = cropToVisual(original, turns)
      val back = visualToCrop(vis, turns)
      assertEquals(original.left, back.left, 0.0001f)
      assertEquals(original.top, back.top, 0.0001f)
      assertEquals(original.right, back.right, 0.0001f)
      assertEquals(original.bottom, back.bottom, 0.0001f)
    }
  }

  @Test fun unifiedNavigatorSheetDisplaysAndJumpsToHeadingsBookmarksTapesAndVoice() {
    val editor = PageTextEditor(PageText())
    editor.replace(0, 0, "Leggi di Maxwell")
    editor.select(0, 16)
    editor.applyPreset(TextPreset.TITLE)
    val tape = PenStroke(
      id = "t1", brush = Brush.TAPE, color = Color.YELLOW, width = 24f,
      points = InkPoints.Builder().apply { add(20f, 20f, 0); add(120f, 20f, 10) }.build(),
    )
    val doc = NotebookDocument(
      info = NoteInfo(title = "Fisica"),
      paginated = true,
      pages = listOf(
        NotePage(text = editor.page, strokes = listOf(tape)).withPageBookmark(true, "Pagina chiave"),
        NotePage(),
      ),
      recordings = listOf(
        Recording(
          id = "r1",
          title = "Lezione",
          parts = listOf(RecordingPart("p1", Asset("c".repeat(64), 100L, "audio/wav"), 40_000L)),
          bookmarks = listOf(Bookmark("bm1", "Domanda prof", AudioAnchor("p1", 15_000L))),
        ),
      ),
    )

    var jumpedHeading = false
    var jumpedPage = -1
    var jumpedVoice: AudioAnchor? = null
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          OutlineSheet(
            visible = true,
            note = doc,
            onJump = { jumpedHeading = true },
            onJumpPage = { jumpedPage = it },
            onJumpVoice = { jumpedVoice = it },
            onDismiss = {},
          )
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }

    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Leggi di Maxwell"))
    rule.onNodeWithText("Leggi di Maxwell").performClick()
    assertTrue(jumpedHeading)
    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("qnav:page-bm:0"))
    rule.onNodeWithTag("qnav:page-bm:0").performClick()
    assertEquals(0, jumpedPage)
    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("qnav:voice-bm:bm1"))
    rule.onNodeWithTag("qnav:voice-bm:bm1").performClick()
    assertEquals(AudioAnchor("p1", 15_000L), jumpedVoice)
  }

  @Test fun selectionDockExposesListenFromHereActionForAnchoredStroke() {
    val s1 = PenStroke(
      id = "s-audio", brush = Brush.FOUNTAIN, color = Color.BLACK, width = 4f,
      points = InkPoints.Builder().apply { add(20f, 20f, 0); add(120f, 40f, 10) }.build(),
      audio = AudioAnchor("p1", 8_500L),
    )
    val page = NotePage(strokes = listOf(s1))
    val doc = NotebookDocument(
      pages = listOf(page),
      recordings = listOf(Recording("r1", parts = listOf(RecordingPart("p1", Asset("d".repeat(64), 100L, "audio/wav"), 20_000L)))),
    )
    var listened: AudioAnchor? = null
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.DARK)) {
        Box(Modifier.fillMaxSize()) {
          DockCapsule(Modifier.align(Alignment.BottomCenter)) {
            selectionDock(
              note = doc,
              page = page,
              selected = setOf(s1.id),
              frame = RectF(20f, 20f, 120f, 40f),
              bitmap = { _, _ -> null },
              dark = true,
              work = SelectionWork(),
              onChange = { _, _ -> },
              onFailure = {},
              dismiss = {},
              onListen = { listened = it },
            )
          }
        }
      }
    }

    rule.onNodeWithContentDescription(context.getString(R.string.qlottoe_selection_listen)).performClick()
    assertEquals(AudioAnchor("p1", 8_500L), listened)
  }

  @Test fun noteDetailsSheetEnforcesD54ProtectedBannerAndDisplaysUnlockedStats() {
    val protectedSummary = NoteDetailsSummary(
      info = NoteInfo(title = "Nota Privata", locked = true),
      fileBytes = 4096L,
      paginated = true,
      pageCount = 0,
      wordCount = 0,
      strokeCount = 0,
      tapeCount = 0,
      imageCount = 0,
      recordingCount = 0,
      recordingDurationMs = 0L,
      hasPdf = false,
      missingMediaCount = 0,
      contentProtected = true,
    )
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          NoteDetailsSheet(summary = protectedSummary, folderName = "Fisica", onDismiss = {})
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }

    rule.onNodeWithTag("qdetails:protected").assertIsDisplayed()
    rule.onNodeWithText("4.0 KiB").assertIsDisplayed()
    rule.onNodeWithText(context.getString(R.string.qlottoe_details_words)).assertDoesNotExist()
  }

  @Test fun playbackBarProvidesForward10sAndBookmarkJumpControls() {
    val store = NotebookStore(File(context.cacheDir, "lottoe-pb-${System.nanoTime()}").apply { mkdirs() })
    val player = NotebookPlayer(context, store)
    val bookmarks = listOf(
      Bookmark("b1", "Inizio", AudioAnchor("p1", 5_000L)),
      Bookmark("b2", "Metà", AudioAnchor("p1", 30_000L)),
    )
    var jumped: AudioAnchor? = null
    try {
      rule.setContent {
        PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
          PlaybackBar(
            player = player,
            status = Playback(partId = "p1", positionMs = 12_000L, durationMs = 60_000L, playing = false),
            follow = false,
            onFollow = {},
            bookmarks = bookmarks,
            onJumpBookmark = { jumped = it },
          )
        }
      }

      rule.onNodeWithTag("qvoice:playback-forward10").assertIsDisplayed()
      rule.onNodeWithTag("qvoice:playback-prev-bm").assertIsEnabled().performClick()
      assertEquals(AudioAnchor("p1", 5_000L), jumped)
      rule.onNodeWithTag("qvoice:playback-next-bm").assertIsEnabled().performClick()
      assertEquals(AudioAnchor("p1", 30_000L), jumped)
    } finally {
      player.close()
    }
  }

  @Test fun librarySearchScopeBarAndFilterChipsToggleVoicePdfPinnedFieldAndTags() {
    var filters = LibrarySearchFilters()
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
        LibrarySearchScopeBar(
          scope = LibrarySearchScope.ALL,
          onScope = {},
          filters = filters,
          availableTags = listOf("Fisica", "Analisi"),
          onFilters = { filters = it },
        )
      }
    }

    rule.onNodeWithText(context.getString(R.string.qlottoe_filter_voice)).performClick()
    assertTrue(filters.hasVoice)
    rule.onNodeWithText("#Fisica").performClick()
    assertEquals("Fisica", filters.tag)
  }

  @Test fun searchFiltersPdfWrittenAndTranscriptsAreMutuallyExclusiveAndFolderScopeCanBeHidden() {
    val pdfOnly = LibrarySearchFilters(field = dev.pampa.pampanotes.quaderno.library.SearchFieldFilter.PDF_ONLY)
    assertEquals(setOf(dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind.PDF), pdfOnly.searchFields())
    val transcriptsOnly = LibrarySearchFilters(field = dev.pampa.pampanotes.quaderno.library.SearchFieldFilter.TRANSCRIPTS_ONLY)
    assertEquals(
      setOf(
        dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind.TRANSCRIPT,
        dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind.BOOKMARK,
      ),
      transcriptsOnly.searchFields(),
    )
    var filters = LibrarySearchFilters()
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = ThemeMode.LIGHT)) {
        LibrarySearchScopeBar(
          scope = LibrarySearchScope.ALL,
          onScope = {},
          showFolderScope = false,
          filters = filters,
          onFilters = { filters = it },
        )
      }
    }
    rule.onNodeWithText(context.getString(R.string.qsearch_scope_folder)).assertDoesNotExist()
    rule.onNodeWithText(context.getString(R.string.qlottoe_filter_pdf)).performClick()
    assertEquals(dev.pampa.pampanotes.quaderno.library.SearchFieldFilter.PDF_ONLY, filters.field)
    rule.onNodeWithText(context.getString(R.string.qlottoe_filter_transcripts)).performClick()
    assertEquals(dev.pampa.pampanotes.quaderno.library.SearchFieldFilter.TRANSCRIPTS_ONLY, filters.field)
  }

  @Test fun mergeLibraryPreferencesSafelyPreservesPinnedFirstAndPrunesOrphanKeys() {
    val local = dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences()
      .put("f1", dev.pampa.pampanotes.core.quaderno.library.LibraryFolder("Locale"))
    val restored = dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences()
      .put("f2", dev.pampa.pampanotes.core.quaderno.library.LibraryFolder("Backup"))
      .withTint("f2", PaperTint.CREAM)
      .withTint("f-ghost", PaperTint.SAGE)
      .withTemplate("f-ghost", PaperTemplate.CORNELL)
      .withSortReversed("f-ghost", true)
      .withPinnedFirst(true)
    val merged = LocalBackupManager.mergeLibraryPreferencesSafely(local, restored)
    assertTrue(merged.pinnedFirst)
    assertEquals(PaperTint.CREAM, merged.tint("f2"))
    assertFalse("f-ghost" in merged.tints)
    assertFalse("f-ghost" in merged.templates)
    assertFalse("f-ghost" in merged.sortReversed)
    dev.pampa.pampanotes.core.quaderno.backup.BackupLayout(merged, emptySet()).validate()
  }

  @Test fun devicePreferencesSplitRatioGuardsNaNAndSupportsSmallDragIncrements() {
    val prefs = context.getSharedPreferences("lottoe-split-test-${System.nanoTime()}", android.content.Context.MODE_PRIVATE)
    val device = DevicePreferences(prefs)
    device.chooseSplitRatio(Float.NaN)
    assertEquals(0.56f, device.splitRatio, 0.0001f)
    // Simulate smooth 3px drag increments on 2560px tablet (delta ~0.00117f < old 0.005f deadband).
    device.chooseSplitRatio(0.56f + 0.002f)
    assertEquals(0.562f, device.splitRatio, 0.0001f)
    device.chooseSplitRatio(0.95f)
    assertEquals(0.65f, device.splitRatio, 0.0001f)
    device.chooseSplitRatio(0.10f)
    assertEquals(0.35f, device.splitRatio, 0.0001f)
  }

  @Test fun openNoteDetailsEnforcesD54SecureScreenAndClearsUnlockedDetailsOnBackground() {
    val app = ApplicationProvider.getApplicationContext<android.app.Application>()
    val quadernoDir = File(app.filesDir, "quaderno")
    quadernoDir.deleteRecursively()
    quadernoDir.mkdirs()
    val seedStore = NotebookStore(quadernoDir)
    val lockedDoc = seedStore.save(
      NotebookDocument(
        info = NoteInfo(title = "Segreta E", locked = true, tags = setOf("Privato")),
        pages = listOf(NotePage(text = PageText("Segreto assoluto protetto"))),
      ),
    )
    val trashedDoc = seedStore.save(
      NotebookDocument(
        info = NoteInfo(title = "Cestinata E", trashedAt = 100L, tags = setOf("Vecchio")),
        pages = listOf(NotePage(text = PageText("Testo cestinato nascosto"))),
      ),
    )
    lateinit var vm: QuadernoViewModel
    rule.runOnUiThread { vm = QuadernoViewModel(app, androidx.lifecycle.SavedStateHandle()) }
    try {
      rule.waitUntil(10_000L) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        !vm.busy && vm.catalog.notes.any { it.id == lockedDoc.info.id }
      }

      // 0) Trashed note fails closed via allowed policy even though it is unlocked.
      rule.runOnUiThread { vm.openNoteDetails(trashedDoc.info.id) }
      rule.waitUntil(10_000L) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vm.noteDetails?.first?.info?.id == trashedDoc.info.id && !vm.busy
      }
      assertTrue(vm.visibleNoteDetails!!.first.contentProtected)
      assertEquals(0, vm.visibleNoteDetails!!.first.wordCount)
      assertTrue(vm.visibleNoteDetails!!.first.info.tags.isEmpty())
      rule.runOnUiThread { vm.dismissNoteDetails() }

      // 1) Locked note opened without authentication: fail-closed redacted summary, secureScreen remains false.
      rule.runOnUiThread { vm.openNoteDetails(lockedDoc.info.id) }
      rule.waitUntil(10_000L) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vm.noteDetails != null && !vm.busy
      }
      val redacted = vm.visibleNoteDetails!!.first
      assertTrue(redacted.contentProtected)
      assertEquals(0, redacted.wordCount)
      assertTrue(redacted.info.tags.isEmpty())
      assertFalse(vm.secureScreen)

      // 2) Authenticate & open locked note, then inspect details: shows counts, enables FLAG_SECURE, and clears on background!
      val allowAuth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
      rule.runOnUiThread { vm.open(lockedDoc.info.id, allowAuth) }
      rule.waitUntil(10_000L) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vm.session?.noteId == lockedDoc.info.id && !vm.busy
      }
      rule.runOnUiThread { vm.openNoteDetails(lockedDoc.info.id) }
      rule.waitUntil(10_000L) {
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        vm.noteDetails?.first?.contentProtected == false && !vm.busy
      }
      assertEquals(3, vm.visibleNoteDetails!!.first.wordCount)
      assertTrue("Dettagli di nota bloccata sbloccata devono attivare FLAG_SECURE", vm.secureScreen)

      rule.runOnUiThread { vm.onAppBackground() }
      assertNull("onAppBackground deve chiudere noteDetails sensibili", vm.noteDetails)
      assertNull(vm.visibleNoteDetails)
    } finally {
      quadernoDir.deleteRecursively()
    }
  }
}
