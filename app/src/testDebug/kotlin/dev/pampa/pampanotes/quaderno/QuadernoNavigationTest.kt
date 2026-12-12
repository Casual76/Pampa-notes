package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.OpenedNotes
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** N3 e D55 dal modello vero: cestino, cartelle eliminate, aperture, pagine sopra la biblioteca, Indietro. */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class QuadernoNavigationTest {
  @get:Rule val rule = createComposeRule()
  private val application = ApplicationProvider.getApplicationContext<Application>()
  private val saved = SavedStateHandle()
  private val day = 86_400_000L
  private lateinit var model: QuadernoViewModel
  private lateinit var back: OnBackPressedDispatcher
  private val seed by lazy { NotebookStore(File(application.filesDir, "quaderno")) }

  private fun launch() {
    rule.runOnUiThread { model = QuadernoViewModel(application, saved) }
    rule.setContent {
      back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
      QuadernoApp(model)
    }
    await()
  }

  private fun await() {
    rule.waitUntil(10_000L) {
      org.robolectric.shadows.ShadowLooper.idleMainLooper()
      !model.busy && model.session?.state?.value?.save != SaveState.SAVING
    }
    rule.waitForIdle()
  }

  private fun folders(build: (LibraryPreferences) -> LibraryPreferences) = runBlocking {
    application.libraryPreferences.updateData(build)
  }

  private fun library() = runBlocking { application.libraryPreferences.data.first() }

  private fun note(title: String, folder: String = NoteInfo.ROOT, trashedAt: Long? = null, created: Long = 1_000L) =
    seed.save(NotebookDocument(info = NoteInfo(title = title, folderId = folder, createdAt = created, trashedAt = trashedAt),
      pages = listOf(NotePage(text = PageText(title)))))

  private fun row(text: String) =
    rule.onNode(hasText(text) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

  private fun bytes() = File(application.filesDir, "quaderno").walkTopDown().filter(File::isFile).sumOf(File::length)

  /** N3, accettazione: due sottocartelle e 15 note vanno nel cestino e tornano tutte, con l'«Annulla» pronto. */
  @Test fun aFolderWithTwoSubfoldersAndFifteenNotesGoesToTheTrashAndComesBack() {
    folders {
      LibraryPreferences().put("subject", LibraryFolder("Storia"))
        .put("one", LibraryFolder("Moderna", "subject"))
        .put("two", LibraryFolder("Antica", "subject"))
        .put("keep", LibraryFolder("Fisica"))
        .visit("one")
    }
    val ids = (0 until 15).map { note("Lezione $it", listOf("subject", "one", "two")[it % 3]).info.id }
    val other = note("Onde", "keep").info.id
    launch()
    rule.runOnIdle { model.deleteFolder("subject") }
    await()
    assertNull(model.message)
    val trashed = model.catalog.notes.filter { it.trashedAt != null }
    assertEquals(ids.toSet(), trashed.map { it.id }.toSet())
    assertEquals(1, trashed.map { it.trashedAt }.distinct().size)
    assertNull(model.catalog.notes.single { it.id == other }.trashedAt)
    assertEquals(setOf("subject", "one", "two"), library().folders.filterValues { it.trashedAt != null }.keys)
    assertEquals(listOf(NoteInfo.ROOT), library().lastPath)
    assertNotNull(model.undo)
    rule.runOnIdle { model.restoreFolder("subject") }
    await()
    assertTrue(model.catalog.notes.all { it.trashedAt == null })
    assertTrue(library().folders.values.all { it.trashedAt == null })
  }

  @Test fun restoringOneNoteBringsBackItsFolderButNotTheOthers() {
    folders { LibraryPreferences().put("subject", LibraryFolder("Storia")).put("one", LibraryFolder("Moderna", "subject")) }
    val kept = note("Kant", "one").info.id
    note("Hegel", "subject")
    launch()
    rule.runOnIdle { model.deleteFolder("subject") }
    await()
    rule.runOnIdle { model.manage(listOf(kept), LibraryAction.Restore) }
    await()
    assertNull(model.catalog.notes.single { it.id == kept }.trashedAt)
    assertEquals(1, model.catalog.notes.count { it.trashedAt != null })
    assertFalse(library().inTrash("one"))
  }

  @Test fun theTrashEmptiesItselfAfterThirtyDaysAndByHandFreeingSpace() {
    val old = note("Vecchia", trashedAt = System.currentTimeMillis() - 31 * day).info.id
    val recent = note("Recente", trashedAt = System.currentTimeMillis() - day).info.id
    val alive = note("Viva").info.id
    folders { LibraryPreferences().put("gone", LibraryFolder("Vuota")).trashFolder("gone", System.currentTimeMillis() - 40 * day) }
    application.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE).edit()
      .putString("opened", OpenedNotes().record(old, 1L).record(alive, 2L).encode()).commit()
    launch()
    assertEquals(setOf(recent, alive), model.catalog.notes.map { it.id }.toSet())
    assertFalse("gone" in library().folders)
    val before = bytes()
    rule.runOnIdle { model.emptyTrash() }
    await()
    assertEquals(listOf(alive), model.catalog.notes.map { it.id })
    assertTrue(bytes() < before)
    // Una nota eliminata per sempre esce anche dalle aperture di questo dispositivo.
    assertEquals(setOf(alive), model.device.opened.at.keys)
  }

  @Test fun openingANoteIsRememberedForAllNotesAndItCoversTheWholeLibrary() {
    val first = note("Prima").info.id
    launch()
    rule.runOnIdle { model.open(first) }
    await()
    assertTrue(first in model.device.opened.at)
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).assertDoesNotExist()
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertNull(model.session)
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).assertExists()
  }

  @Test
  @Config(qualifiers = "it-w1280dp-h800dp-mdpi")
  fun onATabletInLandscapeTheNoteCoversTheSidebarAndBackReturnsToIt() {
    val first = note("Prima").info.id
    launch()
    row(application.getString(R.string.qnav_all)).assertIsDisplayed()
    rule.runOnIdle { model.open(first) }
    await()
    row(application.getString(R.string.qnav_all)).assertDoesNotExist()
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertNull(model.session)
    row(application.getString(R.string.qnav_all)).assertIsDisplayed()
  }

  @Test fun settingsOpenOverTheLibraryAndBackReturnsToIt() {
    note("Prima")
    launch()
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).performClick()
    row(application.getString(R.string.qnav_settings)).performClick()
    await()
    assertTrue(model.settingsOpen)
    rule.onNodeWithText(application.getString(R.string.qnav_settings_types)).performClick()
    rule.runOnIdle { assertTrue(model.device.previewTypes) }
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertFalse(model.settingsOpen)
    rule.onAllNodesWithText(application.getString(R.string.qnav_type_sheets)).onFirst().assertExists()
  }

  @Test fun backLeavesTheViewsBeforeLeavingTheApp() {
    folders { LibraryPreferences().put("subject", LibraryFolder("Storia")).put("one", LibraryFolder("Moderna", "subject")).visit("one") }
    note("Kant", "one")
    launch()
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_open_drawer)).performClick()
    row(application.getString(R.string.qnav_all)).performClick()
    rule.waitForIdle()
    // Cassetto chiuso, vista «Tutte le note»: Indietro torna alla cartella, poi a quella sopra, poi esce.
    rule.runOnIdle {
      assertTrue(back.hasEnabledCallbacks())
      back.onBackPressed()
    }
    val all = application.getString(R.string.qnav_all)
    rule.waitUntil(5_000) {
      rule.onAllNodesWithText(all).fetchSemanticsNodes().isEmpty() &&
        rule.onAllNodesWithText("Moderna").fetchSemanticsNodes().isNotEmpty()
    }
    rule.runOnIdle { back.onBackPressed() }
    rule.waitUntil(5_000) { library().currentId == "subject" }
    rule.runOnIdle { back.onBackPressed() }
    rule.waitUntil(5_000) { library().currentId == NoteInfo.ROOT }
    rule.runOnIdle { assertFalse(back.hasEnabledCallbacks()) }
  }

  /** N4, accettazione: dal foglio un'altra nota recente in due tocchi, e Indietro torna alla nota di prima. */
  @Test fun fromANoteAnotherRecentOneIsTwoTapsAwayAndBackReturnsToTheFirst() {
    val first = note("Prima").info.id
    val second = note("Seconda").info.id
    launch()
    rule.runOnIdle { model.open(first) }
    await()
    rule.runOnIdle { model.close() }
    await()
    rule.runOnIdle { model.open(second) }
    await()
    rule.onNodeWithContentDescription(application.getString(R.string.qnav_switch)).performClick()
    rule.waitUntil(5_000) { rule.onAllNodesWithText("Prima").fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText("Prima").performClick()
    await()
    assertEquals(first, model.session?.noteId)
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertEquals(second, model.session?.noteId)
    rule.runOnIdle { back.onBackPressed() }
    await()
    assertNull(model.session)
  }
}
