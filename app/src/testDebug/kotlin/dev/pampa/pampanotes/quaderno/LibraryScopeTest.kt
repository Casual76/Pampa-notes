package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.NoteSort
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.flow.first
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
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class LibraryScopeTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(File(app.filesDir, "quaderno")) }
  private val models = ViewModelStore()
  private lateinit var model: QuadernoViewModel
  private lateinit var back: OnBackPressedDispatcher
  private val restore = StateRestorationTester(rule)
  private val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

  @After fun close() {
    rule.runOnUiThread { models.clear() }
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  private fun note(id: String, title: String, pinned: Boolean = false, number: Int = 1, tags: Set<String> = emptySet()) =
    store.save(NotebookDocument(info = NoteInfo(id = id, title = title, folderId = "lab", pinned = pinned,
      createdAt = 1_700_000_000_000L + number, tags = tags),
      pages = listOf(NotePage(text = PageText("Appunti di $title")))))

  private fun launch() {
    runBlocking {
      app.libraryPreferences.updateData {
        LibraryPreferences().put("sci", LibraryFolder("Scienze")).put("lab", LibraryFolder("Laboratorio", "sci"))
          .put("arc", LibraryFolder("Archivio")).visit("lab").withSort("lab", NoteSort.TITLE)
      }
    }
    val factory = viewModelFactory { initializer { QuadernoViewModel(app, SavedStateHandle()) } }
    rule.runOnUiThread { model = ViewModelProvider(models, factory)[QuadernoViewModel::class.java] }
    ready()
    restore.setContent {
      back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
      QuadernoApp(model)
    }
    ready()
  }

  private fun path() = runBlocking { app.libraryPreferences.data.first().lastPath }

  private fun ready() {
    rule.waitUntil(20_000L) {
      ShadowLooper.idleMainLooper()
      !model.busy
    }
    rule.mainClock.advanceTimeBy(800)
    rule.waitForIdle()
    assertNull(model.message)
  }

  private fun exists(label: String) = rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()

  private fun see(label: String) {
    rule.waitUntil(15_000L) { exists(label) }
    ready()
    rule.onAllNodesWithText(label).onFirst().assertIsDisplayed()
  }

  private fun tap(label: String) {
    rule.onNode((hasContentDescription(label) or hasText(label)) and hasClickAction()).performClick()
    ready()
  }

  private fun filterFavorites() {
    launch()
    see("Ottica A")
    tap("Cerca in tutte le note")
    rule.onNode(hasSetTextAction()).performTextReplacement("Ottica")
    see("Titolo")
    see("Ottica B")
    tap("Preferiti")
    rule.waitUntil(10_000L) { !exists("Ottica B") }
    see("Ottica A")
  }

  @Test fun selectAllAndMoveNeverIncludeATitleExcludedByTheFilter() {
    val first = note("a", "Ottica A", pinned = true)
    val hidden = note("b", "Ottica B", number = 2)
    filterFavorites()
    rule.onNode(hasSetTextAction()).performImeAction()
    ready()
    tap("Altro")
    tap("Seleziona")
    assertFalse(exists("Ottica B"))
    tap("Seleziona tutto")
    tap("Sposta")
    tap("Archivio")
    tap("Sposta qui")
    rule.waitUntil(10_000L) { store.load("a").info.folderId == "arc" }
    ready()
    assertEquals(first.pages, store.load("a").pages)
    assertEquals(hidden, store.load("b"))
  }

  @Test fun restorationAndBackKeepTheFilterButANewGlobalSearchStartsFresh() {
    note("a", "Ottica A", pinned = true)
    note("b", "Ottica B", number = 2)
    filterFavorites()
    restore.emulateSavedInstanceStateRestore()
    ready()
    see("Titolo")
    see("Ottica A")
    assertFalse(exists("Ottica B"))
    tap("Ottica A")
    rule.runOnIdle { back.onBackPressed() }
    ready()
    see("Titolo")
    assertFalse(exists("Ottica B"))
    tap("Ottica A")
    tap("Opzioni della nota")
    tap("Trova nel testo")
    rule.onNode(hasSetTextAction() and hasText("Ottica")).performTextReplacement("Ottica B")
    ready()
    rule.onNodeWithText("Cerca in tutte le note").performScrollTo().performClick()
    ready()
    see("Ottica B")
    see("Titolo")
    assertFalse(exists("Azzera filtri"))
  }

  @Test fun tagViewSurvivesRecreationWithoutSavingTheLabelInTheSystemBundle() {
    note("a", "Prismi", tags = setOf("Esame"))
    note("b", "Onde", number = 2)
    launch()
    see("Prismi")
    tap("Apri cartelle e viste")
    rule.onNode(hasText("Esame") and tab).performClick()
    ready()
    see("Prismi")
    assertFalse(exists("Onde"))
    restore.emulateSavedInstanceStateRestore()
    ready()
    see("Prismi")
    assertFalse(exists("Onde"))
  }

  @Test @Config(qualifiers = "it-w1280dp-h800dp-mdpi")
  fun editingAnotherFolderKeepsTheOpenChildEvenIfItsParentMoves() {
    note("a", "Spettri")
    launch()
    see("Spettri")
    val original = listOf(NoteInfo.ROOT, "sci", "lab")
    fun menu(title: String) {
      rule.onNode(hasText(title) and tab).performSemanticsAction(SemanticsActions.OnLongClick)
      ready()
    }
    menu("Archivio")
    tap("Sposta cartella")
    see("Sposta qui")
    rule.runOnIdle { back.onBackPressed() }
    ready()
    assertEquals(original, path())
    see("Spettri")
    menu("Scienze")
    tap("Modifica cartella")
    rule.onNode(hasSetTextAction()).performTextReplacement("Fisica")
    tap("Salva")
    see("Fisica")
    assertEquals(original, path())
    see("Spettri")
    menu("Fisica")
    tap("Sposta cartella")
    rule.onNode(hasText("Archivio") and hasClickAction() and !tab).performClick()
    ready()
    tap("Sposta qui")
    rule.waitUntil(10_000L) { path() == listOf(NoteInfo.ROOT, "arc", "sci", "lab") }
    see("Spettri")
  }

  @Test fun aLongPressChangesTheChildPaperWithoutOpeningTheChild() {
    note("a", "Spettri")
    launch()
    see("Spettri")
    tap("Scienze")
    see("Laboratorio")
    rule.onNode(hasText("Laboratorio") and !tab).performSemanticsAction(SemanticsActions.OnLongClick)
    ready()
    tap("Carta per nuove note")
    tap("A puntini")
    tap("Fine")
    val prefs = runBlocking { app.libraryPreferences.data.first() }
    assertEquals(Paper.DOTS, prefs.paper("lab", Paper.PLAIN))
    assertEquals(Paper.PLAIN, prefs.paper("sci", Paper.PLAIN))
    assertEquals("sci", prefs.currentId)
    see("Laboratorio")
    assertFalse(exists("Spettri"))
  }

  @Test fun folderSwitcherCanReachTheOldestOfMoreThanTwelveNotes() {
    for (number in 10..23) note("n$number", "Unità $number", number = number)
    launch()
    see("Unità 11")
    tap("Unità 11")
    tap("Altre note recenti")
    tap("In questa cartella")
    see("Unità 23")
    rule.onNode(hasScrollToIndexAction() and hasAnyDescendant(hasText("Unità 23")))
      .performScrollToIndex(12)
    tap("Unità 10")
    assertEquals("n10", model.session?.noteId)
  }

  @Test fun theOnlyTaggedResultRemainsReachableBeyondTheFirstTwoHundredTitles() {
    note("z", "Luce", pinned = true, tags = setOf("Esame"))
    for (number in 1..202) note("n$number", "Luce", number = number)
    launch()
    see("Luce")
    tap("Cerca in tutte le note")
    rule.onNode(hasSetTextAction()).performTextReplacement("Luce")
    see("Titolo")
    val response = runBlocking { model.searchDetailed("Luce") }
    assertEquals(200, response.noteHits.size)
    assertTrue(response.noteHits.none { it.noteId == "z" })
    tap("#Esame")
    see("Titolo")
    // The title also occurs in the search bar.
    rule.onNode(hasText("Luce") and hasClickAction() and !hasSetTextAction()).performClick()
    ready()
    assertEquals("z", model.session?.noteId)
  }

  @Test fun aFreshSearchFromTheShortcutClosesAPreviousFolderMenu() {
    note("a", "Spettri")
    launch()
    see("Spettri")
    tap("Scienze")
    see("Laboratorio")
    rule.onNode(hasText("Laboratorio") and !tab).performSemanticsAction(SemanticsActions.OnLongClick)
    ready()
    see("Sposta cartella")
    rule.runOnIdle { model.openSearchFromShortcut() }
    ready()
    rule.onNode(hasSetTextAction()).assertIsDisplayed()
    assertFalse(exists("Sposta cartella"))
    assertEquals("sci", path().last())
  }
}
