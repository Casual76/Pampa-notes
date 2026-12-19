package dev.pampa.pampanotes.quaderno

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.*
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LottoAALibraryDeviceTest : LongNoteDeviceBench() {
  @get:Rule val rule = createEmptyComposeRule()

  @Test fun aa01OnlyMoveDisplayedFavorites() = probe("AA01", generate = false) {
    val store = NotebookStore(library)
    val prefs = LibraryPreferences().put("lab", LibraryFolder("Lab")).put("arc", LibraryFolder("Archive")).visit("lab")
    val storage = LibraryStorage(prefs, false, false, {}, { error("No navigation expected") })
    val documents = listOf("a", "b").map { id ->
      store.save(NotebookDocument(info = NoteInfo(id = id, folderId = "lab", title = "Optics $id", pinned = id == "a"),
        pages = listOf(NotePage(text = PageText("Letter $id")))))
    }
    val catalog = NotebookCatalog(documents.map { it.info }, unreadable = 0)
    val hits = documents.map {
      SearchHit(it.info.id, "lab", SearchFieldKind.TITLE, SearchSnippet(it.info.title, 0, 6))
    }
    val chosen = AtomicReference<List<String>>()
    val collection = LibraryNotes(catalog.notes)
    val extras = LibraryExtras(initialSearchQuery = "Optics", searchDetailed = { _, _ ->
      SearchResponse(hits, listOf(hits[0].copy(field = SearchFieldKind.TRANSCRIPT, recordingId = "voice")))
    })
    var select = ""
    var selectAll = ""
    fun click(label: String) {
      val button = (hasText(label) or hasContentDescription(label)) and hasClickAction() and
        !SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
      rule.onNode(button).performClick()
      rule.waitForIdle()
    }
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      // Deliver the empty host's focus event before the first Compose layout.
      rule.waitUntil(60_000L) {
        var focused = false
        scenario.onActivity { focused = it.hasWindowFocus() }
        focused
      }
      report("phase=focused")
      scenario.onActivity { activity ->
        activity.setContent {
          PampaTheme(remember { EngineSettings() }) {
            val labels = rememberSelectionLabels()
            select = labels.select
            selectAll = labels.selectAll
            LibrarySurface(Modifier) {
              LibraryBrowser(storage, catalog, collection, { _, _ -> }, {}, {}, {}, { _, _ -> }, {},
                onNewPaged = null, onManage = { ids, action ->
                  assertEquals(LibraryAction.Move("arc"), action)
                  chosen.set(ids)
                }, search = { emptySet() }, onAria = null, onTranscribe = null, extras = extras)
            }
          }
        }
      }
      rule.waitUntil(60_000L) { rule.onAllNodesWithText("Optics b").fetchSemanticsNodes().isNotEmpty() }
      report("phase=results")
      click(context.getString(R.string.qlottoe_filter_pinned))
      rule.onNodeWithText("Optics b").assertDoesNotExist()
      rule.onNode(hasSetTextAction()).performImeAction()
      rule.waitForIdle()
      click(context.getString(R.string.qlibrary_more))
      click(select)
      rule.onNodeWithText("Optics b").assertDoesNotExist()
      click(selectAll)
      report("phase=selection")
      click(context.getString(R.string.qlibrary_move_notes))
      click("Archive")
      click(context.getString(R.string.qlibrary_move_here))
      assertEquals(listOf("a"), chosen.get())
    }
    for (id in chosen.get()) {
      val doc = store.load(id)
      store.save(doc.copy(info = doc.info.copy(folderId = "arc")))
    }
    val reopened = NotebookStore(library)
    assertEquals("arc", reopened.load("a").info.folderId)
    assertEquals(documents[0].pages, reopened.load("a").pages)
    assertEquals(documents[1], reopened.load("b"))
    report("phase=verified notes=2 hits=3 selected=1 reopened=2")
  }
}
