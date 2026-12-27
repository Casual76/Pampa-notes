package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.R
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class TranscriptListeningTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val lead = ListeningLead(app)
  private val part = RecordingPart("voice", Asset("a".repeat(64), 100, "audio/wav"), 18_000)
  private val early = AudioAnchor(part.id, 1200, 1700)
  private val late = AudioAnchor(part.id, 8200, 8900)
  private val sample = RecordingVersion(text = "Luce e onde", model = "Device",
    anchors = listOf(TextAnchor(0, 4, early), TextAnchor(7, 11, late)))
  private val recording = Recording(parts = listOf(part), versions = listOf(sample), currentVersion = sample.id)
  private val linked = mutableListOf<AudioAnchor>()
  private var dismiss = 0

  private fun show(
    voice: Recording = recording, version: RecordingVersion = sample, missing: Set<String> = emptySet(),
    whole: Boolean = false, large: Boolean = false,
  ): NotebookSession {
    val note = NotebookDocument(recordings = listOf(voice), missingMedia = missing)
    val session = NotebookSession(note) { n, _ -> n.copy(revision = n.revision + 1) }
    val player = mockk<NotebookPlayer> { every { state } returns MutableStateFlow(Playback()) }
    rule.setContent {
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(LocalDensity provides Density(1f, if (large) 2f else 1f),
        LocalLayoutDirection provides if (large) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              if (whole) VoicePanel(note, session, player, visible = true, onDismiss = { dismiss++ },
                onRecord = {}, play = { fail("played without the linked lead") }, onTranscribe = null,
                playLinked = { linked.add(it) })
              else Column(Modifier.verticalScroll(rememberScrollState())) {
                TranscriptText(note, voice, version, session) { linked.add(it) }
              }
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
    if (whole) rule.onNodeWithText("Trascrizione").performScrollTo().performClick()
    rule.waitUntil(10_000) {
      rule.onAllNodesWithText(version.text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.waitForIdle()
    return session
  }

  private fun tap(offset: Int, words: String = sample.text) {
    val text = rule.onNodeWithText(words, useUnmergedTree = true).performScrollTo()
    val results = mutableListOf<TextLayoutResult>()
    text.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
    val box = results.single().getBoundingBox(offset)
    text.performTouchInput { click(box.center) }
    rule.waitForIdle()
  }

  @Test fun onlyWordsWithAnAnchorPlayAndUseTheCurrentLeadSetting() {
    show(whole = true)
    tap(5)
    assertTrue(linked.isEmpty())
    assertEquals(0, dismiss)
    tap(10)
    rule.waitUntil(5000L) { linked.isNotEmpty() }
    assertEquals(listOf(late), linked)
    assertEquals(6200L, lead.startMs(linked.single()))
    assertEquals(0, dismiss)
  }

  @Test fun anOverlapOffersAChoiceOfSourceTimesBeforeApplyingTheLead() {
    val version = sample.copy(anchors = listOf(TextAnchor(0, 4, late), TextAnchor(0, 3, late.copy(startMs = 8550))))
    show(recording.copy(versions = listOf(version)), version)
    tap(1)
    assertTrue(linked.isEmpty())
    // Le scelte si calcolano su Dispatchers.Default, che waitForIdle() non aspetta: senza
    // questa attesa il clic poteva arrivare prima che la finestra di scelta fosse pronta.
    rule.waitUntil(5_000) {
      rule.onAllNodesWithText("00:08,550", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    rule.onNodeWithText("00:08,550", substring = true).performClick()
    assertEquals(6550L, lead.startMs(linked.single()))
  }

  @Test fun hiddenOrUnverifiedPartsNeverExposeAnAction() {
    val missing = part.copy(id = "missing")
    val review = part.copy(id = "review", needsReview = true)
    val version = sample.copy(anchors = listOf(TextAnchor(0, 4, early.copy(partId = missing.id)),
      TextAnchor(7, 11, late.copy(partId = review.id))))
    show(recording.copy(parts = listOf(missing, review), versions = listOf(version)), version, setOf(part.asset.sha256))
    tap(2)
    tap(7)
    assertTrue(linked.isEmpty())
    rule.onNodeWithText("Punti di ascolto del brano").assertDoesNotExist()
    rule.onNodeWithText("Audio da verificare", substring = true).assertExists()
  }

  @Test fun selectingAnotherVersionBetweenCompositionAndTapRetiresTheOldIntervals() {
    val changed = sample.copy(id = "revision", text = "Piano", anchors = emptyList())
    val session = show(recording.copy(versions = listOf(sample, changed)))
    rule.runOnIdle { session.selectTranscript(recording.id, changed.id) }
    tap(7)
    assertTrue(linked.isEmpty())
  }

  @Test fun actionsAreReachableFromTheKeyboardWithDoubleTextAndClampToThePartStart() {
    show(large = true)
    lead.seconds = 5
    fun navigateTo(label: String) {
      repeat(16) {
        if (rule.onAllNodes(isFocused() and hasText(label)).fetchSemanticsNodes().isNotEmpty()) return
        rule.onRoot().performKeyInput { pressKey(Key.Tab) }
        rule.waitForIdle()
      }
      fail("Tab could not reach $label")
    }
    navigateTo("Punti di ascolto del brano")
    rule.onRoot().performKeyInput { pressKey(Key.Enter) }
    navigateTo("Luce")
    rule.onRoot().performKeyInput { pressKey(Key.Enter) }
    rule.waitUntil(5000L) { linked.isNotEmpty() }
    assertEquals(listOf(early), linked)
    assertEquals(0L, lead.startMs(linked.single()))
  }

  @Test fun denseTimesAreSplitIntoBoundedSectionsWithoutSkippingOrRepeatingCharacters() {
    val words = "onda ".repeat(2000)
    val version = sample.copy(text = words, anchors = List(2000) { i ->
      TextAnchor(5 * i, 5 * i + 4, AudioAnchor(part.id, i.toLong()))
    })
    val document = SpokenPassages(recording.copy(versions = listOf(version)), version)
    assertEquals(words, document.pages.joinToString("") { words.substring(it) })
    assertTrue(document.pages.all { document.ranges(it).size in 1..64 })
    assertEquals(2000, document.pages.sumOf { document.ranges(it).size })
  }

  @Test fun copyAnEntireDensePassageAsPlainTextWithoutPlayingAudio() {
    val words = "onda ".repeat(65)
    val version = sample.copy(text = words, anchors = List(65) { i ->
      TextAnchor(i * 5, i * 5 + 4, AudioAnchor(part.id, i * 50L))
    })
    val voice = recording.copy(versions = listOf(version))
    val session = NotebookSession(NotebookDocument(recordings = listOf(voice))) { _, _ -> error("read-only") }
    rule.setContent {
      Column(Modifier.verticalScroll(rememberScrollState())) {
        TranscriptText(session.state.value.document, voice, version, session) { linked.add(it) }
      }
    }
    rule.waitUntil(10_000) { rule.onAllNodesWithText("Seleziona testo").fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText("Seleziona testo").performScrollTo().performClick()
    rule.onNodeWithText(words, useUnmergedTree = true).assertExists()
    rule.onNodeWithText("Copia brano").performScrollTo().performClick()
    val clipboard = app.getSystemService(android.content.ClipboardManager::class.java)
    rule.runOnIdle {
      val content = requireNotNull(clipboard.primaryClip)
      assertEquals(1, content.itemCount)
      assertEquals(words, content.getItemAt(0).text.toString())
      assertNull(content.getItemAt(0).uri)
    }
    assertTrue(linked.isEmpty())
  }

  @Test fun mixedAvailabilityExplainsTheUnavailableOptionBeforeStartingTheOther() {
    val missing = part.copy(id = "missing", asset = part.asset.copy(sha256 = "b".repeat(64)))
    val version = sample.copy(anchors = sample.anchors +
      TextAnchor(0, 4, early.copy(partId = missing.id)))
    show(recording.copy(parts = listOf(part, missing), versions = listOf(version)), version,
      setOf(missing.asset.sha256))
    tap(0)
    rule.waitUntil(5000L) { rule.onAllNodesWithText("Parte 1 di 2", substring = true).fetchSemanticsNodes().isNotEmpty() }
    assertTrue(linked.isEmpty())
    rule.onNode(hasText(app.getString(R.string.qn_media_waiting)) and
      hasAnyAncestor(hasScrollToIndexAction())).assertHasNoClickAction()
    rule.onNodeWithText("Parte 1 di 2", substring = true).performClick()
    assertEquals(listOf(early), linked)
  }

  @Test fun thousandsOfOverlapsDoNotComposeThousandsOfRows() {
    val timing = List(12_000) { i -> AudioAnchor(part.id, i.toLong()) }
    val version = sample.copy(anchors = timing.map { TextAnchor(0, 4, it) })
    show(recording.copy(versions = listOf(version)), version)
    tap(0)
    rule.waitUntil(10_000L) { rule.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
    rule.onNode(hasScrollToIndexAction()).performScrollToIndex(11999)
    rule.onNodeWithText("00:11,999", substring = true).performClick()
    assertEquals(listOf(timing.last()), linked)
  }
}
