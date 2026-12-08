package dev.pampa.pampanotes.ui

import android.content.Context
import android.content.res.XmlResourceParser
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.audio.FluidAudioEnvelopes
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope
import dev.antigravity.fluidengine.security.FluidAppLockState
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.NoteRow
import dev.pampa.pampanotes.core.db.SizeTotal
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.repo.StorageUsage
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.core.spending.BudgetPeriod
import dev.pampa.pampanotes.core.spending.SpendingTotals
import dev.pampa.pampanotes.player.PlaybackState
import dev.pampa.pampanotes.ui.cloudcost.CLOUD_GAUGE_TAG
import dev.pampa.pampanotes.ui.cloudcost.SpendingGauge
import dev.pampa.pampanotes.ui.cloudcost.cloudGaugeReading
import dev.pampa.pampanotes.ui.common.ComputerOnlyControls
import dev.pampa.pampanotes.ui.common.LocalAudioPart
import dev.pampa.pampanotes.ui.common.LocalSubjectRegistry
import dev.pampa.pampanotes.ui.common.LocalWaveforms
import dev.pampa.pampanotes.ui.common.PullToSync
import dev.pampa.pampanotes.ui.common.SubjectRegistry
import dev.pampa.pampanotes.ui.editor.DocumentTitleField
import dev.pampa.pampanotes.ui.editor.EDITOR_TITLE_TAG
import dev.pampa.pampanotes.ui.editor.EditorScreen
import dev.pampa.pampanotes.ui.editor.MarkdownTool
import dev.pampa.pampanotes.ui.editor.TitleEdit
import dev.pampa.pampanotes.ui.editor.documentTitleEdit
import dev.pampa.pampanotes.ui.editor.markdownTools
import dev.pampa.pampanotes.ui.home.HomeScreen
import dev.pampa.pampanotes.ui.home.HomeTags
import dev.pampa.pampanotes.ui.home.HomeUiState
import dev.pampa.pampanotes.ui.home.RecentNote
import dev.pampa.pampanotes.ui.home.ResumeCard
import dev.pampa.pampanotes.ui.home.SyncAttention
import dev.pampa.pampanotes.ui.home.SyncOfferState
import dev.pampa.pampanotes.ui.home.calmSubtitle
import dev.pampa.pampanotes.ui.jobs.JobRow
import dev.pampa.pampanotes.ui.jobs.JobsUiState
import dev.pampa.pampanotes.ui.more.MoreEntry
import dev.pampa.pampanotes.ui.more.MoreGroupKey
import dev.pampa.pampanotes.ui.more.MoreScreen
import dev.pampa.pampanotes.ui.more.MoreTags
import dev.pampa.pampanotes.ui.more.MoreUiState
import dev.pampa.pampanotes.ui.more.moreIndex
import dev.pampa.pampanotes.ui.nav.SettingsSection
import dev.pampa.pampanotes.ui.note.HANDWRITING_GRID_SLACK
import dev.pampa.pampanotes.ui.note.HANDWRITING_GRID_TAG
import dev.pampa.pampanotes.ui.note.HANDWRITING_SHOW_ALL_TAG
import dev.pampa.pampanotes.ui.note.HandwritingPagesGrid
import dev.pampa.pampanotes.ui.note.MAX_INLINE_HANDWRITING_PAGES
import dev.pampa.pampanotes.ui.note.SourceAvailability
import dev.pampa.pampanotes.ui.note.handwritingGridHeight
import dev.pampa.pampanotes.ui.note.handwritingGridHeightPx
import dev.pampa.pampanotes.ui.note.handwritingInlineCount
import dev.pampa.pampanotes.ui.note.sourceAvailability
import dev.pampa.pampanotes.ui.onboarding.CloudKeyDraft
import dev.pampa.pampanotes.ui.onboarding.EndpointDraft
import dev.pampa.pampanotes.ui.onboarding.OnboardingDrafts
import dev.pampa.pampanotes.ui.onboarding.OnboardingFrame
import dev.pampa.pampanotes.ui.onboarding.OnboardingPage
import dev.pampa.pampanotes.ui.onboarding.OnboardingTags
import dev.pampa.pampanotes.ui.onboarding.TranscriberChoice
import dev.pampa.pampanotes.ui.onboarding.onboardingDrafts
import dev.pampa.pampanotes.ui.onboarding.onboardingPages
import dev.pampa.pampanotes.ui.onboarding.providerForChoice
import dev.pampa.pampanotes.ui.onboarding.transcriberChoiceOf
import dev.pampa.pampanotes.ui.session.PLAYER_WAVEFORM_TAG
import dev.pampa.pampanotes.ui.session.PlayerBar
import dev.pampa.pampanotes.ui.session.SessionSection
import dev.pampa.pampanotes.ui.session.SessionSectionOrder
import dev.pampa.pampanotes.ui.session.TIMING_CHIP_TAG
import dev.pampa.pampanotes.ui.session.TimingNote
import dev.pampa.pampanotes.ui.session.TranscriptTimingChip
import dev.pampa.pampanotes.ui.session.TranscriptTimingInfo
import dev.pampa.pampanotes.ui.session.cloudTranscribeEnabled
import dev.pampa.pampanotes.ui.session.transcribeNeedsCloudConfirm
import dev.pampa.pampanotes.ui.settings.StorageOverview
import dev.pampa.pampanotes.ui.settings.StorageTags
import dev.pampa.pampanotes.ui.settings.StorageUiState
import dev.pampa.pampanotes.ui.settings.freeableBytes
import dev.pampa.pampanotes.ui.settings.storageBreakdown
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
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
import org.xmlpull.v1.XmlPullParser

/**
 * Wave B (Salto visivo 4.0): la Home calma, le scorciatoie, Altro a due livelli, la sessione «lettura prima», la
 * ciambella di Archiviazione, il quadrante dei costi cloud, il benvenuto a pagine e l'editor a documento.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WaveBVisualUpgradeTest {

  @get:Rule
  val rule = createComposeRule()

  private val context: Context get() = ApplicationProvider.getApplicationContext()

  @Composable
  private fun Root(content: @Composable () -> Unit) {
    val modalHostState = rememberFluidGlassModalHostState()
    val backdrop = rememberGlassBackdrop()
    val subjects = SubjectRegistry()
    CompositionLocalProvider(LocalSubjectRegistry provides subjects) {
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        CompositionLocalProvider(LocalFluidGlassModalHostState provides modalHostState) {
          Box(Modifier.fillMaxSize()) {
            content()
            FluidGlassModalHost(state = modalHostState, backdrop = backdrop)
          }
        }
      }
    }
  }

  // -----------------------------------------------------------------------------------------------
  // 1. Home calma
  // -----------------------------------------------------------------------------------------------

  private val storia = FolderEntity(id = "f1", name = "Storia", tone = "amber", icon = "history", createdAt = 1L, updatedAt = 1L)

  private fun homeState(): HomeUiState {
    val now = System.currentTimeMillis()
    val note = NoteEntity(id = "n1", folderId = "f1", title = "Rivoluzione francese", body = "", createdAt = 1L, updatedAt = now)
    val row = NoteRow(note = note, sessionCount = 2, audioCount = 2, audioDurationMs = 3_600_000L, sourceCount = 3, untranscribedSessions = 0)
    return HomeUiState(
      recent = listOf(RecentNote(row, storia)),
      resume = ResumeCard(
        sessionId = "s1",
        noteTitle = "Lezione sul Terrore",
        folderId = "f1",
        sessionTitle = "",
        sessionDate = "2026-12-01",
        positionMs = 600_000L,
        durationMs = 3_600_000L,
        at = now,
        folder = storia,
      ),
      noteCount = 3,
      folderCount = 1,
      loading = false,
    )
  }

  @Composable
  private fun HomeHost(state: HomeUiState, wave: FluidAudioEnvelope?, attention: SyncAttention?, onRecord: () -> Unit = {}) {
    HomeScreen(
      state = state,
      resumeWave = wave,
      syncAttention = attention,
      syncOffer = SyncOfferState(),
      updateCard = null,
      onOpenNote = {},
      onImport = {},
      onOpenJobs = {},
      onResumeSession = {},
      onSearch = {},
      onScanDocument = {},
      onRecord = onRecord,
      onSyncClick = {},
      onDismissSyncOffer = {},
      onDismissResume = {},
      onTogglePinned = { _, _ -> },
      onDeleteNote = {},
      onDeleteNotes = {},
      onTranscribeSelected = {},
      onTranscribeAll = {},
      exportSheet = { _, _ -> },
      computerOnlyOverride = mockk<ComputerOnlyControls>(relaxed = true),
      pullOverride = PullToSync(isRefreshing = false, onRefresh = null),
    )
  }

  @Test
  @Config(qualifiers = "it-w411dp-h1400dp")
  fun home_isCalm_resumeBeforeSync_recordShortcut_noTechnicalCards() {
    rule.setContent { Root { HomeHost(homeState(), wave = null, attention = SyncAttention.FOREIGN_ACCOUNT) } }
    rule.waitForIdle()

    // La fascia compatta (un fatto solo), poi Riprendi, poi la sincronizzazione ferma (Wave A, intatta).
    rule.onNodeWithTag(HomeTags.SUMMARY).assertExists()
    val resume = rule.onNodeWithTag(HomeTags.RESUME).fetchSemanticsNode().boundsInRoot
    val sync = rule.onNodeWithTag(HomeTags.SYNC).fetchSemanticsNode().boundsInRoot
    assertTrue("Riprendi viene prima della riga della sincronizzazione", resume.top < sync.top)

    // Senza `.fluidwave` locale: la barra d'avanzamento, niente onda (e niente download).
    assertEquals(1, rule.onAllNodesWithTag(HomeTags.RESUME_PROGRESS, useUnmergedTree = true).fetchSemanticsNodes().size)
    assertEquals(0, rule.onAllNodesWithTag(HomeTags.RESUME_WAVE, useUnmergedTree = true).fetchSemanticsNodes().size)

    // Le schede tecniche stanno in Lavori.
    assertEquals(0, rule.onAllNodesWithText(context.getString(R.string.holes_offer_eyebrow), substring = true, ignoreCase = true).fetchSemanticsNodes().size)
    assertEquals(0, rule.onAllNodesWithText(context.getString(R.string.tailscale_card_title)).fetchSemanticsNodes().size)
    // Niente tessere statistiche duplicate nella pagina: stanno nel foglio.
    assertEquals(0, rule.onAllNodesWithText(context.getString(R.string.home_stats_section)).fetchSemanticsNodes().size)

    // «Registra» a un tocco nella barra.
    assertTrue(rule.onAllNodesWithContentDescription(context.getString(R.string.recorder_action_record)).fetchSemanticsNodes().isNotEmpty())

    // Ultime note calme: «Materia · oggi», senza il badge della durata (non e' un'azione).
    val today = context.getString(R.string.date_today)
    assertTrue(rule.onAllNodesWithText("Storia · $today", substring = true).fetchSemanticsNodes().isNotEmpty())
    assertEquals(0, rule.onAllNodesWithText(context.getString(R.string.note_to_transcribe)).fetchSemanticsNodes().size)
  }

  @Test
  @Config(qualifiers = "it-w411dp-h1400dp")
  fun home_resumeShowsLocalWave_whenSidecarEnvelopeIsThere() {
    val wave = FluidAudioEnvelope.of(FloatArray(200) { if (it % 2 == 0) 0.8f else 0.2f })
    rule.setContent { Root { HomeHost(homeState(), wave = wave, attention = null) } }
    rule.waitForIdle()
    assertEquals(1, rule.onAllNodesWithTag(HomeTags.RESUME_WAVE, useUnmergedTree = true).fetchSemanticsNodes().size)
    assertEquals(0, rule.onAllNodesWithTag(HomeTags.RESUME_PROGRESS, useUnmergedTree = true).fetchSemanticsNodes().size)
    // Senza sincronizzazione ferma la riga non c'e'.
    assertEquals(0, rule.onAllNodesWithTag(HomeTags.SYNC).fetchSemanticsNodes().size)
  }

  @Test
  fun home_calmSubtitle_isFolderAndDate_pinnedFirst() {
    assertEquals("Storia · ieri", calmSubtitle("Storia", "ieri", null))
    assertEquals("Fissata · Storia · ieri", calmSubtitle("Storia", "ieri", "Fissata"))
    assertEquals("ieri", calmSubtitle(null, "ieri", null))
    assertEquals("ieri", calmSubtitle(" ", "ieri", null))
  }

  @Test
  fun resumeCard_remainingAndProgress() {
    val card = homeState().resume!!
    assertEquals(3_000_000L, card.remainingMs)
    assertEquals(600_000f / 3_600_000f, card.progress, 0.0001f)
    assertEquals(0L, card.copy(positionMs = 9_000_000L).remainingMs)
  }

  // -----------------------------------------------------------------------------------------------
  // 2. Scorciatoie statiche + intent
  // -----------------------------------------------------------------------------------------------

  @Test
  fun shortcutsXml_declaresRecordImportSearch_andKeepsDirectShareTarget() {
    val shortcuts = mutableMapOf<String, String>()
    var currentId: String? = null
    var shareTargets = 0
    var shareCategory = false
    val parser: XmlResourceParser = context.resources.getXml(R.xml.shortcuts)
    val ns = "http://schemas.android.com/apk/res/android"
    while (parser.next() != XmlPullParser.END_DOCUMENT) {
      if (parser.eventType != XmlPullParser.START_TAG) continue
      when (parser.name) {
        "shortcut" -> currentId = parser.getAttributeValue(ns, "shortcutId")
        "intent" -> currentId?.let { id ->
          shortcuts[id] = parser.getAttributeValue(ns, "action").orEmpty()
          assertTrue(
            "targetPackage della scorciatoia $id",
            parser.getAttributeValue(ns, "targetPackage").orEmpty().startsWith("dev.pampa.pampanotes"),
          )
          assertEquals("dev.pampa.pampanotes.MainActivity", parser.getAttributeValue(ns, "targetClass"))
        }
        "share-target" -> shareTargets++
        "category" -> if (parser.getAttributeValue(ns, "name") == "dev.pampa.pampanotes.SHARE_TARGET") shareCategory = true
      }
    }
    assertEquals(
      mapOf(
        "record" to MainViewModel.ACTION_SHORTCUT_RECORD,
        "import" to MainViewModel.ACTION_SHORTCUT_IMPORT,
        "search" to MainViewModel.ACTION_SHORTCUT_SEARCH,
      ),
      shortcuts,
    )
    assertEquals("Direct Share resta", 1, shareTargets)
    assertTrue(shareCategory)
  }

  @Test
  fun shortcutsXml_mainAndDebugCopiesStayInSync() {
    val main = sequenceOf(File("src/main/res/xml/shortcuts.xml"), File("app/src/main/res/xml/shortcuts.xml")).firstOrNull { it.isFile }
    val debug = sequenceOf(File("src/debug/res/xml/shortcuts.xml"), File("app/src/debug/res/xml/shortcuts.xml")).firstOrNull { it.isFile }
    org.junit.Assume.assumeTrue(main != null && debug != null)
    // Uguali tranne il pacchetto (la build di debug ha il suffisso .debug) e il commento in testa.
    fun body(file: File) = file.readText().substringAfter("<shortcuts").replace("dev.pampa.pampanotes.debug\"", "dev.pampa.pampanotes\"")
    assertEquals(body(main!!), body(debug!!))
    assertTrue(debug.readText().contains("android:targetPackage=\"dev.pampa.pampanotes.debug\""))
  }

  @Test
  fun shortcutIntents_becomeShortcutOutcomes() {
    assertEquals(IntentOutcome.Shortcut(ShortcutAction.RECORD), shortcutOutcome(MainViewModel.ACTION_SHORTCUT_RECORD))
    assertEquals(IntentOutcome.Shortcut(ShortcutAction.IMPORT), shortcutOutcome(MainViewModel.ACTION_SHORTCUT_IMPORT))
    assertEquals(IntentOutcome.Shortcut(ShortcutAction.SEARCH), shortcutOutcome(MainViewModel.ACTION_SHORTCUT_SEARCH))
    assertNull(shortcutOutcome(android.content.Intent.ACTION_MAIN))
    assertNull(shortcutOutcome(null))
  }

  // -----------------------------------------------------------------------------------------------
  // 3. Altro piatto a due livelli
  // -----------------------------------------------------------------------------------------------

  @Test
  fun moreIndex_isTwoLevels_withAccountOnTop_andThreeGroups() {
    val groups = moreIndex(refinementAvailable = true, hasFeedback = true)
    assertEquals(listOf(MoreGroupKey.TOP, MoreGroupKey.TRANSCRIPTION, MoreGroupKey.DATA, MoreGroupKey.APP), groups.map { it.key })
    assertEquals(listOf(MoreEntry.ACCOUNT, MoreEntry.JOBS, MoreEntry.EXPORT_ALL), groups[0].entries)
    assertEquals(listOf(MoreEntry.WHO_TRANSCRIBES, MoreEntry.LANGUAGE, MoreEntry.REFINEMENT, MoreEntry.CLOUD_COSTS), groups[1].entries)
    assertTrue(groups[2].entries.containsAll(listOf(MoreEntry.SYNC, MoreEntry.COMPUTER, MoreEntry.BACKUP, MoreEntry.STORAGE, MoreEntry.SHARES, MoreEntry.GUESTS)))
    assertTrue(groups[3].entries.containsAll(listOf(MoreEntry.APPEARANCE, MoreEntry.RECORDINGS, MoreEntry.HELP, MoreEntry.ABOUT)))
    // «Chi trascrive» e' un posto solo: la pagina Trascrizione.
    assertEquals(SettingsSection.TRANSCRIPTION, MoreEntry.WHO_TRANSCRIBES.section)
    assertEquals(SettingsSection.SERVICES, MoreEntry.COMPUTER.section)
    // Ogni sezione raggiungibile da Altro e' una di quelle dell'indice di prima: nessuna pagina persa.
    val reachable = groups.flatMap { it.entries }.mapNotNull { it.section }.toSet()
    val legacy = dev.pampa.pampanotes.ui.settings.visibleSettingsSections(refinementAvailable = true).toSet()
    assertEquals(legacy, reachable)
  }

  @Test
  fun moreIndex_respectsRefinementFlag_andFeedback() {
    val off = moreIndex(refinementAvailable = false, hasFeedback = false)
    assertFalse(off.flatMap { it.entries }.contains(MoreEntry.REFINEMENT))
    assertFalse(off.flatMap { it.entries }.contains(MoreEntry.HELP))
  }

  @Test
  @Config(qualifiers = "it-w411dp-h2400dp")
  fun moreScreen_rendersGroups_hidesRefinementWhenFlagOff_andOpensSections() {
    val opened = mutableListOf<SettingsSection>()
    var jobs = 0
    rule.setContent {
      Root {
        MoreScreen(
          state = MoreUiState(activeJobs = 2, provider = TranscriptionProviderId.CUSTOM, hasEndpoint = true),
          refinementAvailable = false,
          hasFeedback = false,
          updateAvailable = null,
          accountRow = { Text("ACCOUNT-ROW") },
          syncAttention = SyncAttention.OFFER_ENABLE,
          syncOffer = SyncOfferState(),
          onSyncClick = {},
          onDismissSyncOffer = {},
          onOpenJobs = { jobs++ },
          onOpenSection = { opened += it },
          onOpenFeedback = {},
          exportSheet = { _, _ -> },
          cloudCostsSheet = { _, _ -> },
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithTag(MoreTags.group(MoreGroupKey.TOP)).assertExists()
    rule.onNodeWithTag(MoreTags.group(MoreGroupKey.TRANSCRIPTION)).assertExists()
    assertTrue(rule.onAllNodesWithText("ACCOUNT-ROW").fetchSemanticsNodes().isNotEmpty())
    // L'offerta della sincronizzazione a un tocco (Wave A) sta sotto l'account.
    rule.onNodeWithTag(HomeTags.SYNC).assertExists()
    assertEquals(0, rule.onAllNodesWithTag(MoreTags.entry(MoreEntry.REFINEMENT)).fetchSemanticsNodes().size)
    rule.onNodeWithTag(MoreTags.entry(MoreEntry.WHO_TRANSCRIBES)).performClick()
    rule.onNodeWithTag(MoreTags.entry(MoreEntry.JOBS)).performClick()
    rule.waitForIdle()
    assertEquals(listOf(SettingsSection.TRANSCRIPTION), opened)
    assertEquals(1, jobs)
  }

  // -----------------------------------------------------------------------------------------------
  // 4. Sessione «lettura prima», chip dei tempi, onda solo locale
  // -----------------------------------------------------------------------------------------------

  @Test
  fun sessionOrder_readsFirst_recordingsLast() {
    val order = SessionSectionOrder
    assertTrue(order.indexOf(SessionSection.TRANSCRIPT) < order.indexOf(SessionSection.RECORDINGS))
    assertEquals(SessionSection.RECORDINGS, order.last())
    assertEquals(order.indexOf(SessionSection.TRANSCRIPT) - 1, order.indexOf(SessionSection.TIMING_CHIP))
    assertTrue(order.indexOf(SessionSection.TRANSCRIPT_HEADER) < order.indexOf(SessionSection.TIMING_CHIP))
    assertEquals(SessionSection.entries.size, order.toSet().size)
  }

  @Test
  fun timingInfo_condensesTechnicalNotesIntoOneChip() {
    val estimatedRaw = TranscriptTimingInfo.of(
      kind = TranscriptKind.RAW, cloudRaw = false, cloudReady = false, cloudMeasured = false,
      rawParagraphs = true, wordsEstimated = true, untimedSegments = false, runSummary = "Groq · 3 min",
    )
    assertEquals(listOf(TimingNote.WORDS_ESTIMATED), estimatedRaw.notes)
    assertTrue(estimatedRaw.estimated)
    assertEquals("Groq · 3 min", estimatedRaw.runSummary)

    val cloudPreparing = TranscriptTimingInfo.of(TranscriptKind.RAW, true, false, false, false, false, false, null)
    assertEquals(listOf(TimingNote.CLOUD_PREPARING), cloudPreparing.notes)
    val cloudMeasured = TranscriptTimingInfo.of(TranscriptKind.RAW, true, true, true, false, false, false, null)
    assertFalse(cloudMeasured.estimated)
    assertTrue(cloudMeasured.shown)

    val untimed = TranscriptTimingInfo.of(TranscriptKind.RAW, false, false, false, false, false, true, null)
    assertEquals(listOf(TimingNote.UNTIMED), untimed.notes)

    val refined = TranscriptTimingInfo.of(TranscriptKind.REFINED, false, false, false, false, true, true, "Groq")
    assertFalse("Una raffinata non ha note sui tempi ne' un giro suo", refined.shown)
    assertFalse(TranscriptTimingInfo.of(null, false, false, false, false, true, true, "x").shown)
  }

  @Test
  @Config(qualifiers = "it")
  fun timingChip_hasAccessibleName_andOpensDetails() {
    var opened = 0
    val info = TranscriptTimingInfo(listOf(TimingNote.WORDS_ESTIMATED))
    rule.setContent { Root { TranscriptTimingChip(info = info, onOpen = { opened++ }) } }
    val label = context.getString(R.string.session_timing_chip_estimated)
    val description = context.getString(R.string.session_timing_chip_a11y, label)
    assertTrue(rule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty())
    rule.onNodeWithTag(TIMING_CHIP_TAG).performClick()
    rule.waitForIdle()
    assertEquals(1, opened)
  }

  @Test
  fun playerBar_usesWaveformOnlyWithLocalEnvelope() {
    var envelope: FluidAudioEnvelope? by mutableStateOf(null)
    rule.setContent {
      PampaTheme(settings = EngineSettings(themeMode = ThemeMode.LIGHT)) {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.width(400.dp)) {
          PlayerBar(
            state = PlaybackState(positionMs = 30_000L, durationMs = 600_000L, playing = false),
            backdrop = backdrop,
            onPlayPause = {},
            onSkip = {},
            onSeek = {},
            onCycleSpeed = {},
            envelope = envelope,
          )
        }
      }
    }
    rule.waitForIdle()
    // Un file solo sul computer (nessun inviluppo locale): lo scrubber di sempre.
    assertEquals(0, rule.onAllNodesWithTag(PLAYER_WAVEFORM_TAG).fetchSemanticsNodes().size)
    envelope = FluidAudioEnvelope.of(FloatArray(500) { 0.5f })
    rule.waitForIdle()
    assertEquals(1, rule.onAllNodesWithTag(PLAYER_WAVEFORM_TAG).fetchSemanticsNodes().size)
    assertTrue(rule.onAllNodesWithContentDescription(context.getString(R.string.player_scrubber)).fetchSemanticsNodes().isNotEmpty())
  }

  @Test
  fun localWaveforms_concat_placesPartsByRealDuration() {
    val first = FluidAudioEnvelope.of(FloatArray(50) { 1f }) // 1 s di voce
    val second = FluidAudioEnvelope.of(FloatArray(50) { 0f }) // 1 s di silenzio
    val joined = LocalWaveforms.concat(listOf(first to 1_000L, second to 1_000L))
    assertNotNull(joined)
    assertEquals(2_000L, joined!!.durationMillis)
    assertEquals(1f, joined.peak(0L, 900L), 0.01f)
    assertEquals(0f, joined.peak(1_100L, 2_000L), 0.01f)
    // Una registrazione di ore resta sotto il tetto dei valori.
    val long = LocalWaveforms.concat(listOf(FluidAudioEnvelope.of(FloatArray(10)) to 19 * 3_600_000L))
    assertTrue(long!!.size <= LocalWaveforms.MAX_VALUES + 1)
    assertNull(LocalWaveforms.concat(emptyList()))
  }

  @Test
  fun localWaveforms_load_neverDownloads_andNeedsEveryPart() = runBlocking {
    val dir = File(context.cacheDir, "waveb-${System.nanoTime()}").apply { mkdirs() }
    val audio = File(dir, "p1.m4a").apply { writeBytes(ByteArray(16)); setLastModified(1_000L) }
    FluidAudioEnvelopes.save(audio, FluidAudioEnvelope.of(FloatArray(100) { 0.4f }))
    FluidAudioEnvelopes.sidecar(audio).setLastModified(2_000L)
    val part = LocalAudioPart(audio, 2_000L)

    // Il sidecar c'e': l'onda arriva senza decodificare niente.
    assertNotNull(LocalWaveforms.load(listOf(part), decode = false))
    // Una parte che sta solo sul computer di casa (ne' file ne' sidecar): nessuna onda, nessun download.
    val remote = LocalAudioPart(File(dir, "remote.m4a"), 60_000L)
    assertNull(LocalWaveforms.load(listOf(part, remote), decode = false))
    // Un file qui senza sidecar e senza permesso di decodificare: niente.
    val bare = File(dir, "p2.m4a").apply { writeBytes(ByteArray(16)) }
    assertNull(LocalWaveforms.load(listOf(LocalAudioPart(bare, 1_000L)), decode = false))
    // Il file tolto da «Libera spazio»: la sessione (che fa saltare il lettore) non mostra l'onda, la Home si'.
    audio.delete()
    assertNull(LocalWaveforms.load(listOf(part), decode = false, requireAudio = true))
    assertNotNull(LocalWaveforms.load(listOf(part), decode = false, requireAudio = false))
    dir.deleteRecursively()
    Unit
  }

  // -----------------------------------------------------------------------------------------------
  // 5. Archiviazione (ciambella + «Libera X») e costi cloud (quadrante)
  // -----------------------------------------------------------------------------------------------

  private fun usage(evictable: Long = 0L, exports: Long = 0L) = StorageUsage(
    audio = SizeTotal(3, 300_000_000L),
    sources = SizeTotal(5, 20_000_000L),
    jobsBytes = 1_000_000L,
    exportsBytes = exports,
    databaseBytes = 4_000_000L,
    evictableAudio = SizeTotal(1, evictable),
  )

  @Test
  fun storageBreakdown_slicesAreDisjointAndSumToTotal() {
    val u = usage(exports = 2_000_000L)
    val breakdown = storageBreakdown(u, arrivalsBytes = 500_000L)
    assertEquals(300_000_000L, breakdown.audioBytes)
    assertEquals(20_000_000L, breakdown.sourceBytes)
    assertEquals(4_000_000L + 1_000_000L + 2_000_000L + 500_000L, breakdown.otherBytes)
    assertEquals(u.totalBytes + 500_000L, breakdown.totalBytes)
    assertEquals(0L, freeableBytes(usage()))
    assertEquals(100_000_000L + 2_000_000L, freeableBytes(usage(evictable = 100_000_000L, exports = 2_000_000L)))
  }

  @Test
  @Config(qualifiers = "it")
  fun storageOverview_drawsDonut_andOneFreeButtonOnlyWhenSomethingIsFreeable() {
    var state by mutableStateOf(StorageUiState(usage = usage()))
    var freed = 0
    rule.setContent { Root { StorageOverview(state = state, onFree = { freed++ }) } }
    rule.waitForIdle()
    rule.onNodeWithTag(StorageTags.DONUT).assertExists()
    assertEquals(0, rule.onAllNodesWithTag(StorageTags.FREE).fetchSemanticsNodes().size)
    state = StorageUiState(usage = usage(evictable = 120_000_000L))
    rule.waitForIdle()
    rule.onNodeWithTag(StorageTags.FREE).performClick()
    assertEquals(1, freed)
  }

  @Test
  fun cloudGauge_readsSpentOverBudget_andNeedsABudget() {
    val totals = SpendingTotals(actualUsd = "1.50", reservedUsd = "0.50", unknownRequests = 0, availableUsd = "3.00")
    val reading = cloudGaugeReading(totals, budgetUsd = "5.00")
    assertNotNull(reading)
    assertEquals(2f, reading!!.spentUsd, 0.001f)
    assertEquals(5f, reading.budgetUsd, 0.001f)
    assertEquals(0.4f, reading.fraction, 0.001f)
    assertNull(cloudGaugeReading(totals, budgetUsd = null))
    assertNull(cloudGaugeReading(totals, budgetUsd = "0"))
    assertEquals(1f, cloudGaugeReading(totals, "1.00")!!.fraction, 0.001f)
  }

  @Test
  @Config(qualifiers = "it")
  fun cloudGauge_rendersFluidGauge() {
    val reading = cloudGaugeReading(SpendingTotals("4.00", "0", 0, "1.00"), "5.00")!!
    rule.setContent { Root { SpendingGauge(reading, BudgetPeriod.MONTHLY) } }
    rule.waitForIdle()
    rule.onNodeWithTag(CLOUD_GAUGE_TAG).assertExists()
  }

  @Test
  fun jobs_splitActionableFailuresFromHistory() {
    fun job(id: String, state: dev.pampa.pampanotes.core.db.JobState) = dev.pampa.pampanotes.core.db.JobEntity(
      id = id, sessionId = "s-$id", type = dev.pampa.pampanotes.core.db.JobType.TRANSCRIBE, provider = "custom",
      state = state, createdAt = 1L, updatedAt = 1L,
    )
    val failed = JobRow(job("a", dev.pampa.pampanotes.core.db.JobState.FAILED), "A", "2026-12-01", standing = dev.pampa.pampanotes.core.repo.FailureStanding.RETRYABLE)
    val superseded = JobRow(job("b", dev.pampa.pampanotes.core.db.JobState.FAILED), "B", "2026-12-01", standing = dev.pampa.pampanotes.core.repo.FailureStanding.SUPERSEDED)
    val done = JobRow(job("c", dev.pampa.pampanotes.core.db.JobState.DONE), "C", "2026-12-01")
    val state = JobsUiState(finished = listOf(failed, superseded, done), loading = false)
    assertEquals(listOf(failed), state.actionable)
    assertEquals(listOf(superseded, done), state.history)
  }

  // -----------------------------------------------------------------------------------------------
  // 6. Benvenuto a pagine, editor a documento, fonti e pagine a mano
  // -----------------------------------------------------------------------------------------------

  @Test
  fun onboarding_hasThreeCleanPages_andAClearTranscriberChoice() {
    assertEquals(listOf(OnboardingPage.WELCOME, OnboardingPage.PROVIDER, OnboardingPage.BACKUP), onboardingPages())
    assertEquals(TranscriberChoice.COMPUTER, transcriberChoiceOf(TranscriptionProviderId.CUSTOM, hasEndpoint = false, hasCloudKey = false))
    assertEquals(TranscriberChoice.COMPUTER, transcriberChoiceOf(TranscriptionProviderId.GROQ, hasEndpoint = true, hasCloudKey = false))
    assertEquals(TranscriberChoice.CLOUD, transcriberChoiceOf(TranscriptionProviderId.GROQ, hasEndpoint = false, hasCloudKey = true))
    assertEquals(TranscriberChoice.LATER, transcriberChoiceOf(TranscriptionProviderId.GROQ, hasEndpoint = false, hasCloudKey = false))
  }

  @Test
  @Config(qualifiers = "it")
  fun editor_titleIsBorderlessDocumentTitle_andKeyboardBarHasIconTools() {
    var tools: List<MarkdownTool> = emptyList()
    rule.setContent {
      Root {
        tools = markdownTools()
        EditorScreen(
          noteId = "note-1",
          title = "Appunti di analisi",
          body = "Limiti",
          updatedAt = 1_000L,
          saving = false,
          conflictTitle = null,
          conflicts = emptyList(),
          onTitleChange = {},
          onBodyChange = {},
          onResolveConflict = { _, done -> done() },
          onDone = {},
        )
      }
    }
    rule.waitForIdle()
    rule.onNodeWithTag(EDITOR_TITLE_TAG).assert(hasText("Appunti di analisi"))
    // Niente etichetta «Titolo» sopra un campo con un bordo: il titolo e' testo grande, come in un documento.
    assertEquals(0, rule.onAllNodesWithText(context.getString(R.string.editor_note_title)).fetchSemanticsNodes().size)
    assertEquals(listOf("heading", "bold", "list", "quote", "code"), tools.map { it.id })
    assertTrue("Ogni strumento ha un nome per TalkBack", tools.all { it.label.isNotBlank() })
    val heading = tools.first { it.id == "heading" }.apply(TextFieldValue("Limiti", TextRange(0)))
    assertEquals("## Limiti", heading.text)
    val bold = tools.first { it.id == "bold" }.apply(TextFieldValue("Limiti", TextRange(0, 6)))
    assertEquals("**Limiti**", bold.text)
  }

  @Test
  fun sources_availabilityDrivesFileTileStatus() {
    assertEquals(SourceAvailability.READY, sourceAvailability(missing = false, relayReady = false, archived = false))
    assertEquals(SourceAvailability.REMOTE, sourceAvailability(missing = true, relayReady = false, archived = true))
    assertEquals(SourceAvailability.REMOTE, sourceAvailability(missing = true, relayReady = true, archived = false))
    assertEquals(SourceAvailability.UNAVAILABLE, sourceAvailability(missing = true, relayReady = false, archived = false))
  }

  @Test
  fun handwritingGrid_hasFiniteHeight_insideTheNoteList() {
    // Due colonne su 400 dp con 8 dp di spazio: celle da 196 dp, alte 196/0,75 per eccesso (262); cinque pagine = tre
    // righe, piu' il margine sotto l'ultima.
    val height = handwritingGridHeight(count = 5, columns = 2, width = 400.dp, spacing = 8.dp)
    val content = (400f - 8f) / 2f / 0.75f * 3 + 8f * 2
    assertTrue("Mai piu' bassa del contenuto: l'ultima riga non si taglia", height.value >= content)
    assertEquals(262f * 3 + 8f * 2 + HANDWRITING_GRID_SLACK.value, height.value, 0.001f)
    assertEquals(0f, handwritingGridHeight(0, 2, 400.dp, 8.dp).value, 0.001f)
    assertTrue(height.value.isFinite())
  }

  // -----------------------------------------------------------------------------------------------
  // 7. Correzioni della revisione indipendente di Wave B
  // -----------------------------------------------------------------------------------------------

  @Test
  fun handwritingGrid_neverNegativeOnNarrowWidths_andMatchesGridCellsFixed() {
    // Larghezze strette o di passaggio (sotto i 24 dp i solchi superano le celle): mai un'altezza negativa.
    for (width in listOf(0, 1, 4, 8, 12, 16, 23)) {
      for (columns in listOf(2, 3, 4)) {
        val height = handwritingGridHeight(count = 9, columns = columns, width = width.dp, spacing = 8.dp)
        assertTrue("$width dp, $columns colonne: $height", height >= 0.dp && height.value.isFinite())
      }
    }
    assertEquals(0, handwritingGridHeightPx(count = 9, columns = 4, widthPx = 0, spacingPx = 8))
    assertTrue(handwritingGridHeightPx(count = 9, columns = 4, widthPx = 10, spacingPx = 8) >= 0)
    // L'aritmetica di `GridCells.Fixed`: 401 px in due colonne con 8 px di solco = 196 + 197 px; la riga e' alta quanto
    // la cella larga 197 px (197/0,75 = 262,67 → 263), mai quanto quella stretta.
    assertEquals(263 * 2 + 8, handwritingGridHeightPx(count = 3, columns = 2, widthPx = 401, spacingPx = 8))
    // In una densita' frazionaria lo stesso calcolo, in pixel, con il margine sopra.
    val density = androidx.compose.ui.unit.Density(2.75f)
    val dp = handwritingGridHeight(count = 7, columns = 3, width = 392.dp, spacing = 8.dp, density = density)
    val px = handwritingGridHeightPx(7, 3, with(density) { 392.dp.roundToPx() }, with(density) { 8.dp.roundToPx() })
    assertTrue(with(density) { dp.toPx() } >= px)
  }

  @Test
  fun handwritingGrid_capsInlinePages_andOffersTheFullGrid() {
    assertEquals(MAX_INLINE_HANDWRITING_PAGES, handwritingInlineCount(35))
    assertEquals(5, handwritingInlineCount(5))
    assertEquals(0, handwritingInlineCount(0))
    fun page(index: Int) = dev.pampa.pampanotes.core.db.SourceEntity(
      id = "p$index", noteId = "n1", kind = dev.pampa.pampanotes.core.db.SourceKind.IMAGE, originalName = "pagina-$index.png",
      mime = "image/png", sizeBytes = 10L, sha256 = "", storedFileName = "p$index.png", importedAt = 1L,
    )
    val pages = (1..35).map(::page)
    // Tutte «altrove»: nessuna miniatura da leggere dal disco nel test.
    val missing = pages.mapTo(HashSet()) { it.id }
    rule.setContent {
      Root {
        // Una colonna stretta: nessuna eccezione per un'altezza negativa.
        Box(Modifier.width(20.dp)) { HandwritingPagesGrid(pages = pages, missing = missing, onOpen = {}) }
      }
    }
    rule.waitForIdle()
    rule.onNodeWithTag(HANDWRITING_GRID_TAG).assertExists()
    rule.onNodeWithTag(HANDWRITING_SHOW_ALL_TAG).assertExists()
    // Nella nota al massimo le prime dodici pagine: la tredicesima no.
    assertEquals(
      0,
      rule.onAllNodesWithContentDescription(context.getString(R.string.note_handwriting_page, 13), substring = true, useUnmergedTree = true)
        .fetchSemanticsNodes().size,
    )
    assertTrue(
      rule.onAllNodesWithContentDescription(context.getString(R.string.note_handwriting_page, 12), substring = true, useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty(),
    )
  }

  @Test
  fun editor_titleNeverKeepsNewlines_andEnterMovesToTheBody() {
    assertEquals(TitleEdit("Analisi", moveToBody = false), documentTitleEdit("Analisi"))
    assertEquals(TitleEdit("Analisi", moveToBody = true), documentTitleEdit("Analisi\n"))
    assertEquals(TitleEdit("Analisi", moveToBody = true), documentTitleEdit("Analisi\r\n"))
    assertEquals(TitleEdit("Analisi uno", moveToBody = true), documentTitleEdit("Analisi\nuno"))
    assertEquals(TitleEdit("Analisi uno", moveToBody = true), documentTitleEdit("Analisi\r\nuno"))

    val titles = mutableListOf<String>()
    var next = 0
    rule.setContent {
      Root {
        var title by androidx.compose.runtime.remember { mutableStateOf("") }
        DocumentTitleField(
          title = title,
          onTitleChange = {
            titles += it
            title = it
          },
          onNext = { next++ },
        )
      }
    }
    rule.onNodeWithTag(EDITOR_TITLE_TAG).performTextReplacement("Limiti notevoli\n")
    rule.waitForIdle()
    assertEquals("Limiti notevoli", titles.last())
    assertEquals(1, next)
    // Un secondo Invio nello stesso punto porta di nuovo al corpo, e il titolo resta una riga.
    rule.onNodeWithTag(EDITOR_TITLE_TAG).performTextReplacement("Limiti notevoli\n")
    rule.waitForIdle()
    assertEquals(2, next)
    rule.onNodeWithTag(EDITOR_TITLE_TAG).performTextReplacement("Limiti\r\nnotevoli")
    rule.waitForIdle()
    assertEquals("Limiti notevoli", titles.last())
    assertTrue("Nessun a capo arriva al titolo", titles.none { '\n' in it || '\r' in it })
  }

  @Test
  fun moreBadge_countsOnlyTheFailuresJobsShowsInView() {
    fun job(id: String, state: dev.pampa.pampanotes.core.db.JobState) = dev.pampa.pampanotes.core.db.JobEntity(
      id = id, sessionId = "s-$id", type = dev.pampa.pampanotes.core.db.JobType.TRANSCRIBE, provider = "custom",
      state = state, createdAt = 1L, updatedAt = 1L,
    )
    val failed = dev.pampa.pampanotes.core.db.JobState.FAILED
    val jobs = listOf(job("a", failed), job("b", failed), job("c", failed), job("d", failed), job("e", failed),
      job("f", dev.pampa.pampanotes.core.db.JobState.DONE))
    val standings = mapOf(
      "a" to dev.pampa.pampanotes.core.repo.FailureStanding.RETRYABLE,
      "b" to dev.pampa.pampanotes.core.repo.FailureStanding.SUPERSEDED,
      "c" to dev.pampa.pampanotes.core.repo.FailureStanding.ORPHANED,
      "d" to dev.pampa.pampanotes.core.repo.FailureStanding.NO_SPEECH,
      "e" to dev.pampa.pampanotes.core.repo.FailureStanding.UNCERTAIN,
    )
    // Superati, sessioni sparite e registrazioni mute stanno in cronologia: il segno rosso non li conta.
    assertEquals(2, dev.pampa.pampanotes.ui.jobs.actionableFailureCount(jobs, standings))
    val rows = jobs.map { JobRow(it, it.id, "2026-12-01", standing = standings[it.id]) }
    assertEquals(
      "Lo stesso criterio della pagina Lavori",
      JobsUiState(finished = rows, loading = false).actionable.size,
      dev.pampa.pampanotes.ui.jobs.actionableFailureCount(jobs, standings),
    )
  }

  @Test
  fun session_cloudConfirmation_cannotBeSkippedWhileLoading_andRespectsTheBudget() {
    val loading = dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState()
    assertTrue("Stima in arrivo, servizio cloud: si chiede", transcribeNeedsCloudConfirm(loading, providerIsCloud = true))
    assertFalse("…col tasto spento finche' la stima non c'e'", cloudTranscribeEnabled(loading, providerIsCloud = true))
    assertFalse("Col computer di casa si parte subito", transcribeNeedsCloudConfirm(loading, providerIsCloud = false))
    assertTrue(cloudTranscribeEnabled(loading, providerIsCloud = false))

    fun preflight(provider: String, blocked: String?) = dev.pampa.pampanotes.core.spending.CloudPreflight(
      provider = provider,
      model = "whisper-large-v3-turbo",
      durationMs = 3_600_000L,
      policy = dev.pampa.pampanotes.core.spending.EffectiveCloudPolicy(allowed = true),
      estimate = dev.pampa.pampanotes.core.spending.CostEstimate(minUsd = "0.01", maxUsd = "0.04"),
      totals = SpendingTotals("0", "0", 0, "5.00"),
      blockedReason = blocked,
    )
    val ready = dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState(items = listOf(preflight("groq", null)), loading = false)
    assertTrue(transcribeNeedsCloudConfirm(ready, providerIsCloud = true))
    assertTrue(cloudTranscribeEnabled(ready, providerIsCloud = true))
    val blocked = dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState(items = listOf(preflight("groq", "cloud_budget_exceeded")), loading = false)
    assertTrue(transcribeNeedsCloudConfirm(blocked, providerIsCloud = true))
    assertFalse("Il budget blocca anche «Ritrascrivi»", cloudTranscribeEnabled(blocked, providerIsCloud = true))
    val computer = dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState(items = listOf(preflight("custom", null)), loading = false)
    assertFalse(transcribeNeedsCloudConfirm(computer, providerIsCloud = false))
    assertTrue(cloudTranscribeEnabled(computer, providerIsCloud = false))
    val failed = dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState(loading = false, failed = true)
    assertTrue("Stima non riuscita nel cloud: si chiede lo stesso", transcribeNeedsCloudConfirm(failed, providerIsCloud = true))
  }

  @Test
  fun onboarding_cloudKeyDraftBelongsToItsProvider_andOnlyToTheCloudChoice() {
    fun drafts(
      choice: TranscriberChoice,
      provider: TranscriptionProviderId,
      keys: Map<TranscriptionProviderId, String>,
      url: String = "",
      token: String = "",
      linked: Boolean = false,
    ) = onboardingDrafts(
      choice = choice, endpointLinked = linked, endpointUrl = url, endpointRemoteUrl = "", endpointToken = token,
      savedEndpointUrl = "", savedEndpointRemoteUrl = "", cloudProvider = provider, cloudKeys = keys,
    )
    val openRouterOnly = mapOf(TranscriptionProviderId.OPENROUTER to "sk-or-test")
    // Scritta per OpenRouter, poi passato a Groq: la chiave non diventa mai quella di Groq.
    assertNull(drafts(TranscriberChoice.CLOUD, TranscriptionProviderId.GROQ, openRouterOnly).cloudKey)
    assertEquals(
      CloudKeyDraft(TranscriptionProviderId.OPENROUTER, "sk-or-test"),
      drafts(TranscriberChoice.CLOUD, TranscriptionProviderId.OPENROUTER, openRouterOnly).cloudKey,
    )
    // Con «Computer» o «Dopo» nessuna chiave si salva, e il computer di casa non ha una chiave.
    assertNull(drafts(TranscriberChoice.COMPUTER, TranscriptionProviderId.OPENROUTER, openRouterOnly).cloudKey)
    assertNull(drafts(TranscriberChoice.LATER, TranscriptionProviderId.OPENROUTER, openRouterOnly).cloudKey)
    assertNull(drafts(TranscriberChoice.CLOUD, TranscriptionProviderId.CUSTOM, mapOf(TranscriptionProviderId.CUSTOM to "x")).cloudKey)
    assertNull(drafts(TranscriberChoice.CLOUD, TranscriptionProviderId.GROQ, mapOf(TranscriptionProviderId.GROQ to "  ")).cloudKey)
    // Il computer solo con «Computer», solo se non e' gia' collegato e se qualcosa e' cambiato.
    assertEquals(
      EndpointDraft("192.168.1.10:8765", "", "tok"),
      drafts(TranscriberChoice.COMPUTER, TranscriptionProviderId.GROQ, emptyMap(), url = "192.168.1.10:8765", token = "tok").endpoint,
    )
    assertNull(drafts(TranscriberChoice.COMPUTER, TranscriptionProviderId.GROQ, emptyMap(), url = "x", linked = true).endpoint)
    assertNull(drafts(TranscriberChoice.LATER, TranscriptionProviderId.GROQ, emptyMap(), url = "x").endpoint)
    assertTrue(drafts(TranscriberChoice.COMPUTER, TranscriptionProviderId.GROQ, emptyMap()).isEmpty)
    // I segreti non finiscono in un log.
    assertFalse(CloudKeyDraft(TranscriptionProviderId.GROQ, "gsk_secret").toString().contains("gsk_secret"))
    assertFalse(EndpointDraft("u", "", "tok_secret").toString().contains("tok_secret"))
  }

  @Test
  fun onboarding_laterWithoutAComputer_leavesNoOrphanCustomProvider() {
    val custom = TranscriptionProviderId.CUSTOM
    assertEquals(custom, providerForChoice(TranscriberChoice.COMPUTER, TranscriptionProviderId.GROQ, hasEndpoint = false, beforeComputer = null))
    assertNull(providerForChoice(TranscriberChoice.COMPUTER, custom, hasEndpoint = false, beforeComputer = null))
    // «Computer» e poi «Dopo» senza nessun indirizzo: si torna al servizio di prima (o a Groq), mai un CUSTOM orfano.
    assertEquals(
      TranscriptionProviderId.MISTRAL,
      providerForChoice(TranscriberChoice.LATER, custom, hasEndpoint = false, beforeComputer = TranscriptionProviderId.MISTRAL),
    )
    assertEquals(TranscriptionProviderId.GROQ, providerForChoice(TranscriberChoice.LATER, custom, hasEndpoint = false, beforeComputer = null))
    // Con un computer collegato «Dopo» non tocca niente.
    assertNull(providerForChoice(TranscriberChoice.LATER, custom, hasEndpoint = true, beforeComputer = null))
    assertNull(providerForChoice(TranscriberChoice.LATER, TranscriptionProviderId.OPENROUTER, hasEndpoint = false, beforeComputer = null))
    assertEquals(
      TranscriptionProviderId.OPENROUTER,
      providerForChoice(TranscriberChoice.CLOUD, custom, hasEndpoint = true, beforeComputer = TranscriptionProviderId.OPENROUTER),
    )
    assertNull(providerForChoice(TranscriberChoice.CLOUD, TranscriptionProviderId.MISTRAL, hasEndpoint = false, beforeComputer = null))
  }

  @Test
  fun onboardingFrame_installIsAnOverlay_theWelcomeStaysMounted_andBackClosesIt() {
    var showInstall by mutableStateOf(false)
    var disposed = 0
    val instances = HashSet<Any>()
    var backDispatcher: androidx.activity.OnBackPressedDispatcher? = null
    rule.setContent {
      backDispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
      Root {
        OnboardingFrame(
          showInstall = showInstall,
          onCloseInstall = { showInstall = false },
          welcome = {
            // Sta per il pager del benvenuto: se lo strato lo smontasse, ricomincerebbe dal primo passo.
            instances += androidx.compose.runtime.remember { Any() }
            androidx.compose.runtime.DisposableEffect(Unit) { onDispose { disposed++ } }
            Text("Chi trascrive")
          },
          install = { Text("Installa sul tuo computer") },
        )
      }
    }
    rule.waitForIdle()
    showInstall = true
    rule.waitForIdle()
    rule.onNodeWithTag(OnboardingTags.INSTALL).assertExists()
    assertEquals("Aprire l'installazione non smonta il benvenuto (ne' salva a meta' i campi)", 0, disposed)
    rule.runOnIdle { backDispatcher!!.onBackPressed() }
    rule.waitForIdle()
    assertFalse("Indietro chiude solo lo strato", showInstall)
    assertEquals(0, rule.onAllNodesWithTag(OnboardingTags.INSTALL).fetchSemanticsNodes().size)
    rule.onNodeWithText("Chi trascrive").assertExists()
    assertEquals(0, disposed)
    assertEquals("Sempre lo stesso benvenuto, alla stessa pagina", 1, instances.size)
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  @Test
  fun shortcuts_waitForTheUnlockedApp_andForTheCaptureOverlayToClose() = kotlinx.coroutines.test.runTest {
    assertEquals(IntentGate.UNLOCKED_NO_CAPTURE, intentGateOf(IntentOutcome.Shortcut(ShortcutAction.IMPORT)))
    assertEquals(IntentGate.UNLOCKED, intentGateOf(IntentOutcome.Import))
    assertEquals(IntentGate.UNLOCKED, intentGateOf(IntentOutcome.OpenNote("n1")))
    assertEquals(IntentGate.UNLOCKED, intentGateOf(IntentOutcome.None))
    assertEquals(IntentGate.NONE, intentGateOf(IntentOutcome.LinkPending))

    val lock = kotlinx.coroutines.flow.MutableStateFlow<FluidAppLockState>(FluidAppLockState.Locked)
    val capture = kotlinx.coroutines.flow.MutableStateFlow(true)
    var passed = false
    launch {
      awaitIntentGate(IntentGate.UNLOCKED_NO_CAPTURE, lock, capture)
      passed = true
    }
    runCurrent()
    assertFalse("Col blocco attivo il selettore di sistema non si apre", passed)
    lock.value = FluidAppLockState.Unlocked
    runCurrent()
    assertFalse("Con un'annotazione aperta la scorciatoia aspetta", passed)
    lock.value = FluidAppLockState.Locked
    capture.value = false
    runCurrent()
    assertFalse("Chiusa l'annotazione, l'app si e' bloccata intanto: si aspetta ancora", passed)
    lock.value = FluidAppLockState.Unlocked
    runCurrent()
    assertTrue(passed)

    // Una conferma di link non aspetta niente; senza blocco, un deep link non guarda le catture.
    awaitIntentGate(IntentGate.NONE, kotlinx.coroutines.flow.MutableStateFlow(FluidAppLockState.Locked), capture)
    awaitIntentGate(IntentGate.UNLOCKED, null, kotlinx.coroutines.flow.MutableStateFlow(true))
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  @Test
  fun onboarding_saveDrafts_writesOnlyTheChosenProvider_andReportsKeystoreFailures() = kotlinx.coroutines.test.runTest {
    kotlinx.coroutines.Dispatchers.setMain(kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    try {
      val engineStore = mockk<dev.antigravity.fluidengine.storage.EngineSettingsStore>(relaxed = true)
      every { engineStore.settings } returns flowOf(EngineSettings())
      every { engineStore.appearanceOrigin } returns flowOf(null)
      every { engineStore.lastKnown() } returns EngineSettings()
      val settingsStore = mockk<dev.pampa.pampanotes.core.settings.PampaSettingsStore>(relaxed = true)
      every { settingsStore.settings } returns flowOf(dev.pampa.pampanotes.core.settings.PampaSettings())
      coEvery { settingsStore.current() } returns dev.pampa.pampanotes.core.settings.PampaSettings()
      val keys = mockk<dev.antigravity.fluidengine.ai.keys.AiKeyStore>(relaxed = true)
      every { keys.states } returns flowOf(emptyMap())
      coEvery { keys.key(any()) } returns null
      coEvery { keys.currentStates() } returns emptyMap()
      val creds = mockk<dev.pampa.pampanotes.core.transcription.CloudCredentials>(relaxed = true)
      every { creds.changes } returns kotlinx.coroutines.flow.MutableStateFlow(0L)
      coEvery { creds.key(any()) } returns null
      coEvery { creds.saveMistral(any()) } throws dev.antigravity.fluidengine.vault.VaultException.Unavailable(
        dev.antigravity.fluidengine.vault.VaultUnavailability.KeystoreError,
      )
      val vm = dev.pampa.pampanotes.ui.settings.SettingsViewModel(
        engineSettingsStore = engineStore,
        settingsStore = settingsStore,
        keys = keys,
        aiSettings = mockk(relaxed = true),
        http = mockk(relaxed = true),
        resolver = mockk(relaxed = true),
        scheduler = mockk(relaxed = true),
        computerAuth = mockk(relaxed = true),
        companionApi = mockk(relaxed = true),
        transcription = mockk(relaxed = true),
        cloudCredentials = creds,
        alignment = mockk(relaxed = true),
        appLock = mockk(relaxed = true),
        recordingsLock = mockk(relaxed = true),
      )

      // Il Keystore non risponde: l'esito e' «non salvato», e la riga di Mistral lo dice. Niente finisce in Groq.
      var mistralSaved: Boolean? = null
      vm.saveOnboardingDrafts(OnboardingDrafts(cloudKey = CloudKeyDraft(TranscriptionProviderId.MISTRAL, "mistral-test"))) {
        mistralSaved = it
      }
      advanceUntilIdle()
      assertEquals(false, mistralSaved)
      assertEquals(
        dev.pampa.pampanotes.ui.settings.CheckState.Failed("vault_unavailable"),
        vm.services.value.mistralCheck,
      )
      coVerify(exactly = 0) { keys.set(dev.antigravity.fluidengine.ai.provider.ProviderId.GROQ, any()) }

      // La chiave di OpenRouter va a OpenRouter, e solo li'.
      var openRouterSaved: Boolean? = null
      vm.saveOnboardingDrafts(OnboardingDrafts(cloudKey = CloudKeyDraft(TranscriptionProviderId.OPENROUTER, "sk-or-test"))) {
        openRouterSaved = it
      }
      advanceUntilIdle()
      assertEquals(true, openRouterSaved)
      coVerify(exactly = 1) { keys.set(dev.antigravity.fluidengine.ai.provider.ProviderId.OPENROUTER, "sk-or-test") }
      coVerify(exactly = 0) { keys.set(dev.antigravity.fluidengine.ai.provider.ProviderId.GROQ, any()) }
    } finally {
      kotlinx.coroutines.Dispatchers.resetMain()
    }
  }
}
