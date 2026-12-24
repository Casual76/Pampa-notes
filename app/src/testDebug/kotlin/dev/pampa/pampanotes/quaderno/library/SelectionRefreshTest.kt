package dev.pampa.pampanotes.quaderno.library

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.search.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.quaderno.LibraryLayout
import dev.pampa.pampanotes.quaderno.SearchJump
import dev.pampa.pampanotes.ui.theme.PampaTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class SelectionRefreshTest {
  @get:Rule val rule = createComposeRule()
  private var rows by mutableStateOf(listOf(
    NoteInfo(id = "a", folderId = "lab", title = "Luce A", pinned = true, tags = setOf("Esame")),
    NoteInfo(id = "b", folderId = "lab", title = "Luce B"),
    NoteInfo(id = "c", folderId = "arc", title = "Luce C"),
  ))
  private var revision by mutableStateOf(0)
  private val gate = CompletableDeferred<Unit>()
  private val commands = mutableListOf<Pair<LibraryAction, List<String>>>()
  private var unsupported by mutableStateOf(emptySet<String>())
  private val tagged = mutableListOf<List<String>>()
  private var shared: String? = null
  private var jump: SearchJump? = null
  private var started = false
  private var pending by mutableStateOf<String?>(null)

  private fun settle() {
    rule.mainClock.advanceTimeBy(850)
    rule.waitForIdle()
  }

  private fun node(label: String) = rule.onNode((hasContentDescription(label) or hasText(label)) and hasClickAction())

  private fun tap(label: String) {
    node(label).performClick()
    settle()
  }

  private fun start(query: String? = "Luce") {
    val tree = LibraryPreferences().put("lab", LibraryFolder("Lab")).put("arc", LibraryFolder("Archive")).visit("lab")
    val storage = LibraryStorage(tree, false, false, {}, { error("Unexpected navigation") })
    pending = query
    rule.setContent {
      PampaTheme(remember { EngineSettings() }) {
        val input = androidx.compose.ui.platform.LocalInputModeManager.current
        SideEffect { input.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
        val notes = rows
        val catalog = NotebookCatalog(notes, unreadable = 0)
        val extras = LibraryExtras(initialSearchQuery = pending, onConsumeInitialSearch = { pending = null },
          types = DocumentTypes.available(notes = notes), layout = LibraryLayout.LIST, searchRevision = revision,
          unsupported = unsupported, onShare = { shared = it }, onOpenSearchHit = { jump = it },
          onBatchUpdateTags = { ids, _, _ -> tagged += ids },
          searchDetailed = { term, _ ->
            if (revision > 0 || term != "Luce") {
              started = true
              gate.await()
            }
            val hits = notes.filter { it.title.contains(term) }.map {
              SearchHit(it.id, it.folderId, SearchFieldKind.TITLE, SearchSnippet(it.title, 0, term.length))
            }
            SearchResponse(hits, hits.filter { it.noteId == "a" }.map {
              it.copy(field = SearchFieldKind.TRANSCRIPT, recordingId = "audio")
            })
          })
        LibrarySurface(Modifier) {
          LibraryBrowser(storage, catalog, remember(notes) { LibraryNotes(notes) }, { _, _ -> }, {}, {}, {}, { _, _ -> }, {},
            onNewPaged = null, onManage = { ids, action -> commands += action to ids },
            search = { emptySet() }, onAria = null, onTranscribe = null, extras = extras)
        }
      }
    }
    settle()
  }

  /** Lotto BQ · Looking from the widget finds the notes also when the library was on the spreadsheets. */
  @Test fun aSearchFromOutsideLooksAmongTheNotes() {
    rows = rows + NoteInfo(id = "s", folderId = "lab", title = "Conti", kind = dev.pampa.pampanotes.core.quaderno.model.DocumentKind.SHEET)
    start(null)
    tap("Fogli")
    rule.onNodeWithText("Luce A").assertDoesNotExist()
    rule.runOnIdle { pending = "Luce" }
    settle()
    assertNull(pending)
    // Both in its title and in its recording.
    rule.onAllNodesWithText("Luce A").onFirst().assertExists()
  }

  private fun all() {
    rule.onNode(hasSetTextAction()).performImeAction()
    settle()
    tap("Altro")
    tap("Seleziona")
    tap("Seleziona tutto")
  }

  private fun pause() {
    rule.runOnIdle { revision++ }
    settle()
    assertTrue(started)
  }

  private fun resume() {
    rule.runOnIdle { gate.complete(Unit) }
    settle()
  }

  @Test fun refreshingTheSameResultsNeverSubstitutesTheRootForTheChosenDestination() {
    start()
    all()
    tap("Sposta")
    tap("Archive")
    pause()
    rule.onNodeWithText("Sposta qui").assertIsNotEnabled()
    resume()
    tap("Sposta qui")
    assertEquals(listOf(LibraryAction.Move("arc") to listOf("a", "b", "c")), commands)
  }

  @Test fun theDraftSurvivesARefreshAndReorderingOfTheSameRecipients() {
    start()
    all()
    tap("Altro")
    tap("Tag in lotto")
    rule.onNode(hasSetTextAction()).performTextReplacement("BOZZA")
    settle()
    pause()
    rule.runOnIdle { rows = rows.reversed() }
    resume()
    rule.onNode(hasSetTextAction()).assertTextContains("BOZZA")
    rule.runOnIdle { rows = rows.dropLast(1) }
    settle()
    rule.onNodeWithText("Tag sulle note selezionate").assertDoesNotExist()
  }

  @Test fun aRowStillOnScreenBelongsToTheDisplayedSearchTerm() {
    start()
    rule.onNode(hasSetTextAction()).performTextReplacement("Luce C")
    settle()
    assertTrue(started)
    tap("Luce B")
    assertEquals("Luce", jump?.query)
    resume()
  }

  @Test fun aShortcutDuringTheWaitCannotChooseRowsFromThePreviousAnswer() {
    start()
    rule.onNode(hasSetTextAction()).performTextReplacement("Luce C")
    settle()
    rule.onNode(hasSetTextAction()).performImeAction()
    settle()
    fun selectAll(label: String) {
      node(label).performSemanticsAction(SemanticsActions.RequestFocus)
      rule.waitForIdle()
      node(label).assertIsFocused()
      rule.onRoot().performKeyInput {
        keyDown(Key.CtrlLeft)
        pressKey(Key.A)
        keyUp(Key.CtrlLeft)
      }
      settle()
    }
    selectAll("Luce B")
    rule.onNodeWithText("Sposta").assertDoesNotExist()
    resume()
    selectAll("Luce C")
    tap("Altro")
    tap("Duplica")
    assertEquals(listOf(LibraryAction.Duplicate to listOf("c")), commands)
  }

  @Test fun aMenuOpenedBeforeANoteWasLockedCannotInvokeShare() {
    start(null)
    rule.onNodeWithText("Luce A").performSemanticsAction(SemanticsActions.OnLongClick)
    settle()
    tap("Altro")
    rule.runOnIdle { rows = listOf(rows.first().copy(locked = true, tags = emptySet())) + rows.drop(1) }
    settle()
    if (rule.onAllNodesWithText("Condividi").fetchSemanticsNodes().isNotEmpty()) tap("Condividi")
    assertNull(shared)
  }

  private fun selectCurrentFolder() {
    start(null)
    rule.onNodeWithText("Luce A").performSemanticsAction(SemanticsActions.OnLongClick)
    settle()
    tap("Seleziona tutto")
  }

  private fun changeVersionAndTry(label: String) {
    node(label).assertIsDisplayed()
    rule.runOnIdle { unsupported = setOf("a") }
    settle()
    val button = (hasText(label) or hasContentDescription(label)) and hasClickAction() and isEnabled()
    if (rule.onAllNodes(button).fetchSemanticsNodes().isNotEmpty()) rule.onNode(button).performClick()
    settle()
    assertTrue(commands.toString(), commands.isEmpty())
    assertTrue(tagged.isEmpty())
    assertNull(shared)
  }

  @Test fun anIncompatibleUpdateCancelsAnOpenMove() {
    selectCurrentFolder()
    tap("Sposta")
    tap("Archive")
    changeVersionAndTry("Sposta qui")
  }

  @Test fun anIncompatibleUpdateCancelsTrashConfirmation() {
    selectCurrentFolder()
    tap("Cestino")
    changeVersionAndTry("Sposta nel cestino")
  }

  @Test fun anIncompatibleUpdateCancelsTheBatchTagCommand() {
    selectCurrentFolder()
    tap("Altro")
    tap("Tag in lotto")
    rule.onNode(hasSetTextAction()).performTextReplacement("BOZZA")
    settle()
    changeVersionAndTry("Aggiungi tag")
  }

  @Test fun anIncompatibleUpdateCancelsAnOpenDuplicateCommand() {
    selectCurrentFolder()
    tap("Altro")
    changeVersionAndTry("Duplica")
  }

  @Test fun sharingRechecksTheCurrentFormat() {
    start(null)
    rule.onNodeWithText("Luce A").performSemanticsAction(SemanticsActions.OnLongClick)
    settle()
    tap("Altro")
    changeVersionAndTry("Condividi")
  }
}
