package dev.pampa.pampanotes.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dev.antigravity.fluidengine.diagnostics.FluidDiagnostics
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsConfig
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsConsent
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsDataPage
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsLicenses
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsTags
import dev.antigravity.fluidengine.feedback.FluidFeedbackConfig
import dev.antigravity.fluidengine.feedback.FluidFeedbackGitHub
import dev.antigravity.fluidengine.feedback.FluidFeedbackHost
import dev.antigravity.fluidengine.feedback.FluidFeedbackRow
import dev.antigravity.fluidengine.feedback.FluidFeedbackTags
import dev.antigravity.fluidengine.feedback.rememberFluidFeedbackState
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.playback.FluidPlaybackController
import dev.antigravity.fluidengine.playback.FluidPlaybackLicenses
import dev.antigravity.fluidengine.revisions.FluidVersionChoiceTags
import dev.antigravity.fluidengine.revisions.FluidVersionDecision
import dev.antigravity.fluidengine.transcript.FluidTranscript
import dev.antigravity.fluidengine.transcript.FluidTranscriptSeek
import dev.antigravity.fluidengine.ui.fluid.FluidEngineLicenses
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLabels
import dev.antigravity.fluidengine.ui.fluid.LocalFluidLanguage
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.AudioPartEntity
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.db.SessionWithParts
import dev.pampa.pampanotes.core.settings.LastListened
import dev.pampa.pampanotes.core.transcription.RawWord
import dev.pampa.pampanotes.core.transcription.WordTimings
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.repo.SessionRepository
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.player.PlayablePart
import dev.pampa.pampanotes.player.PlaybackCoordinator
import dev.pampa.pampanotes.player.SessionPlayer
import dev.pampa.pampanotes.player.decodePartMediaId
import dev.pampa.pampanotes.player.encodePartMediaId
import dev.pampa.pampanotes.ui.editor.EditorConflict
import dev.pampa.pampanotes.ui.editor.EditorScreen
import dev.pampa.pampanotes.ui.editor.noteRevisionToken
import dev.pampa.pampanotes.ui.session.ParagraphCard
import dev.pampa.pampanotes.ui.session.ScrollFollower
import dev.pampa.pampanotes.ui.session.SleepTimerSheet
import dev.pampa.pampanotes.ui.session.VoiceLabel
import dev.pampa.pampanotes.ui.session.paragraphsOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import dev.pampa.pampanotes.ui.settings.DiagnosticsSectionRoute
import dev.pampa.pampanotes.ui.settings.LocalDiagnosticsSettingsGroup
import dev.pampa.pampanotes.ui.settings.PampaLicenses
import dev.pampa.pampanotes.ui.settings.rememberLocalDiagnosticsLabels
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h780dp-xhdpi")
class Fase2CoreModulesTest {

  @get:Rule
  val rule = createComposeRule()

  // -----------------------------------------------------------------------------------------------
  // 1. engine-transcript: parole misurate vs fallback legacy a frase + indice leggero
  // -----------------------------------------------------------------------------------------------

  @Test
  fun transcriptParagraph_wordTimestampsWinOverSegmentStart() {
    val encodedWords = WordTimings.encode(
      listOf(
        RawWord(startMs = 1_000L, endMs = 1_500L, text = "Ciao"),
        RawWord(startMs = 1_600L, endMs = 2_500L, text = "mondo"),
        RawWord(startMs = 2_600L, endMs = 3_800L, text = "fluido"),
      ),
      originMs = 1_000L,
    )
    val segment = SegmentEntity(
      id = 1L,
      transcriptId = "t1",
      partId = "p1",
      indexInPart = 0,
      partStartMs = 1_000L,
      partEndMs = 4_000L,
      sessionStartMs = 1_000L,
      sessionEndMs = 4_000L,
      text = "Ciao mondo fluido",
      wordsJson = encodedWords,
      wordsEstimated = false,
    )
    val paragraph = paragraphsOf(listOf(segment)).single()
    val fluidParagraph = paragraph.fluid
    val headerTranscript = FluidTranscript(listOf(paragraph.fluidHeader))

    // Indici nel testo "Ciao mondo fluido": "Ciao"=0..4, "mondo"=5..10, "fluido"=11..17
    assertEquals(1_000L, FluidTranscriptSeek.target(fluidParagraph, 1))
    assertEquals(1_600L, FluidTranscriptSeek.target(fluidParagraph, 6))
    assertEquals(2_600L, FluidTranscriptSeek.target(fluidParagraph, 12))
    assertEquals(1_000L, FluidTranscriptSeek.paragraphStart(fluidParagraph))

    // L'indice globale non decodifica le parole, ma trova comunque il paragrafo in O(log N).
    assertTrue(paragraph.fluidHeader.words.isEmpty())
    assertEquals(-1, headerTranscript.paragraphAt(500L))
    assertEquals(0, headerTranscript.paragraphAt(1_700L))
    assertEquals(5, paragraph.spokenOffsetAt(1_700L))
    assertEquals(11, paragraph.spokenOffsetAt(2_700L))
  }

  @Test
  fun transcriptParagraph_legacyNullWordsJson_fallsBackToSegmentStartDirectly() {
    val seg1 = SegmentEntity(
      id = 1L,
      transcriptId = "t1",
      partId = "p1",
      indexInPart = 0,
      partStartMs = 1_000L,
      partEndMs = 2_000L,
      sessionStartMs = 1_000L,
      sessionEndMs = 2_000L,
      text = "Prima frase lunga.",
      wordsJson = null,
      wordsEstimated = true,
    )
    val seg2 = SegmentEntity(
      id = 2L,
      transcriptId = "t1",
      partId = "p1",
      indexInPart = 1,
      partStartMs = 2_200L,
      partEndMs = 6_000L,
      sessionStartMs = 2_200L,
      sessionEndMs = 6_000L,
      text = "Seconda frase molto lunga.",
      wordsJson = null,
      wordsEstimated = true,
    )
    val paragraph = paragraphsOf(listOf(seg1, seg2)).single()
    // Verifica direttamente `paragraph.fluid` (senza spogliare nulla!): i tempi stimati non entrano nel seek.
    assertTrue(paragraph.fluid.words.isEmpty())
    assertTrue(paragraph.words.isNotEmpty()) // l'evidenziazione visiva continua ad avere le stime

    val laterWordInSeg2 = paragraph.text.indexOf("lunga.", startIndex = paragraph.text.indexOf("Seconda"))
    assertEquals(2_200L, FluidTranscriptSeek.target(paragraph.fluid, laterWordInSeg2 + 1))
    assertEquals(1_000L, FluidTranscriptSeek.paragraphStart(paragraph.fluid))
  }

  @Test
  fun transcriptParagraph_mismatchedRecognizerWordCount_fallsBackToSegmentStart() {
    // Il riconoscitore ha 2 parole mentre il testo ha 1 token («dell'idealismo»): NON deve interpolare.
    val encodedWords = WordTimings.encode(
      listOf(
        RawWord(startMs = 1_000L, endMs = 1_500L, text = "dell'"),
        RawWord(startMs = 2_500L, endMs = 3_900L, text = "idealismo"),
      ),
      originMs = 1_000L,
    )
    val segment = SegmentEntity(
      id = 1L,
      transcriptId = "t1",
      partId = "p1",
      indexInPart = 0,
      partStartMs = 1_000L,
      partEndMs = 4_000L,
      sessionStartMs = 1_000L,
      sessionEndMs = 4_000L,
      text = "dell'idealismo",
      wordsJson = encodedWords,
      wordsEstimated = false,
    )
    val paragraph = paragraphsOf(listOf(segment)).single()
    assertTrue(paragraph.fluid.words.isEmpty())
    assertEquals(1_000L, FluidTranscriptSeek.target(paragraph.fluid, 10))
  }

  @Test
  fun paragraphCard_mergesIntoSingleTalkBackStopWithCustomVoiceRenameAction() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val renameActionLabel = context.getString(R.string.session_voice_rename_action)
    val segment = SegmentEntity(
      id = 1L,
      transcriptId = "t1",
      partId = "p1",
      indexInPart = 0,
      partStartMs = 5_000L,
      partEndMs = 9_000L,
      sessionStartMs = 5_000L,
      sessionEndMs = 9_000L,
      text = "Questa e' una frase di prova.",
      wordsJson = null,
      wordsEstimated = true,
      speaker = "SPEAKER_01",
    )
    val paragraph = paragraphsOf(listOf(segment)).single()
    var renamedVoice: VoiceLabel? = null
    var soughtMs: Long? = null

    rule.setContent {
      TestFluidRoot {
        ParagraphCard(
          paragraph = paragraph,
          voice = VoiceLabel(key = "SPEAKER_01", number = 1, name = "Prof. Rossi"),
          isActive = true,
          positionMs = { 5_500L },
          onSeek = { soughtMs = it },
          onVoiceClick = { v, _ -> renamedVoice = v },
        )
      }
    }

    // Esattamente UN nodo TalkBack cliccabile per l'intero paragrafo (con azione custom per rinominare la voce).
    val clickableNodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
    assertEquals(1, clickableNodes.size)
    val node = clickableNodes.single()
    val mergedText = node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }
    assertTrue(mergedText.contains("Questa e' una frase di prova."))

    val custom = node.config.getOrNull(SemanticsActions.CustomActions).orEmpty()
    val rename = custom.firstOrNull { it.label == renameActionLabel }
    assertNotNull("Deve esporre l'azione TalkBack '$renameActionLabel'", rename)
    rename!!.action()
    assertEquals("Prof. Rossi", renamedVoice?.name)

    node.config[SemanticsActions.OnClick].action?.invoke()
    assertEquals(5_000L, soughtMs)
  }

  @Test
  fun scrollFollower_staysStillOnRefinedTabAndWhenSearchIsOpen() {
    val segs = (0 until 5).map { i ->
      SegmentEntity(
        id = i.toLong() + 1L,
        transcriptId = "t1",
        partId = "p1",
        indexInPart = i,
        partStartMs = i * 5_000L,
        partEndMs = i * 5_000L + 2_000L,
        sessionStartMs = i * 5_000L,
        sessionEndMs = i * 5_000L + 2_000L,
        text = "Paragrafo numero $i",
        wordsJson = null,
        wordsEstimated = true,
      )
    }
    val paragraphs = paragraphsOf(segs)
    val transcript = FluidTranscript(paragraphs.map { it.fluidHeader })
    var positionMs by mutableLongStateOf(0L)
    var rawShown by mutableStateOf(false)
    var searchOpen by mutableStateOf(false)
    lateinit var listState: LazyListState

    rule.setContent {
      TestFluidRoot {
        listState = rememberLazyListState()
        ScrollFollower(
          listState = listState,
          following = true,
          playing = true,
          rawParagraphsShown = rawShown,
          cloudRaw = false,
          searchOpen = searchOpen,
          transcript = transcript,
          spokenOffsetOf = { idx, pos -> paragraphs.getOrNull(idx)?.spokenOffsetAt(pos) ?: -1 },
          positionMs = { positionMs },
          targetIndex = -1,
          layouts = emptyMap(),
          followRequest = 0,
          onUserScrolled = {},
        )
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
          items(20, key = { "refined-$it" }) { idx ->
            Text("Blocco raffinato $idx", modifier = Modifier.fillMaxWidth().height(120.dp))
          }
        }
      }
    }

    // Scheda raffinata aperta mentre l'audio avanza: NON deve mai trascinare la lista in fondo!
    positionMs = 10_000L
    rule.waitForIdle()
    positionMs = 20_000L
    rule.waitForIdle()
    assertEquals(0, listState.firstVisibleItemIndex)

    // Anche con rawShown = true, se la ricerca e' aperta il follower resta fermo.
    rawShown = true
    searchOpen = true
    positionMs = 15_000L
    rule.waitForIdle()
    assertEquals(0, listState.firstVisibleItemIndex)
  }

  @OptIn(UnstableApi::class)
  @Test
  fun playbackCoordinator_invalidatesQueueBeforeDeletingSessionsOrAudioFiles() = runBlocking {
    val fake = FakeMedia3Player()
    val controller = FluidPlaybackController.forTesting(fake)
    val sessionRepo = mockk<SessionRepository>(relaxed = true)
    val settingsStore = mockk<PampaSettingsStore>(relaxed = true)
    val inUse = FilesInUse()
    every { sessionRepo.observe(any()) } returns emptyFlow()

    val coordinator = PlaybackCoordinator.forTesting(sessionRepo, settingsStore, inUse, controller)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = SessionPlayer(scope, sessionId = "s-live", coordinator = coordinator)
    player.load(listOf(PlayablePart("p1", File("/tmp/live_rec.m4a"), durationMs = 30_000L)), title = "Live")
    player.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, fake.mediaItemCount)
    assertTrue(player.state.value.playing)

    // Cancellazione da percorso esterno (es. cancellazione nota/cartella via file audio): ferma e svuota subito.
    coordinator.invalidateAudioFiles(setOf("live_rec.m4a"))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(0, fake.mediaItemCount)
    assertFalse(fake.playWhenReady)
    assertFalse(player.state.value.playing)

    player.release()
    scope.cancel()
  }

  // -----------------------------------------------------------------------------------------------
  // 2. engine-playback: ownership, no-clobber su pausa/focus-loss, reorder, stop->seek, retry
  // -----------------------------------------------------------------------------------------------

  @Test
  fun mediaIdEncoding_avoidsPrefixCollisionForImportedIdsWithColons() {
    val a = encodePartMediaId("lecture", "p1")
    val b = encodePartMediaId("lecture:morning", "p1")
    assertEquals("lecture" to "p1", decodePartMediaId(a))
    assertEquals("lecture:morning" to "p1", decodePartMediaId(b))
    assertFalse(decodePartMediaId(b)?.first == "lecture")
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_browsingNeverClobbersEmptyOrPausedOrSuppressedOtherSession() {
    val fake = FakeMedia3Player()
    val controllerA = FluidPlaybackController.forTesting(fake)
    val scopeA = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val playerA = SessionPlayer.forTesting(scopeA, sessionId = "lecture:morning", controller = controllerA)

    val partA1 = PlayablePart("p1", File("/tmp/a1.m4a"), durationMs = 30_000L)
    val partA2 = PlayablePart("p2", File("/tmp/a2.m4a"), durationMs = 40_000L)
    playerA.load(listOf(partA1, partA2), title = "Lezione 1", subtitle = "Analisi")
    shadowOf(Looper.getMainLooper()).idle()

    // Solo aprire la pagina NON deve caricare il servizio ne' pubblicare notifiche.
    assertEquals(0, fake.mediaItemCount)
    assertEquals(70_000L, playerA.state.value.durationMs)
    assertTrue(playerA.state.value.ready)

    // Interazione esplicita (seek + play) prende il servizio.
    playerA.seekTo(45_000L)
    playerA.setSpeed(1.5f)
    playerA.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(2, fake.mediaItemCount)
    assertEquals(1, fake.currentMediaItemIndex)
    assertEquals(15_000L, fake.currentPosition)
    assertTrue(playerA.state.value.playing)

    // Metti in pausa A (o simula una telefonata con suppressionReason) e apri B con prefisso simile ("lecture").
    playerA.pause()
    shadowOf(Looper.getMainLooper()).idle()
    assertFalse(playerA.state.value.playing)

    val controllerB = FluidPlaybackController.forTesting(fake)
    val scopeB = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val playerB = SessionPlayer.forTesting(scopeB, sessionId = "lecture", controller = controllerB)
    val partB = PlayablePart("b1", File("/tmp/b1.m4a"), durationMs = 20_000L)
    playerB.load(listOf(partB), title = "Lezione 2", subtitle = "Fisica")
    shadowOf(Looper.getMainLooper()).idle()

    // La coda in pausa di "lecture:morning" resta intatta, non viene sovrascritta da "lecture".
    assertEquals(encodePartMediaId("lecture:morning", "p1"), fake.getMediaItemAt(0).mediaId)
    assertFalse(playerB.state.value.playing)
    assertEquals(20_000L, playerB.state.value.durationMs)

    // Toccando Play su B, B prende il servizio con la PROPRIA velocita' (1.0x, non 1.5x di A!).
    playerB.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(encodePartMediaId("lecture", "b1"), fake.getMediaItemAt(0).mediaId)
    assertTrue(playerB.state.value.playing)
    assertEquals(1.0f, fake.playbackParameters.speed, 0.001f)

    playerA.release()
    playerB.release()
    scopeA.cancel()
    scopeB.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_seekAfterStopStaysPausedEvenWhenPlayerRetainsPlayWhenReadyOnStop() {
    val fake = FakeMedia3Player()
    val controller = FluidPlaybackController.forTesting(fake)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = SessionPlayer.forTesting(scope, sessionId = "s1", controller = controller)

    player.load(listOf(PlayablePart("p1", File("/tmp/p1.m4a"), durationMs = 60_000L)), title = "Lezione")
    player.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(player.state.value.playing)

    player.stop()
    shadowOf(Looper.getMainLooper()).idle()
    assertFalse(player.state.value.playing)
    assertFalse(fake.playWhenReady)
    assertEquals(Player.STATE_IDLE, fake.playbackState)

    // Toccando un punto del testo dopo Stop, il lettore si prepara e si sposta MA non riparte da solo.
    player.seekTo(25_000L)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(25_000L, player.state.value.positionMs)
    assertFalse(player.state.value.playing)
    assertFalse(fake.playWhenReady)

    player.release()
    scope.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_reorderPartsWhilePlayingPreservesActivePartAndOffset() {
    val fake = FakeMedia3Player()
    val controller = FluidPlaybackController.forTesting(fake)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = SessionPlayer.forTesting(scope, sessionId = "s1", controller = controller)

    val partA = PlayablePart("a", File("/tmp/a.m4a"), durationMs = 60_000L)
    val partB = PlayablePart("b", File("/tmp/b.m4a"), durationMs = 30_000L)
    player.load(listOf(partA, partB), title = "Lezione")
    // Va al minuto 1:10 della sessione = 10 s dentro la parte B (indice 1).
    player.seekTo(70_000L)
    player.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, fake.currentMediaItemIndex)
    assertEquals(10_000L, fake.currentPosition)

    // Riordina [B, A]: deve rimanere su B a 10 s (ora indice 0, posizione sessione 10 s), non saltare in A!
    player.load(listOf(partB, partA), title = "Lezione")
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(0, fake.currentMediaItemIndex)
    assertEquals(encodePartMediaId("s1", "b"), fake.currentMediaItem?.mediaId)
    assertEquals(10_000L, fake.currentPosition)
    assertEquals(10_000L, player.state.value.positionMs)
    assertTrue(player.state.value.playing)

    player.release()
    scope.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_endOfPartPauseAdvancesToNextPartOnPlay() {
    val fake = FakeMedia3Player()
    val controller = FluidPlaybackController.forTesting(fake)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = SessionPlayer.forTesting(scope, sessionId = "s1", controller = controller)

    val p1 = PlayablePart("p1", File("/tmp/p1.m4a"), durationMs = 30_000L)
    val p2 = PlayablePart("p2", File("/tmp/p2.m4a"), durationMs = 40_000L)
    player.load(listOf(p1, p2), title = "Lezione")
    player.play()
    shadowOf(Looper.getMainLooper()).idle()

    // Simula la pausa automatica di Media3 alla fine della parte 1 con `pauseAtEndOfMediaItems`.
    fake.simulateEndOfMediaItemPause(positionMs = 30_000L)
    shadowOf(Looper.getMainLooper()).idle()
    assertFalse(player.state.value.playing)
    assertEquals(0, fake.currentMediaItemIndex)

    // Ripremere Play deve avanzare alla parte 2 (indice 1, 0 ms), non ripetere la parte 1!
    player.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, fake.currentMediaItemIndex)
    assertEquals(0L, fake.currentPosition)
    assertTrue(player.state.value.playing)

    player.release()
    scope.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_failedInitialConnectPublishesErrorAndRetriesOnPlay() {
    val fake = FakeMedia3Player()
    var attempts = 0
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = SessionPlayer.forTestingConnector(scope, sessionId = "s1") {
      attempts++
      if (attempts == 1) null else FluidPlaybackController.forTesting(fake)
    }

    player.load(listOf(PlayablePart("p1", File("/tmp/p1.m4a"), durationMs = 20_000L)), title = "Lezione")
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(1, attempts)
    assertTrue(player.state.value.error)
    assertFalse(player.state.value.ready)

    // Il successivo tocco su Play ritenta la connessione e avvia la riproduzione.
    player.play()
    shadowOf(Looper.getMainLooper()).idle()

    assertEquals(2, attempts)
    assertFalse(player.state.value.error)
    assertTrue(player.state.value.playing)

    player.release()
    scope.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_resumeFromDoesNotRestartAlreadyPlayingSessionPast95Percent() {
    val fake = FakeMedia3Player()
    val controller = FluidPlaybackController.forTesting(fake)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = SessionPlayer.forTesting(scope, sessionId = "s1", controller = controller)

    player.load(listOf(PlayablePart("p1", File("/tmp/p1.m4a"), durationMs = 30_000L)), title = "Lezione")
    player.seekTo(29_000L) // >95%: LastListened.finished sarebbe true!
    player.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(player.state.value.playing)
    assertEquals(29_000L, fake.currentPosition)

    // `resumeFrom` con `fallbackFinished = true` mentre la sessione sta gia' suonando NON deve riportarla a 0.
    player.resumeFrom(fallbackPositionMs = null, fallbackFinished = true)
    shadowOf(Looper.getMainLooper()).idle()
    assertTrue(player.state.value.playing)
    assertEquals(29_000L, fake.currentPosition)

    player.release()
    scope.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_sleepTimerArmedBeforePlaySurvivesTakeoverAndPrimePositionIsLazy() {
    val fake = FakeMedia3Player()
    val controllerA = FluidPlaybackController.forTesting(fake)
    val scopeA = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val playerA = SessionPlayer.forTesting(scopeA, sessionId = "sA", controller = controllerA)
    playerA.load(listOf(PlayablePart("a1", File("/tmp/a1.m4a"), durationMs = 30_000L)), title = "A")
    playerA.play()
    playerA.pause()
    shadowOf(Looper.getMainLooper()).idle()

    var setMinutesCount = 0
    var cancelCount = 0
    val controllerB = FluidPlaybackController.forTesting(fake)
    val scopeB = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val playerB = SessionPlayer.forTesting(
      scope = scopeB,
      sessionId = "sB",
      controller = controllerB,
      dispatchSleepMinutes = { _, _ -> setMinutesCount++ },
      dispatchCancelSleep = { cancelCount++ },
    )
    playerB.load(listOf(PlayablePart("b1", File("/tmp/b1.m4a"), durationMs = 30_000L)), title = "B")
    shadowOf(Looper.getMainLooper()).idle()

    // `primePosition` (apertura da ricerca/statistiche) aggiorna la posizione locale SENZA sostituire la coda di A.
    playerB.primePosition(12_000L)
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(encodePartMediaId("sA", "a1"), fake.getMediaItemAt(0).mediaId)
    assertEquals(12_000L, playerB.state.value.positionMs)

    // Imposta il timer su B prima di premere Play, poi premi Play: B subentra a 12 s senza annullare il timer!
    playerB.setSleepTimer(30)
    playerB.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(encodePartMediaId("sB", "b1"), fake.getMediaItemAt(0).mediaId)
    assertEquals(12_000L, fake.currentPosition)
    assertEquals(1, setMinutesCount)
    assertEquals(0, cancelCount)

    playerA.release()
    playerB.release()
    scopeA.cancel()
    scopeB.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun playbackCoordinator_backgroundReorderResolvesLastListenedByPartId() {
    val fake = FakeMedia3Player()
    val controller = FluidPlaybackController.forTesting(fake)
    val session = SessionEntity(
      id = "s1", noteId = "n1", title = "Lezione", date = "2026-12-08",
      position = 0, createdAt = 1L, updatedAt = 1L,
    )
    val part1 = AudioPartEntity(
      id = "p1", sessionId = "s1", position = 0, fileName = "p1.m4a",
      originalName = "p1.m4a", mime = "audio/mp4", sizeBytes = 100L,
      durationMs = 30_000L, sha256 = "h1", createdAt = 1L,
    )
    val part2 = AudioPartEntity(
      id = "p2", sessionId = "s1", position = 1, fileName = "p2.m4a",
      originalName = "p2.m4a", mime = "audio/mp4", sizeBytes = 100L,
      durationMs = 40_000L, sha256 = "h2", createdAt = 1L,
    )
    val roomFlow = MutableStateFlow<SessionWithParts?>(SessionWithParts(session, listOf(part1, part2)))

    val saved = mutableListOf<LastListened>()
    val sessionRepo = mockk<SessionRepository>(relaxed = true)
    every { sessionRepo.observe("s1") } returns roomFlow
    val settingsStore = mockk<PampaSettingsStore>(relaxed = true)
    coEvery { settingsStore.setLastListened(any()) } answers {
      saved += firstArg<LastListened>()
    }
    val inUse = FilesInUse()
    val coordinator = PlaybackCoordinator.forTesting(
      sessionRepository = sessionRepo,
      settingsStore = settingsStore,
      inUse = inUse,
      controller = controller,
    )

    runBlocking { coordinator.acquireController() }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val player = SessionPlayer.forTesting(scope, sessionId = "s1", controller = controller)
    player.load(
      listOf(
        PlayablePart("p1", File("/tmp/p1.m4a"), durationMs = 30_000L),
        PlayablePart("p2", File("/tmp/p2.m4a"), durationMs = 40_000L),
      ),
      title = "Lezione",
    )
    // Avvia su p1 (indice 0 nella coda) a 5_000 ms.
    player.seekTo(5_000L)
    player.play()
    shadowOf(Looper.getMainLooper()).idle()

    // Il sync riordina in Room: adesso p2 (40 s) viene prima di p1 (30 s), mentre la coda viva ha ancora p1 a indice 0!
    roomFlow.value = SessionWithParts(session, listOf(part2.copy(position = 0), part1.copy(position = 1)))
    shadowOf(Looper.getMainLooper()).idle()

    // In pausa, LastListened deve salvare p1 nel nuovo ordine = 40_000 + 5_000 = 45_000 ms (non 5_000!).
    player.pause()
    shadowOf(Looper.getMainLooper()).idle()
    Thread.sleep(100L)

    assertTrue("LastListened non salvato", saved.isNotEmpty())
    assertEquals(45_000L, saved.last().positionMs)

    player.release()
    scope.cancel()
  }

  @OptIn(UnstableApi::class)
  @Test
  fun sessionPlayer_endOfPartDeferredUntilTakeoverAndPrimePositionSurvivesLateConnect() {
    val fake = FakeMedia3Player()
    val controllerA = FluidPlaybackController.forTesting(fake)
    val scopeA = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val playerA = SessionPlayer.forTesting(scopeA, sessionId = "sA", controller = controllerA)
    playerA.load(listOf(PlayablePart("a1", File("/tmp/a1.m4a"), durationMs = 30_000L)), title = "A")
    playerA.seekTo(25_000L)
    playerA.play()
    playerA.pause()
    shadowOf(Looper.getMainLooper()).idle()

    // 1. «Alla fine della parte» scelto su B NON si applica alla coda di A, ma si arma al subentro di B.
    var endOfItemDispatched = 0
    val controllerB = FluidPlaybackController.forTesting(fake)
    val scopeB = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val playerB = SessionPlayer.forTesting(
      scope = scopeB,
      sessionId = "sB",
      controller = controllerB,
      dispatchSleepEndOfItem = { endOfItemDispatched++ },
    )
    playerB.load(listOf(PlayablePart("b1", File("/tmp/b1.m4a"), durationMs = 30_000L)), title = "B")
    shadowOf(Looper.getMainLooper()).idle()
    playerB.sleepAtEndOfItem()
    assertEquals(0, endOfItemDispatched)
    assertTrue(playerB.state.value.sleepAtEndOfItem)

    playerB.play()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(1, endOfItemDispatched)

    // 2. `primePosition` chiamato PRIMA che il controller si connetta vince sulla posizione ripristinata di sB.
    playerB.seekTo(24_000L)
    playerB.pause()
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(24_000L, fake.currentPosition)

    val connectGate = CompletableDeferred<FluidPlaybackController?>()
    val scopeB2 = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val playerB2 = SessionPlayer.forTestingConnector(scopeB2, sessionId = "sB") { connectGate.await() }
    playerB2.load(listOf(PlayablePart("b1", File("/tmp/b1.m4a"), durationMs = 30_000L)), title = "B")
    playerB2.primePosition(9_000L)
    assertEquals(9_000L, playerB2.state.value.positionMs)

    connectGate.complete(FluidPlaybackController.forTesting(fake))
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(9_000L, fake.currentPosition)
    assertEquals(9_000L, playerB2.state.value.positionMs)
    assertFalse(playerB2.state.value.playing)

    playerA.release()
    playerB.release()
    playerB2.release()
    scopeA.cancel()
    scopeB.cancel()
    scopeB2.cancel()
  }

  @Test
  fun sleepTimerSheet_showsCountdownSeparatelyFromPresetsAndGuardsExitAnimation() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val thirtyMinLabel = context.getString(R.string.player_sleep_minutes, 30)
    val endOfPartLabel = context.getString(R.string.player_sleep_end_of_part)
    val activeBannerLabel = context.getString(R.string.player_sleep_active_remaining, 30)
    var visible by mutableStateOf(true)
    var selectedMinutes: Int? = null
    var selectedEnd = false
    var dismissCount = 0

    // Simula un timer da 45 min che ora ha 30 min residui: mostra lo stato attivo ma NON spunta il preset 30 min.
    val activeSleepAt = System.currentTimeMillis() + 30L * 60_000L - 10_000L

    rule.setContent {
      TestFluidRoot {
        SleepTimerSheet(
          visible = visible,
          sleepAtMillis = activeSleepAt,
          sleepAtEndOfItem = false,
          onSelectMinutes = { selectedMinutes = it },
          onSelectEndOfPart = { selectedEnd = true },
          onCancel = {},
          onDismiss = { dismissCount++; visible = false },
        )
      }
    }

    rule.onNodeWithText(activeBannerLabel).assertIsDisplayed()
    rule.onNodeWithText(thirtyMinLabel).assertIsDisplayed().assertIsNotSelected().assertIsEnabled().performClick()
    rule.waitForIdle()
    assertEquals(30, selectedMinutes)
    assertEquals(1, dismissCount)
    assertFalse(visible)

    // Riapri e chiudi con orologio fermo: durante l'uscita le scelte sono disabilitate.
    visible = true
    rule.waitForIdle()
    rule.onNodeWithText(endOfPartLabel).assertIsDisplayed().assertIsEnabled()

    rule.mainClock.autoAdvance = false
    Snapshot.withMutableSnapshot { visible = false }
    rule.mainClock.advanceTimeByFrame()
    rule.waitForIdle()

    rule.onNodeWithText(endOfPartLabel).assertIsNotEnabled()
    assertFalse(selectedEnd)
    assertEquals(1, dismissCount)
  }

  // -----------------------------------------------------------------------------------------------
  // 3. engine-revisions: EditorScreen usa token di revisione e emette FluidVersionDecision
  // -----------------------------------------------------------------------------------------------

  @Test
  fun editorScreen_opensVersionChoiceSheetAndEmitsRevisionTokenDecision() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val resolveButtonLabel = context.getString(R.string.editor_conflict_resolve)
    val mainBody = "Testo modificato su questo dispositivo"
    val mainUpdatedAt = 1_700_000_200_000L
    val mainToken = noteRevisionToken("note-1", mainUpdatedAt, mainBody)
    val conflict = EditorConflict(
      conflictNoteId = "conflict-1",
      title = "Appunti (conflitto — Tablet, 12/03 10:00)",
      otherBody = "Testo arrivato dal tablet",
      otherUpdatedAt = 1_700_000_100_000L,
      currentUpdatedAt = mainUpdatedAt,
    )
    var decision: FluidVersionDecision? = null

    rule.setContent {
      TestFluidRoot {
        EditorScreen(
          noteId = "note-1",
          title = "Appunti di analisi",
          body = mainBody,
          updatedAt = mainUpdatedAt,
          currentRevisionToken = mainToken,
          saving = false,
          conflictTitle = conflict.title,
          conflicts = listOf(conflict),
          onTitleChange = {},
          onBodyChange = {},
          onResolveConflict = { chosen, done ->
            decision = chosen
            done()
          },
          onDone = {},
        )
      }
    }

    rule.onNodeWithText(resolveButtonLabel).assertIsDisplayed().performClick()
    rule.waitForIdle()

    rule.onNodeWithTag(FluidVersionChoiceTags.Pane).assertIsDisplayed()
    rule.onNodeWithTag(FluidVersionChoiceTags.Keep).assertIsNotEnabled()

    // Scegli l'altra versione (identificata dal suo token di revisione) e conferma.
    rule.onNodeWithTag(FluidVersionChoiceTags.card(conflict.revisionToken)).performClick()
    rule.onNodeWithTag(FluidVersionChoiceTags.Keep).assertIsEnabled().performClick()
    rule.waitForIdle()

    assertNotNull(decision)
    assertEquals(listOf(conflict.revisionToken), decision!!.keep)
    assertEquals(listOf(mainToken, conflict.revisionToken), decision!!.shown)
  }

  // -----------------------------------------------------------------------------------------------
  // 4. engine-diagnostics + engine-feedback + licenze
  // -----------------------------------------------------------------------------------------------

  @Test
  fun localDiagnostics_reflectsCollectingStateAndHidesSendNowWithoutEndpoint() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val diagnostics = FluidDiagnostics.install(
      app,
      FluidDiagnosticsConfig(appName = "Pampa Notes", endpoint = null),
    )
    diagnostics.askAgain()
    var openedData = false

    rule.setContent {
      TestFluidRoot {
        LocalDiagnosticsSettingsGroup(
          diagnostics = diagnostics,
          onOpenData = { openedData = true },
        )
      }
    }

    rule.onNodeWithTag(FluidDiagnosticsTags.Toggle).assertIsDisplayed().assertIsOn()
    rule.onNodeWithTag(FluidDiagnosticsTags.Toggle).performClick()
    rule.waitForIdle()
    assertEquals(FluidDiagnosticsConsent.Denied, diagnostics.consent.value)
    assertFalse(diagnostics.isCollecting)
    rule.onNodeWithTag(FluidDiagnosticsTags.Toggle).assertIsOff()

    rule.onNodeWithTag(FluidDiagnosticsTags.Toggle).performClick()
    rule.waitForIdle()
    assertEquals(FluidDiagnosticsConsent.Granted, diagnostics.consent.value)
    assertTrue(diagnostics.isCollecting)
    rule.onNodeWithTag(FluidDiagnosticsTags.Toggle).assertIsOn()

    rule.onNodeWithTag(FluidDiagnosticsTags.DataRow).performClick()
    assertTrue(openedData)
  }

  @Test
  fun diagnosticsDataPage_omitsSendNowAndUsesLocalEmptyCopyWhenEndpointIsNull() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = ApplicationProvider.getApplicationContext<Application>()
    val diagnostics = FluidDiagnostics.install(
      app,
      FluidDiagnosticsConfig(appName = "Pampa Notes", endpoint = null),
    )
    diagnostics.setConsent(true)
    diagnostics.clear()

    rule.setContent {
      TestFluidRoot {
        DiagnosticsSectionRoute(
          onBack = {},
          diagnostics = diagnostics,
        )
      }
    }

    rule.onNodeWithTag(FluidDiagnosticsTags.DataPage).assertIsDisplayed()
    rule.onNodeWithTag(FluidDiagnosticsTags.SendNow).assertDoesNotExist()
    // Nessun doppio header impilato: `whatHeader` («Cosa si raccoglie» / «What is collected») non compare sopra `consentSends`.
    rule.onNodeWithText("Cosa si raccoglie", ignoreCase = true).assertDoesNotExist()
    rule.onNodeWithText("What is collected", ignoreCase = true).assertDoesNotExist()
    rule.onNodeWithText(
      context.getString(R.string.settings_diagnostics_local_sends),
      ignoreCase = true,
    ).assertIsDisplayed()
    rule.onNodeWithText(
      context.getString(R.string.settings_diagnostics_local_never),
      ignoreCase = true,
    ).assertIsDisplayed()
    // Scorre al secondo blocco (`phone`) nel LazyColumn della pagina per verificare lo stato vuoto locale.
    rule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
    rule.waitUntil(timeoutMillis = 3_000L) {
      rule.onAllNodesWithTag(FluidDiagnosticsTags.Empty).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText(
      context.getString(R.string.settings_diagnostics_local_empty_title),
    ).assertIsDisplayed()
  }

  @Test
  fun feedbackHostAndRow_opensFeedbackSheet() {
    rule.setContent {
      TestFluidRoot {
        val state = rememberFluidFeedbackState(
          config = FluidFeedbackConfig(
            appName = "Pampa Notes",
            github = FluidFeedbackGitHub(owner = "Casual76", repo = "Pampa-notes"),
          ),
        )
        FluidFeedbackHost(state = state) {
          FluidFeedbackRow()
        }
      }
    }

    rule.onNodeWithTag(FluidFeedbackTags.Row).assertIsDisplayed().performClick()
    rule.waitForIdle()

    rule.onNodeWithTag(FluidFeedbackTags.Sheet).assertIsDisplayed()
    rule.onNodeWithTag(FluidFeedbackTags.OpenIssue).assertIsDisplayed()
  }

  @Test
  fun licenses_includeEnginePlaybackAndDiagnostics() {
    val names = PampaLicenses.map { it.name }.toSet()
    FluidEngineLicenses.forEach { assertTrue("Manca licenza engine: ${it.name}", it.name in names) }
    FluidPlaybackLicenses.forEach { assertTrue("Manca licenza playback: ${it.name}", it.name in names) }
    FluidDiagnosticsLicenses.forEach { assertTrue("Manca licenza diagnostics: ${it.name}", it.name in names) }
  }

  // -----------------------------------------------------------------------------------------------
  // Helpers
  // -----------------------------------------------------------------------------------------------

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

  /**
   * Un `SimpleBasePlayer` in memoria fedele a Media3 1.11.1 (incluso `playWhenReady` mantenuto su
   * `stop()` e pausa `END_OF_MEDIA_ITEM`) per provare `SessionPlayer` sopra `FluidPlaybackController.forTesting`.
   */
  @OptIn(UnstableApi::class)
  private class FakeMedia3Player : SimpleBasePlayer(Looper.getMainLooper()) {
    private var playlist: List<MediaItemData> = emptyList()
    private var index = 0
    private var posMs = 0L
    private var playWhenReadyFlag = false
    private var playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var pbState = STATE_IDLE
    private var params = PlaybackParameters.DEFAULT

    fun simulateEndOfMediaItemPause(positionMs: Long) {
      posMs = positionMs
      playWhenReadyFlag = false
      playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
      invalidateState()
    }

    override fun getState(): State {
      val commands = Player.Commands.Builder()
        .addAll(
          COMMAND_PLAY_PAUSE,
          COMMAND_STOP,
          COMMAND_PREPARE,
          COMMAND_SET_MEDIA_ITEM,
          COMMAND_CHANGE_MEDIA_ITEMS,
          COMMAND_GET_CURRENT_MEDIA_ITEM,
          COMMAND_GET_TIMELINE,
          COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
          COMMAND_SEEK_TO_MEDIA_ITEM,
          COMMAND_SEEK_TO_DEFAULT_POSITION,
          COMMAND_SET_SPEED_AND_PITCH,
        )
        .build()
      return State.Builder()
        .setAvailableCommands(commands)
        .setPlaylist(playlist)
        .setCurrentMediaItemIndex(if (playlist.isEmpty()) 0 else index.coerceIn(0, playlist.lastIndex))
        .setContentPositionMs(posMs)
        .setPlayWhenReady(playWhenReadyFlag, playWhenReadyReason)
        .setPlaybackState(pbState)
        .setPlaybackParameters(params)
        .build()
    }

    override fun handleSetMediaItems(
      mediaItems: MutableList<MediaItem>,
      startIndex: Int,
      startPositionMs: Long,
    ): ListenableFuture<*> {
      playlist = mediaItems.mapIndexed { i, item ->
        MediaItemData.Builder(item.mediaId.ifEmpty { "item-$i" })
          .setMediaItem(item)
          .setDurationUs(30_000_000L)
          .build()
      }
      index = if (playlist.isEmpty()) 0 else startIndex.coerceIn(0, playlist.lastIndex)
      posMs = startPositionMs.coerceAtLeast(0L)
      if (playlist.isEmpty()) {
        pbState = STATE_IDLE
        playWhenReadyFlag = false
      }
      return Futures.immediateVoidFuture()
    }

    override fun handleReplaceMediaItems(
      fromIndex: Int,
      toIndex: Int,
      mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<*> {
      val updated = playlist.toMutableList()
      val from = fromIndex.coerceIn(0, updated.size)
      val to = toIndex.coerceIn(from, updated.size)
      updated.subList(from, to).clear()
      updated.addAll(
        from,
        mediaItems.mapIndexed { i, item ->
          MediaItemData.Builder(item.mediaId.ifEmpty { "item-${from + i}" })
            .setMediaItem(item)
            .setDurationUs(30_000_000L)
            .build()
        },
      )
      playlist = updated
      return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
      val from = fromIndex.coerceIn(0, playlist.size)
      val to = toIndex.coerceIn(from, playlist.size)
      playlist = playlist.take(from) + playlist.drop(to)
      if (playlist.isEmpty()) {
        index = 0
        posMs = 0L
        pbState = STATE_IDLE
        playWhenReadyFlag = false
      } else {
        index = index.coerceIn(0, playlist.lastIndex)
      }
      return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
      pbState = if (playlist.isEmpty()) STATE_ENDED else STATE_READY
      return Futures.immediateVoidFuture()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
      playWhenReadyFlag = playWhenReady
      playWhenReadyReason = PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
      if (playWhenReady && pbState == STATE_IDLE && playlist.isNotEmpty()) pbState = STATE_READY
      return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
      // Fedele a Media3 1.11.1: `stop()` NON azzera `playWhenReadyFlag`!
      pbState = STATE_IDLE
      return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
      if (playlist.isNotEmpty()) {
        index = mediaItemIndex.coerceIn(0, playlist.lastIndex)
        posMs = positionMs.coerceAtLeast(0L)
      }
      return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
      params = playbackParameters
      return Futures.immediateVoidFuture()
    }
  }
}
