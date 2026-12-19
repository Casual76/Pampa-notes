package dev.pampa.pampanotes.quaderno.library

import android.app.Application
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.quaderno.LibraryLayout
import dev.pampa.pampanotes.ui.theme.PampaTheme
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
class LibraryTypeSelectionTest {
  @get:Rule val rule = createComposeRule()
  private val rows = listOf(NoteInfo(id = "a", folderId = "lab", title = "Luce A"),
    NoteInfo(id = "b", folderId = "lab", title = "Luce B"))
  private val catalog = NotebookCatalog(rows, unreadable = 0)
  private val notes = LibraryNotes(rows)
  private val commands = mutableListOf<Pair<LibraryAction, List<String>>>()

  private fun settle() {
    rule.mainClock.advanceTimeBy(850)
    rule.waitForIdle()
  }

  private fun show(fontScale: Float = 1f) {
    val tree = LibraryPreferences().put("lab", LibraryFolder("Lab")).put("arc", LibraryFolder("Archive")).visit("lab")
    val storage = LibraryStorage(tree, false, false, {}, { error("Unexpected navigation") })
    val extras = LibraryExtras(layout = LibraryLayout.LIST, types = DocumentTypes.available(preview = true))
    rule.setContent {
      PampaTheme(remember { EngineSettings() }) {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
          LibrarySurface(Modifier) {
            LibraryBrowser(storage, catalog, notes, { _, _ -> error("New note") }, {}, {}, {}, { _, _ -> }, {},
              onNewPaged = null, onManage = { ids, action -> commands += action to ids },
              search = { emptySet() }, onAria = null, onTranscribe = null, extras = extras)
          }
        }
      }
    }
    settle()
  }

  private fun tab() = rule.onAllNodesWithText("Fogli").onFirst()
  private fun action(label: String) = rule.onNode((hasText(label) or hasContentDescription(label)) and hasClickAction())

  private fun select() {
    rule.onNodeWithText("Luce A").performSemanticsAction(SemanticsActions.OnLongClick)
    settle()
  }

  @Test fun aTapSentToTheOldTabCannotDismissTheNewSelection() {
    show()
    val point = tab().fetchSemanticsNode().boundsInRoot.center
    rule.mainClock.autoAdvance = false
    rule.onNodeWithText("Luce A").performSemanticsAction(SemanticsActions.OnLongClick)
    rule.mainClock.advanceTimeByFrame()
    rule.onRoot().performTouchInput { click(point) }
    rule.mainClock.autoAdvance = true
    settle()
    action("Sposta").assertIsEnabled().assertIsDisplayed()
    rule.onNodeWithText("Luce A").assertIsDisplayed()
    assertTrue(commands.isEmpty())
  }

  @Test fun changingFromTabsToActionsDoesNotTearDownTheTabBar() {
    show()
    val first = tab().assertIsDisplayed().fetchSemanticsNode().id
    select()
    rule.onAllNodesWithText("Fogli").assertCountEquals(0)
    action("Sposta").assertIsEnabled().assertIsDisplayed()
    action("Annulla").performClick()
    settle()
    assertEquals("The tab was recreated", first, tab().assertIsDisplayed().fetchSemanticsNode().id)
    assertTrue(commands.isEmpty())
    tab().performClick()
    settle()
    rule.onNodeWithText("Luce A").assertDoesNotExist()
    rule.onNodeWithText("Non ancora disponibili").assertIsDisplayed()
  }

  @Test @Config(qualifiers = "it-w360dp-h760dp-mdpi")
  fun anActionAndTheOriginalTabsCanBothBeReachedAtDoubleFontSize() {
    show(2f)
    select()
    action("Sposta").assertIsDisplayed().performClick()
    settle()
    action("Archive").performClick()
    settle()
    action("Sposta qui").performClick()
    settle()
    assertEquals(listOf(LibraryAction.Move("arc") to listOf("a")), commands)
    tab().assertIsDisplayed()
  }
}
