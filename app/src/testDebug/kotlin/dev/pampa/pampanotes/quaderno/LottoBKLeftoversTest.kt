package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto BK · What a restore leaves behind when it stops, or when it is done again; a table which goes away under its sheet. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoBKLeftoversTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  @get:Rule val temp = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val pass = "frase-segreta-bk"

  private fun note(id: String, text: String, info: NoteInfo.() -> NoteInfo = { this }) =
    NotebookDocument(info = NoteInfo(id = id, title = id).info(), pages = listOf(NotePage(text = PageText(text))))

  private fun capture(store: NotebookStore, folders: LibraryPreferences = LibraryPreferences()) = temp.newFolder().also {
    LocalBackupManager.captureToDirectory(it, temp.newFolder(), store, folders, pass.toCharArray())
  }

  private fun restore(from: File, into: NotebookStore, folders: (LibraryPreferences) -> Unit = {}) =
    LocalBackupManager.restoreFromDirectory(from, temp.newFolder(), into, pass.toCharArray(), beforeNotes = folders,
      localProtectionReady = { true })

  @Test fun theFoldersAreThereBeforeTheFirstNote() {
    val source = NotebookStore(temp.newFolder())
    for (id in listOf("a", "b")) source.save(note(id, id) { copy(folderId = "fisica") })
    val backup = capture(source, LibraryPreferences(mapOf("fisica" to LibraryFolder("Fisica"))))
    val local = NotebookStore(temp.newFolder())
    var given = 0
    restore(backup, local) { folders ->
      given++
      assertEquals("Fisica", folders.folders.getValue("fisica").name)
      assertTrue("no note without its folder", local.list().isEmpty())
    }
    assertEquals(1, given)
    assertEquals(2, local.list().size)
  }

  @Test fun theSameRestoreAgainAddsNoSecondCopy() {
    val source = NotebookStore(temp.newFolder())
    source.save(note("cambiata", "Prima"))
    source.save(note("rovinata", "Leggibile"))
    source.save(note("cestinata", "Vecchia") { copy(trashedAt = 1_000L) })
    val backup = capture(source)
    val dir = temp.newFolder()
    val local = NotebookStore(dir)
    local.save(note("cambiata", "Dopo"))
    local.save(note("cestinata", "Di oggi"))
    File(dir, "rovinata.pn").writeText("non è uno zip")
    fun texts() = local.list().map { local.load(it.id).pages.single().text.value }.sorted()

    assertEquals(3, restore(backup, local).restoredNotes)
    val once = listOf("Di oggi", "Dopo", "Leggibile", "Prima", "Vecchia")
    assertEquals(once, texts())
    assertEquals(3, restore(backup, local).restoredNotes)
    assertEquals("nothing is added", once, texts())

    // A copy which was changed since is a note of its own: the version of the backup comes back next to it.
    val copy = local.list().single { local.load(it.id).pages.single().text.value == "Prima" }
    local.save(local.load(copy.id).let { it.copy(pages = listOf(it.pages.single().copy(text = PageText("Prima, corretta")))) })
    restore(backup, local)
    assertEquals((once + "Prima, corretta").sorted(), texts())
  }

  @Test fun aTableWhichGoesAwayUnderItsSheetIsSaid() {
    SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }).run {
      start()
      val table = TextTable(offset = 0, rows = listOf(listOf("a", "b")))
      open(model.store.save(NotebookDocument(info = NoteInfo(title = "Tabella", folderId = NoteInfo.ROOT),
        pages = listOf(NotePage(id = "foglio", text = PageText("\n", tables = listOf(table)))))))
      fun page() = model.session!!.state.value.page
      rule.runOnUiThread { editor().onEditTable("foglio", table.id) }; settle()
      rule.onNodeWithText(app.getString(R.string.qn6_table_edit_title)).assertExists()
      assertNull(model.message)
      rule.runOnUiThread { model.session!!.editFrom(page(), page().copy(text = PageText("\n"))) }; settle()
      rule.onNodeWithText(app.getString(R.string.qn6_table_edit_title)).assertDoesNotExist()
      assertEquals(app.getString(R.string.qlottobk_table_gone), model.message)
      assertNull(model.editorDrafts.tableRows)
    }
  }
}
