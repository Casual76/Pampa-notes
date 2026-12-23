package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class ListeningLeadPanelTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val editor = ListeningLead(app)
  private val word = AudioAnchor("part", 8_450, 8_900)
  private val stroke = AudioAnchor("part", 1_200)
  private val exact = mutableListOf<AudioAnchor>()
  private val linked = mutableListOf<AudioAnchor>()

  private fun show(direction: LayoutDirection) {
    val ink = PenStroke(points = InkPoints.Builder().apply { add(10f, 20f, 0) }.build(), audio = stroke)
    val text = PageText("Prisma", anchors = listOf(TextAnchor(0, 6, word)))
    val part = RecordingPart("part", Asset("a".repeat(64), 100, "audio/wav"), 12_000)
    val recording = Recording(title = "Ottica", parts = listOf(part),
      bookmarks = listOf(Bookmark(label = "Luce", audio = word)))
    val note = NotebookDocument(pages = listOf(NotePage(text = text, strokes = listOf(ink))),
      recordings = listOf(recording))
    val session = NotebookSession(note) { _, _ -> error("Changing playback must not save the note") }
    val player = mockk<NotebookPlayer> { every { state } returns MutableStateFlow(Playback()) }
    rule.setContent {
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalLayoutDirection provides direction) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              VoicePanel(note, session, player, visible = true, onDismiss = {}, onRecord = {},
                play = { exact.add(it) }, onTranscribe = null, playLinked = { linked.add(it) })
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
  }

  private fun assertLabelFits(text: String) {
    val layouts = mutableListOf<TextLayoutResult>()
    rule.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
      .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    val layout = layouts.single()
    // The paragraph can span the whole sheet even when the rendered line fits its text node.
    for (line in 0 until layout.lineCount) {
      assertFalse("$text at ${layout.size}", layout.isLineEllipsized(line) ||
        layout.getLineLeft(line) < -1f || layout.getLineRight(line) > layout.size.width + 1f ||
        layout.getLineBottom(line) > layout.size.height + 1f)
    }
    assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1))
  }

  @Test fun nearbyListeningPointsAreDistinctAndUnverifiedPartsCannotBePlayed() {
    val first = AudioAnchor("part", 8100)
    val next = AudioAnchor("part", 8900)
    val other = AudioAnchor("later", 8300)
    val part = RecordingPart("part", Asset("a".repeat(64), 100, "audio/wav"), 12_000)
    val voice = Recording(title = "Suono", parts = listOf(part, part.copy(id = "later", needsReview = true)))
    val note = NotebookDocument(recordings = listOf(voice))
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            JumpToAudio(note, listOf(first, next, other), {}) { linked.add(it) }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.onNodeWithText("00:08,100", substring = true).performClick()
    rule.onNodeWithText("00:08,900", substring = true).performClick()
    rule.onNodeWithText("Audio da verificare", substring = true).assertHasNoClickAction()
    rule.runOnIdle {
      assertEquals(listOf(6100L, 6900L), linked.map(editor::startMs))
    }
  }

  @Test fun rtlKeyboardStepsByOneSecondAndCanSelectBothLimitsAtDoubleSize() {
    show(LayoutDirection.Rtl)
    val lead = rule.onNodeWithContentDescription("Riascolto di parole e tratti")
    lead.performScrollTo().assertIsDisplayed().assertRangeInfoEquals(ProgressBarRangeInfo(2f, 0f..10f, 9))
      .assert(hasStateDescription("2 secondi prima")).requestFocus()
    assertLabelFits("Riascolto di parole e tratti")
    lead.performKeyInput { pressKey(Key.DirectionRight) }
    lead.assert(hasStateDescription("1 secondo prima"))
    lead.performKeyInput { pressKey(Key.MoveHome) }
    lead.assert(hasStateDescription("Punto esatto (0 s)"))
    assertLabelFits("Punto esatto (0 s)")
    rule.runOnIdle { assertEquals(word.startMs, editor.startMs(word)) }
    lead.performKeyInput { pressKey(Key.MoveEnd) }
    lead.assert(hasStateDescription("10 secondi prima"))
    assertLabelFits("10 secondi prima")
    rule.runOnIdle { assertEquals(0L, editor.startMs(word)) }
    lead.performTouchInput { click(center) }
    lead.assert(hasStateDescription("5 secondi prima"))
    rule.runOnIdle { assertEquals(3_450L, editor.startMs(word)) }
  }

  @OptIn(ExperimentalTestApi::class)
  @Test @Config(qualifiers = "en-w360dp-h720dp-mdpi")
  fun accessibleAdjustmentAffectsOnlyLinkedTextAndInkAndKeepsOriginalLabels() {
    show(LayoutDirection.Ltr)
    val lead = rule.onNodeWithContentDescription("Text and ink playback")
    lead.performScrollTo().assertIsDisplayed().assert(hasStateDescription("2 seconds earlier"))
    assertLabelFits("Text and ink playback")
    lead.performCustomAccessibilityActionWithLabel("Decrease lead-in by one second")
    lead.assert(hasStateDescription("1 second earlier"))
    assertLabelFits("1 second earlier")
    lead.performSemanticsAction(SemanticsActions.SetProgress) { it(3.2f) }
    lead.assert(hasStateDescription("3 seconds earlier"))
    rule.runOnIdle { assertEquals(5_450L, editor.startMs(word)) }
    rule.onNodeWithText("Ottica").performScrollTo().performClick()
    rule.onNodeWithText("Luce").performScrollTo().performClick()
    rule.onNodeWithText("Show listening points").performScrollTo().performClick()
    rule.onNodeWithText("Page 1 · 00:01").performClick()
    rule.onNodeWithText("Page 1 · 00:08").performClick()
    rule.runOnIdle {
      assertEquals(listOf(AudioAnchor("part", 0), word), exact)
      assertEquals(listOf(stroke, word), linked)
    }
  }

  /** A mark is the moment somebody chose: it is the same moment in the list and in the details. */
  @Test fun aMarkOpenedInTheDetailsStartsWhereItWasPut() {
    show(LayoutDirection.Ltr)
    rule.onNode(hasText(app.getString(R.string.qn_voice_options)) and hasClickAction()).performScrollTo().performClick()
    rule.onNodeWithText("Luce").performScrollTo().performClick()
    rule.runOnIdle {
      assertEquals(listOf(word), exact)
      assertEquals(emptyList<AudioAnchor>(), linked)
    }
  }
}
