package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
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
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.playback.Rest
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto CS · A word which was said is looked for in the note, and heard from its minute. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w800dp-h1200dp-mdpi")
class HeardFindTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val parts = listOf("a", "b").map { RecordingPart(it, Asset(it.repeat(64), 10, "audio/mp4"), 100_000) }
  private val words = RecordingVersion("v", "Oggi la rifrazione. Ancora rifrazione.", "m", listOf(
    TextAnchor(0, 7, AudioAnchor("a", 1_000, 2_000)), TextAnchor(8, 19, AudioAnchor("a", 65_000, 66_000)), TextAnchor(27, 38, AudioAnchor("b", 5_000, 6_000))))
  private fun note(typed: String) = NotebookDocument(pages = listOf(NotePage(text = PageText(typed))),
    recordings = listOf(Recording("r", title = "Ottica", parts = parts, versions = listOf(words), currentVersion = "v")))
  private fun text(id: Int, vararg values: Any) = app.getString(id, *values)

  private fun show(note: NotebookDocument, said: Boolean = false, listen: (AudioAnchor) -> Unit) {
    val store = NotebookStore(folder.newFolder())
    val session = NotebookSession(note) { doc, _ -> doc }
    val reader = NotebookPdfReader(note.info.id, NotebookMedia(app, store))
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            NotebookFindPanel(note, session, true, {}, reader, { fail() }, initialQuery = "rifrazione", initialHeard = said, listen = listen) { fail() }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
  }
  private fun await(text: String) = rule.waitUntil(20_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

  @Test fun aWordWhichWasOnlySaidIsFoundWithItsMinute() {
    val heard = mutableListOf<AudioAnchor>()
    show(note("Appunti di fisica")) { heard += it }
    await(text(R.string.qlottocs_find_there))
    rule.onNodeWithTag("qfind:heard").performScrollTo().performClick()
    await(text(R.string.qlottocs_listen_from, "01:05"))
    rule.onNodeWithText("Ottica").assertExists()
    rule.onNodeWithText(text(R.string.qn_find_replace)).assertDoesNotExist()
    rule.onNodeWithContentDescription(text(R.string.qn_find_next)).performScrollTo().performClick()
    // The second part begins after the first one.
    await(text(R.string.qlottocs_listen_from, "01:45"))
    rule.onNodeWithTag("qfind:listen").performScrollTo().performClick()
    rule.runOnIdle { assertEquals(listOf(AudioAnchor("b", 5_000, 6_000)), heard) }
  }

  @Test fun aNoteWithNothingWrittenIsSearchedInItsVoice() {
    show(note("")) {}
    await(text(R.string.qlottocs_listen_from, "01:05"))
  }

  /** Whoever comes from a word heard in the library finds it here, also when the note has something written. */
  @Test fun aWordFoundInAVoiceIsLookedForThere() {
    show(note("La rifrazione, a pagina due"), said = true) {}
    await(text(R.string.qlottocs_listen_from, "01:05"))
  }

  @Test fun whenTheTimeIsOverNoMinutesAreLeft() {
    var status by mutableStateOf(Playback("a", 1_000, 100_000, rest = Rest.Later(15, Rest.now() + 60_000)))
    var left = -1
    rule.setContent { left = minutesLeft(status.rest) }
    rule.runOnIdle { assertEquals(1, left) }
    status = status.copy(rest = Rest.Never)
    rule.runOnIdle { assertEquals(0, left) }
  }

  @Test fun theOptionsSayWhatCanBeDone() {
    val asked = mutableListOf<Any?>()
    rule.setContent {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            ListeningOptions(true, Playback("a", 1_000, 100_000, silences = true, rest = Rest.Later(30, 0), followed = true), passSilences = false,
              onPassSilences = { asked += it }, onRest = { asked += it }, onDismiss = {})
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    rule.onNodeWithTag("qlisten:silences").performClick()
    rule.onNodeWithTag("qlisten:rest:part").performScrollTo().performClick()
    rule.onNodeWithTag("qlisten:rest:never").performScrollTo().performClick()
    rule.runOnIdle { assertEquals(listOf<Any?>(true, 0, null), asked) }
    assertEquals("25 s", silenceLabel(25_000))
    assertEquals("16 min", silenceLabel(16 * 60_000))
  }
}
