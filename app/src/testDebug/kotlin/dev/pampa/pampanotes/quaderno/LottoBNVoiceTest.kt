package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.*
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.mockk
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w400dp-h900dp-mdpi")
class LottoBNVoiceTest {
  @get:Rule val rule = createComposeRule()

  private fun show(content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
    PampaTheme(EngineSettings()) {
      val host = rememberFluidGlassModalHostState()
      val backdrop = rememberGlassBackdrop()
      CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
        Box(Modifier.fillMaxSize()) {
          content()
          FluidGlassModalHost(state = host, backdrop = backdrop)
        }
      }
    }
  }

  private val library = LibraryPreferences(folders = mapOf(
    "analisi" to LibraryFolder("Analisi"), "fisica" to LibraryFolder("Fisica"),
    "orale" to LibraryFolder("Orale", parentId = "analisi"),
  ))

  @Test fun eachNoteOfTheListSaysWhichFolderItIsIn() {
    assertEquals(mapOf("analisi" to "Analisi", "fisica" to "Fisica", "orale" to "Analisi › Orale"), library.folderPaths())
    var picked: String? = null
    val targets = listOf("analisi", "fisica", "orale", NoteInfo.ROOT).mapIndexed { i, folder ->
      NoteInfo(id = "n$i", title = "Lezione 3", folderId = folder)
    }
    show { MoveTargets(targets, library.folderPaths(), { picked = it.id }, {}) }
    rule.onNodeWithText("Analisi · ", substring = true).assertIsDisplayed()
    rule.onNodeWithText("Analisi › Orale · ", substring = true).assertIsDisplayed()
    rule.onNodeWithText("La voce, i segnalibri", substring = true).assertIsDisplayed()
    // Four notes are read at a glance.
    rule.onNode(hasSetTextAction()).assertDoesNotExist()
    rule.onNodeWithText("Fisica · ", substring = true).performClick()
    assertEquals("n1", picked)
  }

  @Test fun aLongListIsSearchedByTitleAndByFolder() {
    val targets = List(300) { NoteInfo(id = "n$it", title = "Lezione $it", folderId = "fisica") } +
      NoteInfo(id = "limite", title = "Il límite di una funzione", folderId = "orale")
    show { MoveTargets(targets, library.folderPaths(), {}, {}) }
    rule.onNodeWithTag("qvoice:move-target:n0").assertIsDisplayed()
    assertTrue("only what is seen is built",
      rule.onAllNodesWithText("Lezione", substring = true).fetchSemanticsNodes().size < 60)
    rule.onNode(hasSetTextAction()).performTextInput("LIMITE")
    rule.waitForIdle()
    rule.onNodeWithTag("qvoice:move-target:limite").assertIsDisplayed()
    rule.onNodeWithTag("qvoice:move-target:n0").assertDoesNotExist()
    rule.onNode(hasSetTextAction()).performTextReplacement("orale")
    rule.waitForIdle()
    rule.onNodeWithTag("qvoice:move-target:limite").assertIsDisplayed()
    rule.onNode(hasSetTextAction()).performTextReplacement("chimica")
    rule.waitForIdle()
    rule.onNodeWithText("Nessuna nota con queste parole.").assertIsDisplayed()
  }

  /** The bar counts from the beginning which was kept: a mark must say the same minute. */
  @Test fun aMarkSaysTheMinuteOfTheBar() {
    val part = RecordingPart("p", Asset("a".repeat(64), 1, "audio/mp4"), 3_600_000, trimStartMs = 300_000, trimEndMs = 3_000_000)
    assertEquals(120_000L, part.heardAt(420_000))
    assertEquals(0L, part.heardAt(1_000))
    assertEquals(2_700_000L, part.heardAt(3_500_000))
    assertEquals(420_000L, part.copy(trimStartMs = 0, trimEndMs = null).heardAt(420_000))
    val note = NotebookDocument(recordings = listOf(Recording(title = "Fisica", parts = listOf(part),
      bookmarks = listOf(Bookmark(label = "Dimostrazione", audio = AudioAnchor("p", 420_000))))))
    show { OutlineSheet(visible = true, note = note, onJump = {}, onDismiss = {}, onJumpVoice = {}) }
    rule.onNodeWithText("Fisica · 02:00").assertIsDisplayed()
  }

  @Test fun theBarSaysThatTheVoiceComesBack() {
    show {
      PlaybackBar(mockk<NotebookPlayer>(relaxUnitFun = true), Playback("p", 100, 1000, waiting = true), false, {})
    }
    rule.onNodeWithText("riparte da sola", substring = true).assertIsDisplayed()
    rule.onNodeWithContentDescription("Riproduci").assertIsEnabled()
  }
}
