package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class LibraryVisitTest {
  @get:Rule val rule = createComposeRule()
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val models = ViewModelStore()
  private lateinit var model: QuadernoViewModel

  @After fun close() {
    rule.runOnUiThread { models.clear() }
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun ready(condition: () -> Boolean = { true }) {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy && condition()
    }
    rule.waitForIdle()
  }

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance()
      .getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }

  private val restoration by lazy { androidx.compose.ui.test.junit4.StateRestorationTester(rule) }

  private fun show(note: NotebookDocument): NotebookDocument {
    val stored = NotebookStore(File(app.filesDir, "quaderno")).save(note)
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    rule.runOnUiThread { model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java] }
    restoration.setContent { QuadernoApp(model) }
    ready { model.searchRevision > 0 }
    return stored
  }

  private fun button(label: Int) = rule.onNodeWithContentDescription(app.getString(label))
  private fun findFromLibrary(term: String, badge: String) {
    button(R.string.qlibrary_search).performClick()
    rule.onNode(hasSetTextAction()).performTextReplacement(term)
    visit(badge)
  }

  private fun visit(label: String) {
    ready { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText(label).performScrollTo().performClick()
    awaitVisit()
  }

  private fun awaitVisit() {
    // Publishing the session schedules the editor with Compose. Drain
    // that transition before waiting for its effect to consume the jump.
    ready { model.session != null }
    ready { model.pendingSearchJump == null }
    rule.runOnIdle { assertEquals(model.session?.noteId, sheet().noteId) }
  }

  @Test fun anExactTableHitDoesNotSelectTheSimilarWordInTheBody() {
    val body = "ambra verde\n"
    val table = TextTable("t", body.lastIndex, listOf(listOf("esempio", "", "ambra viola")))
    val stored = show(NotebookDocument(info = NoteInfo(id = "c", title = "Colori"), paginated = true, pages = listOf(
      NotePage(id = "a"), NotePage(id = "b", text = PageText(body, tables = listOf(table))),
    )))
    findFromLibrary("ambra viola", app.getString(R.string.qsearch_badge_page, 2))
    rule.onNodeWithText(app.getString(R.string.qn6_table_cell_label, 1, 3)).assertIsDisplayed()
    rule.runOnIdle {
      val shown = sheet()
      assertEquals("b", shown.page.id)
      assertTrue(shown.readingMark.visible)
      assertFalse(shown.editor.isFocused)
      assertEquals(shown.editor.selectionStart, shown.editor.selectionEnd)
      assertFalse(checkNotNull(model.session).state.value.canUndo)
      assertEquals(stored, checkNotNull(model.session).state.value.document)
    }
    button(R.string.qsearch_jump_clear).performClick()
    rule.runOnIdle { assertFalse(sheet().readingMark.visible) }
  }

  @Test fun allNotesSearchPreservesReadingModeThroughTheLibrary() {
    val text = "Riga\n".repeat(90) + "quarzo rarissimo"
    val page = NotePage(id = "p", height = 5600f, text = PageText(text))
    show(NotebookDocument(info = NoteInfo(id = "c", title = "Geologia"), pages = listOf(page)))
    rule.runOnIdle { model.open("c") }
    ready { model.session != null }
    button(R.string.qtools_keyboard).performScrollTo().performClick()
    button(R.string.qn_reading).performClick()
    button(R.string.qn_options).performClick()
    rule.onNodeWithText(app.getString(R.string.qn_find)).performScrollTo().performClick()
    rule.onNode(hasSetTextAction()).performTextInput("quarzo")
    rule.onNodeWithText(app.getString(R.string.qsearch_all_notes)).performScrollTo().performClick()
    ready { model.session == null }
    visit(app.getString(R.string.qsearch_badge_page, 1))
    button(R.string.qn_reading_leave).assertIsDisplayed()
    rule.runOnIdle {
      val shown = sheet()
      assertTrue(shown.readingOnly)
      assertFalse(shown.editor.isFocused)
      assertTrue(shown.readingMark.visible)
      assertTrue(shown.visibleCenter().y > 1400)
      assertEquals(text, shown.page.text.value)
    }
  }

  @Test fun aLongVoiceResultOpensTheMatchedPassageAndNeverStartsPlayback() {
    val end = "caffe\u0300 lunare"
    val version = RecordingVersion(id = "v", text = "onda\n".repeat(16_000) + end, model = "Locale")
    val rec = Recording(id = "r", title = "Fisica", parts = emptyList(), versions = listOf(version), currentVersion = version.id)
    show(NotebookDocument(info = NoteInfo(id = "n", title = "Lezione"), pages = listOf(NotePage(text = PageText("Appunti"))),
      recordings = listOf(rec)))
    findFromLibrary("caffè lunare", "Lezione")
    ready { rule.onAllNodesWithText(end, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText(end, useUnmergedTree = true).assertIsDisplayed()
    rule.runOnIdle {
      val mark = requireNotNull(model.voiceEdits.searchMark)
      assertEquals(80_000, mark.start)
      assertEquals(80_000 + end.length, mark.end)
      assertEquals("v", mark.versionId)
      assertNull(model.player.state.value.partId)
      assertFalse(sheet().editor.isFocused)
    }
  }

  @Test fun aStaleTargetCannotReplaceThePageAtItsOldOrdinal() {
    val old = NotePage(id = "old", text = PageText("quarzo"))
    val doc = show(NotebookDocument(info = NoteInfo(id = "n", title = "Strati"), paginated = true,
      pages = listOf(NotePage(id = "a"), old)))
    val hit = runBlocking { model.searchDetailed("quarzo").noteHits.single() }
    model.store.save(doc.copy(pages = listOf(doc.pages.first(), old.copy(id = "different"))))
    rule.runOnIdle { model.openFromSearch(SearchJump.fromHit(hit, "quarzo")) }
    awaitVisit()
    rule.runOnIdle {
      assertEquals("a", checkNotNull(model.session).state.value.page.id)
      assertFalse(sheet().readingMark.visible)
      assertFalse(sheet().editor.isFocused)
    }
  }

  @Test fun aSecondOpenDuringTheTransitionCannotPublishANewRequestForTheWrongSession() {
    val page = NotePage(id = "p", text = PageText("quarzo rarissimo"))
    NotebookStore(File(app.filesDir, "quaderno")).save(NotebookDocument(info = NoteInfo(id = "b", title = "Seconda"),
      pages = listOf(page.copy(id = "q"))))
    show(NotebookDocument(info = NoteInfo(id = "a", title = "Prima"), pages = listOf(page)))
    val hits = runBlocking { model.searchDetailed("quarzo").noteHits.associateBy { it.noteId } }
    val first = SearchJump.fromHit(hits.getValue("a"), "quarzo")
    val next = SearchJump.fromHit(hits.getValue("b"), "quarzo")
    rule.runOnIdle { model.openFromSearch(first) }
    awaitVisit()
    rule.runOnIdle { model.openFromSearch(next) }
    ready()
    assertNull(model.pendingSearchJump)
    assertEquals("a", model.session?.noteId)
    rule.runOnIdle {
      assertEquals("p", sheet().page.id)
      assertTrue(sheet().readingMark.visible)
    }
  }

  @Test fun changingPageRetiresTheCellAddressAsWellAsTheMark() {
    val cell = TextTable("t", 0, listOf(listOf("opale")))
    val pages = listOf(NotePage(id = "p", text = PageText("\n", tables = listOf(cell))), NotePage(id = "q"))
    show(NotebookDocument(info = NoteInfo(id = "n", title = "Rocce"), paginated = true, pages = pages))
    findFromLibrary("opale", app.getString(R.string.qsearch_badge_page, 1))
    val label = app.getString(R.string.qn6_table_cell_label, 1, 1)
    rule.onNodeWithText(label).assertIsDisplayed()
    rule.runOnIdle { requireNotNull(model.session).showPage(1) }
    ready()
    rule.onNodeWithText(label).assertDoesNotExist()
    rule.runOnIdle { assertFalse(sheet().readingMark.visible) }
  }

  @Test fun rotatingTheSheetKeepsTheMarkWithoutReopeningTheKeyboard() {
    val page = NotePage(id = "p", height = 6500f, text = PageText("riga\n".repeat(90) + "quarzo rarissimo"))
    show(NotebookDocument(info = NoteInfo(id = "n", title = "Appunti"), pages = listOf(page)))
    rule.runOnIdle { model.open("n") }
    ready { model.session != null }
    button(R.string.qtools_keyboard).performScrollTo().performClick()
    rule.runOnIdle { model.searchAllNotesFromEditor("quarzo") }
    ready { model.session == null }
    visit(app.getString(R.string.qsearch_badge_page, 1))
    rule.runOnIdle { assertTrue(sheet().readingMark.visible) }
    restoration.emulateSavedInstanceStateRestore()
    ready()
    rule.runOnIdle {
      assertFalse(sheet().editor.hasFocus())
      assertTrue(sheet().readingMark.visible)
      assertTrue(sheet().visibleCenter().y > 1400)
    }
    button(R.string.qsearch_jump_clear).performClick()
    restoration.emulateSavedInstanceStateRestore()
    ready()
    rule.runOnIdle { assertFalse(sheet().readingMark.visible) }
  }
}
