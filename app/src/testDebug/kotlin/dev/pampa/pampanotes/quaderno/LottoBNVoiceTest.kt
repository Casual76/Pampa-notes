package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.editor.*
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import kotlinx.coroutines.runBlocking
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
    val monday = 1_765_800_000_000L
    val day = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.ITALIAN)
    val targets = listOf("analisi", "fisica", "orale", NoteInfo.ROOT).mapIndexed { i, folder ->
      NoteInfo(id = "n$i", title = "Lezione 3", folderId = folder, createdAt = monday, updatedAt = monday + i * 86_400_000L)
    }
    show { MoveTargets(targets, library.folderPaths(), { picked = it.id }, {}) }
    rule.onNodeWithText("Analisi · " + day.format(java.util.Date(monday))).assertIsDisplayed()
    rule.onNodeWithText("Analisi › Orale · " + day.format(java.util.Date(monday + 2 * 86_400_000L))).assertIsDisplayed()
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

  @Test fun whatARowSaysCanBeLookedFor() {
    val long = "Termodinamica " + "e statistica ".repeat(46) + "quantistica"
    val targets = List(12) { NoteInfo(id = "n$it", title = "Lezione $it", folderId = "fisica") } +
      NoteInfo(id = "vuoto", title = "", folderId = "fisica") + NoteInfo(id = "lungo", title = long, folderId = "fisica") +
      // Names which the list could be using for itself.
      NoteInfo(id = "sciolta", title = "Spesa") + NoteInfo(id = "detail", title = "Uno") + NoteInfo(id = "search", title = "Due")
    assertTrue(long.length > 512)
    show { MoveTargets(targets, library.folderPaths(), {}, {}) }
    for ((words, id) in listOf("senza titolo" to "vuoto", "QUANTISTICA" to "lungo", "Note" to "sciolta")) {
      rule.onNode(hasSetTextAction()).performTextReplacement(words)
      rule.waitForIdle()
      rule.onNodeWithTag("qvoice:move-target:$id").assertIsDisplayed()
      rule.onNodeWithTag("qvoice:move-target:n0").assertDoesNotExist()
    }
  }

  /** The keyboard is open and the text is twice as large: the notes are still there to be chosen. */
  @Test fun theNotesCanBeReachedInALowWindowWithLargeText() {
    var picked: String? = null
    val targets = List(12) { NoteInfo(id = "n$it", title = "Lezione $it", folderId = "fisica") }
    show {
      CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
        Box(Modifier.width(400.dp).height(330.dp)) { MoveTargets(targets, library.folderPaths(), { picked = it.id }, {}) }
      }
    }
    val list = rule.onNode(hasScrollToIndexAction())
    list.assertHeightIsAtLeast(96.dp)
    list.performScrollToNode(hasTestTag("qvoice:move-target:n7"))
    rule.onNodeWithTag("qvoice:move-target:n7").assertIsDisplayed().performClick()
    assertEquals("n7", picked)
    rule.onNodeWithText("Annulla").assertIsDisplayed()
  }

  /** Cut half a second, and two words of different seconds fall in the same one: the milliseconds tell them apart. */
  @Test fun twoWordsOfTheSameSecondAreToldApartAfterACut() {
    val part = RecordingPart("p", Asset("a".repeat(64), 1, "audio/mp4"), 60_000, trimStartMs = 500)
    val note = NotebookDocument(recordings = listOf(Recording(title = "Fisica", parts = listOf(part))))
    show { JumpToAudio(note, listOf(AudioAnchor("p", 8_900), AudioAnchor("p", 9_100)), {}, {}) }
    rule.onNodeWithText("00:08,400", substring = true).assertIsDisplayed()
    rule.onNodeWithText("00:08,600", substring = true).assertIsDisplayed()
  }

  @Test fun twoWordsWhichWereCutAwayAreOneChoice() {
    val part = RecordingPart("p", Asset("a".repeat(64), 1, "audio/mp4"), 60_000, trimStartMs = 10_000)
    val note = NotebookDocument(recordings = listOf(Recording(title = "Fisica", parts = listOf(part))))
    val moments = listOf(AudioAnchor("p", 8_000), AudioAnchor("p", 9_000), AudioAnchor("p", 20_000))
    assertEquals(listOf(moments[0], moments[2]), note.reachable(moments))
    show { JumpToAudio(note, moments, {}, {}) }
    rule.onAllNodesWithText("00:00", substring = true).assertCountEquals(1)
    rule.onNodeWithText("00:10", substring = true).assertIsDisplayed()
  }

  /** The finger can touch an old word while the disk is still busy: it is silenced when nothing more can be asked. */
  @Test fun whatWasPlayingIsStoppedJustBeforeTheMicrophone() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val store = NotebookStore(File(app.filesDir, "quaderno"))
    val session = NotebookSession(store.save(NotebookDocument()), store::save)
    var stopped = 0
    runBlocking {
      NotebookRecording(app, store).begin(session, quiet = {
        stopped++
        assertNotNull("no word can be played from here", session.state.value.document.draft)
        assertEquals(MicPhase.IDLE, NotebookCapture.state.value.phase)
      })
    }
    assertEquals(1, stopped)
    // Without the permission the microphone gives up, and as in the app it is left free.
    NotebookCapture.release(session.state.value.document.draft!!.partId)
    assertEquals(MicPhase.IDLE, NotebookCapture.state.value.phase)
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
    var asked: AudioAnchor? = null
    show { OutlineSheet(visible = true, note = note, onJump = {}, onDismiss = {}, onJumpVoice = { asked = it }) }
    rule.onNodeWithText("Fisica · 02:00").assertIsDisplayed().performClick()
    rule.runOnIdle { assertEquals("the file is still asked for its own time", 420_000L, asked?.startMs) }
  }

  @Test fun theBarSaysThatTheVoiceComesBack() {
    val player = mockk<NotebookPlayer>(relaxUnitFun = true)
    show { PlaybackBar(player, Playback("p", 100, 1000, waiting = true, wanted = true), false, {}) }
    rule.onNodeWithText("riparte da sola", substring = true).assertIsDisplayed()
    rule.onNodeWithContentDescription("Riproduci").assertIsEnabled().performClick()
    verify(exactly = 1) { player.resume() }
  }

  /** What the button shows is what it asks, also when the voice stopped a moment before the finger. */
  @Test fun theBarAsksForWhatItShows() {
    val player = mockk<NotebookPlayer>(relaxUnitFun = true)
    show { PlaybackBar(player, Playback("p", 100, 1000, playing = true, wanted = true), false, {}) }
    rule.onNodeWithContentDescription("Metti in pausa").performClick()
    verify(exactly = 1) { player.pause() }
    verify(exactly = 0) { player.resume() }
  }
}
