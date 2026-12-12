package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.model.ConversionNotice
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.After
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
class BatchReviewPanelTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val pending = NotebookStore(app.cacheDir.resolve("batch")).beginBatch()
  private val available = mutableStateOf(true)
  private val route = mutableStateOf<TranscriptionPreferences?>(null)
  private val confirmations = mutableListOf<Boolean>()
  private var dismissed = false

  @After fun release() = pending.close()

  private fun show(
    notes: List<NoteInfo>,
    failures: List<ImportFailure> = emptyList(),
    legacy: Set<LegacyWarning> = emptySet(),
    audio: Boolean = false,
    largeRtl: Boolean = false,
  ) {
    val review = BatchReview(pending, notes.associate { it.id to 1L }, notes, failures, legacy, audio, 2,
      recordingCount = if (audio) 3 else 0)
    rule.setContent {
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(
        LocalDensity provides Density(1f, if (largeRtl) 2f else 1f),
        LocalLayoutDirection provides if (largeRtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
      ) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              BatchReviewPanel(review, available.value, { dismissed = true }, { confirmations.add(it) }, route.value)
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
    rule.onNodeWithText(app.getString(R.string.qn_batch_title)).assertIsDisplayed()
    assertTrue(confirmations.isEmpty())
    assertFalse(dismissed)
  }

  private fun button(count: Int) = rule.onNodeWithText(app.getString(R.string.qn_batch_confirm, count))
  private fun toggle() = rule.onNodeWithText(app.getString(R.string.qn_batch_transcribe))
  private fun reveal(text: String) {
    val match = hasText(text, substring = true)
    rule.onNode(hasScrollToIndexAction()).performScrollToNode(match)
    rule.onNode(match).assertIsDisplayed()
  }

  @Test fun reviewSeparatesFilesFromNotesAndShowsTheRisksBeforeImport() {
    show(
      notes = listOf(
        NoteInfo(title = "Onde", conversion = ConversionNotice(3, 5, uncertainTiming = true)),
        NoteInfo(title = "Suono"), NoteInfo(title = ""),
      ),
      failures = listOf(ImportFailure("Lezione.zip", R.string.qn_import_secure)),
      legacy = setOf(LegacyWarning.SECTION_UNKNOWN, LegacyWarning.SOURCES_MISSING),
    )
    rule.onNodeWithText("File selezionati 2 · Note pronte 3 · File esclusi 1").assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qn_batch_originals)).assertIsDisplayed()
    toggle().assertDoesNotExist()
    reveal(app.getString(R.string.qn_legacy_unknown))
    reveal(app.getString(R.string.qn_legacy_sources))
    reveal("Lezione.zip")
    reveal(app.getString(R.string.qn_import_secure))
    reveal("Onde")
    reveal(app.getString(R.string.qn_skipped, 3, 5))
    reveal(app.getString(R.string.qn_times_unconfirmed))
    rule.onNodeWithText(app.getString(R.string.qn_uncertain), substring = true).assertDoesNotExist()
    reveal("Suono")
    reveal(app.getString(R.string.qn_untitled))
    assertTrue(confirmations.isEmpty())
    button(3).performScrollTo().performClick()
    assertEquals(listOf(false), confirmations)
    assertFalse(dismissed)
  }

  @Test fun allRejectedShowsReasonsAndOnlyClose() {
    val fallback = app.getString(R.string.qn_batch_file, 2)
    show(emptyList(), listOf(ImportFailure("Archivio", R.string.qn_import_incomplete),
      ImportFailure(fallback, R.string.qn_import_failed)))
    button(0).assertDoesNotExist()
    toggle().assertDoesNotExist()
    reveal("Archivio")
    reveal(app.getString(R.string.qn_import_incomplete))
    reveal(fallback)
    reveal(app.getString(R.string.qn_import_failed))
    rule.onNodeWithText(app.getString(R.string.qn_close)).performScrollTo().performClick()
    assertTrue(dismissed)
    assertTrue(confirmations.isEmpty())
  }

  @Test fun audioRequiresOptInAndExplicitConfirmationWithKeyboardAtDoubleSizeInRtl() {
    show(List(1000) { NoteInfo(title = "Lezione ${it + 1}") }, audio = true, largeRtl = true)
    rule.onNodeWithText("Lezione 1000").assertDoesNotExist()
    toggle().performScrollTo().assertIsOff().requestFocus().performKeyInput { pressKey(Key.Enter) }
    toggle().assertIsOn()
    assertTrue(confirmations.isEmpty())
    rule.onNode(hasScrollToIndexAction()).requestFocus().performKeyInput { pressKey(Key.MoveEnd) }
    rule.onNodeWithText("Lezione 1000").assertIsDisplayed()
    rule.onRoot().performKeyInput { pressKey(Key.Tab) }
    button(1000).assertIsDisplayed().assertIsFocused().performKeyInput { pressKey(Key.Enter) }
    assertEquals(listOf(true), confirmations)
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
  fun unavailableTranscriptionCannotKeepEarlierConsent() {
    show(listOf(NoteInfo(title = "Sound")), audio = true)
    rule.onNodeWithText("Review import").assertIsDisplayed()
    toggle().assertIsOff().performClick()
    rule.runOnIdle { available.value = false }
    toggle().assertDoesNotExist()
    button(1).performScrollTo().performClick()
    assertEquals(listOf(false), confirmations)
  }

  @Test fun switchingFromLocalToComputerShowsTheNewDestinationAndClearsConsent() {
    route.value = TranscriptionPreferences(paired = false, local = LocalMode.ALWAYS)
    show(listOf(NoteInfo(title = "A"), NoteInfo(title = "B")), audio = true)
    rule.onNodeWithText(app.getString(R.string.qn_import_voice_count, 3,
      app.getString(R.string.qn_import_voice_local))).assertExists()
    toggle().assertIsOff().performClick()
    toggle().assertIsOn()
    rule.runOnIdle { route.value = TranscriptionPreferences(paired = true) }
    toggle().assertIsOff()
    rule.onNodeWithText(app.getString(R.string.qn_import_voice_count, 3,
      app.getString(R.string.qn_import_voice_pc))).assertExists()
    button(2).performScrollTo().performClick()
    assertEquals(listOf(false), confirmations)
  }

  @Test fun cancelNeverStartsTranscription() {
    show(listOf(NoteInfo(title = "Voci")), audio = true)
    toggle().assertIsOff().performClick()
    rule.onNodeWithText(app.getString(R.string.qn_cancel)).performScrollTo().performClick()
    assertTrue(dismissed)
    assertTrue(confirmations.isEmpty())
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
  fun keyboardCanReadWarningsWhenThereIsNoSwitch() {
    show(listOf(NoteInfo(title = "Notes"), NoteInfo(title = "History")),
      legacy = LegacyWarning.entries.toSet(), largeRtl = true)
    val list = rule.onNode(hasScrollToIndexAction())
    list.requestFocus().assertIsFocused().performKeyInput { pressKey(Key.PageDown) }
    rule.onNodeWithText(app.getString(R.string.qn_batch_summary, 2, 2, 0)).assertIsNotDisplayed()
    reveal(app.getString(R.string.qn_batch_audio_format))
    reveal(app.getString(R.string.qn_batch_versions))
    rule.onNodeWithText("Cancel").performScrollTo().assertIsDisplayed().performClick()
    assertTrue(dismissed)
    assertTrue(confirmations.isEmpty())
  }

  @Test @Config(qualifiers = "it-w640dp-h320dp-land-mdpi")
  fun shortWindowKeepsBothTheReviewAndActionsReachable() {
    show(listOf(NoteInfo(title = "Uno"), NoteInfo(title = "Due")), largeRtl = true)
    rule.onNodeWithText(app.getString(R.string.qn_batch_summary, 2, 2, 0)).assertIsDisplayed()
    reveal("Due")
    button(2).performScrollTo().assertIsDisplayed()
    rule.onNodeWithText(app.getString(R.string.qn_cancel)).performScrollTo().assertIsDisplayed().performClick()
    assertTrue(dismissed)
    assertTrue(confirmations.isEmpty())
  }
}
