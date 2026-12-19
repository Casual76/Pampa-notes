package dev.pampa.pampanotes.quaderno

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.quaderno.library.*
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LottoADToolbarDeviceTest : LongNoteDeviceBench() {
  @get:Rule val rule = createEmptyComposeRule()

  @Test fun ad01KeepTheTabBarThroughSelection() = probe("AD01", generate = false) {
    val tree = LibraryPreferences().put("lab", LibraryFolder("Lab")).visit("lab")
    val storage = LibraryStorage(tree, false, false, {}, { error("Unexpected navigation") })
    val notes = listOf(NoteInfo(id = "x", title = "Optics", folderId = "lab"))
    val catalog = NotebookCatalog(notes, unreadable = 0)
    val collection = LibraryNotes(notes)
    val extras = LibraryExtras(types = DocumentTypes.available(preview = true), layout = LibraryLayout.LIST)
    val tab = context.getString(R.string.qnav_type_sheets)
    fun tabs() = rule.onAllNodesWithText(tab)
    fun action(id: Int) = context.getString(id).let { (hasText(it) or hasContentDescription(it)) and hasClickAction() }
    fun waitForTabs() = rule.waitUntil(60_000L) { tabs().fetchSemanticsNodes().isNotEmpty() }

    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      rule.waitUntil(60_000L) {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        focused
      }
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(remember { EngineSettings() }) {
            LibrarySurface(Modifier) {
              LibraryBrowser(storage, catalog, collection, { _, _ -> error("New note") }, {}, {}, {}, { _, _ -> }, {},
                onNewPaged = null, onManage = { _, _ -> error("Unexpected edit") }, search = { emptySet() },
                onAria = null, onTranscribe = null, extras = extras)
            }
          }
        }
      }
      waitForTabs()
      val first = tabs().onFirst().assertIsDisplayed().fetchSemanticsNode().id
      rule.onNodeWithText("Optics").performSemanticsAction(SemanticsActions.OnLongClick)
      val cancel = action(R.string.qlibrary_cancel)
      rule.waitUntil(60_000L) { rule.onAllNodes(cancel).fetchSemanticsNodes().isNotEmpty() }
      rule.waitForIdle()
      tabs().assertCountEquals(0)
      rule.onNode(action(R.string.qlibrary_move_notes)).assertIsEnabled().assertIsDisplayed()
      rule.onNode(cancel).performClick()
      waitForTabs()
      assertEquals(first, tabs().onFirst().assertIsDisplayed().fetchSemanticsNode().id)
      tabs().onFirst().performClick()
      rule.waitForIdle()
      rule.onNodeWithText(context.getString(R.string.qnav_type_soon)).assertIsDisplayed()
      rule.onNodeWithText("Optics").assertDoesNotExist()
      report("phase=verified notes=1 tabs=3 sameTab=1 actions=1")
    }
  }
}
