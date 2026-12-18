package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformDraft
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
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
@Config(sdk = [34], application = Application::class, qualifiers = "it-w360dp-h720dp-mdpi")
class TrimWaveformTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val part = RecordingPart("voice", Asset("a".repeat(64), 100, "audio/mp4"), 3_600_000)
  private val recording = Recording(parts = listOf(part))
  private val note = NotebookDocument(recordings = listOf(recording))
  private var current by mutableStateOf(note)
  private val session = NotebookSession(note) { n, _ -> n.copy(revision = n.revision + 1) }
  private val edit = VoiceEditing().apply { visible = true; recordingId = recording.id }
  private lateinit var player: NotebookPlayer

  @After fun close() {
    if (::player.isInitialized) player.close()
  }

  private fun show(load: WaveformLoader) {
    player = NotebookPlayer(app, NotebookStore(temp.newFolder()))
    rule.setContent {
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f), LocalLayoutDirection provides LayoutDirection.Rtl) {
        PampaTheme(EngineSettings()) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              VoicePanel(current, session, player, visible = true, onDismiss = {}, onRecord = {},
                play = { fail("Riproduzione inattesa") }, onTranscribe = null, correction = edit, loadWaveform = load)
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
    rule.onNodeWithTag("qvoice:trim-toggle").performScrollTo().performClick()
  }

  @Test fun provisionalAudioDoesNotMoveTheTrimHandlesAndTheNoticeGoesAway() {
    val gate = CompletableDeferred<Unit>()
    show { _, publish ->
      publish(WaveformDraft(List(64) { .5f }, 2, sampled = true))
      gate.await()
      List(64) { .3f }
    }
    val notice = app.getString(R.string.qn_waveform_estimated)
    rule.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
    rule.onNodeWithTag("qvoice:trim-slider:voice").assertExists()
    rule.onNodeWithTag("qvoice:trim-apply:voice").assertIsNotEnabled()
    rule.runOnIdle { gate.complete(Unit) }
    rule.onNodeWithText(notice).assertDoesNotExist()
    rule.onNodeWithTag("qvoice:trim-apply:voice").assertIsNotEnabled()
    assertFalse(session.state.value.canUndo)
    assertEquals(note, session.state.value.document)
  }

  @Test fun allBarsRemainProvisionalUntilTheDecoderReturns() {
    val gate = CompletableDeferred<Unit>()
    show { _, publish ->
      publish(WaveformDraft(List(64) { .08f }, 64, sampled = false))
      gate.await()
      List(64) { if (it == 63) 1f else .08f }
    }
    val notice = app.getString(R.string.qn_waveform_partial)
    rule.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
    rule.runOnIdle { gate.complete(Unit) }
    rule.onNodeWithText(notice).assertDoesNotExist()
  }

  @Test fun anOldProducerCannotClearTheNewResultAfterAnAssetChange() {
    val release = CompletableDeferred<Unit>()
    val finished = CompletableDeferred<Unit>()
    val newAsset = part.asset.copy(sha256 = "b".repeat(64))
    show { selected, publish ->
      if (selected.asset == newAsset) return@show emptyList()
      publish(WaveformDraft(List(64) { .5f }, 2, sampled = true))
      try { awaitCancellation() } finally {
        withContext(NonCancellable) { release.await() }
        finished.complete(Unit)
      }
    }
    try {
      rule.onNodeWithText(app.getString(R.string.qn_waveform_estimated)).assertExists()
      rule.runOnIdle {
        current = note.copy(recordings = listOf(recording.copy(parts = listOf(part.copy(asset = newAsset)))))
      }
      val notice = app.getString(R.string.qn_waveform_missing)
      rule.onNodeWithText(notice).assertExists()
      rule.runOnIdle { release.complete(Unit) }
      rule.waitForIdle()
      assertTrue(finished.isCompleted)
      rule.onNodeWithText(notice).assertExists()
    } finally { release.complete(Unit) }
  }

  @Test fun closingTheTrimCancelsTheScanAndDropsTheDraft() {
    val cancelled = CompletableDeferred<Unit>()
    show { _, publish ->
      publish(WaveformDraft(List(64) { if (it < 3) .5f else 0f }, 3, sampled = false))
      try { awaitCancellation() } finally { cancelled.complete(Unit) }
    }
    val notice = app.getString(R.string.qn_waveform_partial)
    rule.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
    rule.onNodeWithTag("qvoice:trim-toggle").performScrollTo().performClick()
    rule.waitForIdle()
    assertTrue(cancelled.isCompleted)
    rule.onNodeWithText(notice).assertDoesNotExist()
  }
}
