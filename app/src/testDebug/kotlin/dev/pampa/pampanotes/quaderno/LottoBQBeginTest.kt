package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.R
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Lotto BQ · From the library and from the widget: quick fingers, and the paper which a folder remembers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LottoBQBeginTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory = File(app.filesDir, "quaderno")
  private val store = NotebookStore(directory)
  private fun until(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + 20_000_000_000L
    while (!done()) { assertTrue(what, System.nanoTime() < end); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2) }
  }
  private fun QuadernoViewModel.settle() = until("settled") { !busy }
  private val model by lazy { QuadernoViewModel(app, SavedStateHandle()).also { it.settle() } }
  private fun notes() = store.catalog().notes
  @After fun clean() { directory.deleteRecursively() }

  @Test fun onlyTheFirstOfTwoTapsCounts() {
    val physics = store.save(NotebookDocument(info = NoteInfo(title = "Fisica"))).info.id
    val latin = store.save(NotebookDocument(info = NoteInfo(title = "Latino"))).info.id
    // While the first note is being read, and then while the library leaves the screen.
    model.open(physics); model.open(latin); model.settle()
    assertEquals(physics, model.session!!.noteId)
    assertNull("nobody is told off for a quick finger", model.message)
    model.open(latin); model.create(NoteInfo.ROOT, Paper.PLAIN); model.createPaged(NoteInfo.ROOT, Paper.PLAIN)
    model.requestPaged(NoteInfo.ROOT, Paper.PLAIN); model.requestTemplate(NoteInfo.ROOT)
    model.settle()
    assertEquals(physics, model.session!!.noteId)
    assertNull(model.message)
    assertNull(model.pagedRequest)
    assertNull(model.templateFolder)
    assertEquals("no empty note is left behind", 2, notes().size)
    model.close(); model.settle()
    model.create(NoteInfo.ROOT, Paper.PLAIN); model.create(NoteInfo.ROOT, Paper.PLAIN); model.settle()
    assertEquals(3, notes().size)
    assertNull(model.message)
  }

  @Test fun theShortcutTouchedTwiceMakesOneNote() {
    model.createFromShortcut(); model.createFromShortcut(); model.settle()
    val first = model.session!!.noteId
    assertEquals(1, notes().size)
    model.createFromShortcut(); model.settle()
    assertEquals(first, model.session!!.noteId)
    // Written on, it is a note: now another one is wanted.
    model.session!!.edit(model.session!!.state.value.page.copy(text = PageText("Appunti")))
    model.createFromShortcut(); model.settle()
    assertNotEquals(first, model.session!!.noteId)
    assertEquals(2, notes().size)
    assertEquals("Appunti", store.load(first).pages.single().text.value)
  }

  @Test fun theDetailsOfANoteDoNotCoverTheNextOne() {
    val note = store.save(NotebookDocument(info = NoteInfo(title = "Fisica"))).info.id
    for (action in listOf<QuadernoViewModel.() -> Unit>({ createFromShortcut() }, { openTemplateFromShortcut() }, { openSearchFromShortcut() })) {
      model.openNoteDetails(note); model.settle()
      assertNotNull(model.noteDetails)
      model.action(); model.settle()
      assertNull(model.noteDetails)
    }
  }

  @Test fun aPdfWithAPasswordSaysSo() {
    val pdf = File(app.cacheDir, "Dispensa.pdf").apply { writeText("%PDF-1.6\n%%EOF") }
    val model = QuadernoViewModel(app, SavedStateHandle(), openPdf = { _, _ ->
      object : NotebookPdf {
        override val count = 1
        override val locked = true
        override suspend fun size(index: Int): IntSize = error("closed")
        override suspend fun render(index: Int, target: IntSize) = error("closed")
        override fun close() = Unit
      }
    }).also { it.settle() }
    val reason = app.getString(R.string.qlottobq_pdf_password)
    model.create(NoteInfo.ROOT, Paper.PLAIN); model.settle()
    assertTrue(runBlocking { model.expectPdf() })
    model.addPdf(Uri.fromFile(pdf)); model.settle()
    assertEquals(reason, model.message)
    assertEquals("the note which was open is still there", 1, notes().size)
    model.dismissMessage(); model.close(); model.settle()
    model.choose(Uri.fromFile(pdf)); model.settle()
    assertEquals(reason, model.message)
  }

  @Test fun aFolderRemembersPlainPaperWhenTheSettingsSayOtherwise() {
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences().put("disegno", LibraryFolder("Disegno")) } }
    val wide = PaperSpacing.STEPS.first { it != PaperSpacing.DEFAULT }
    model.device.chooseDefaultPaper(Paper.RULED); model.device.chooseDefaultSpacing(wide)
    model.create("disegno", Paper.RULED); model.settle()
    model.paper(Paper.PLAIN); model.spacing(PaperSpacing.DEFAULT)
    fun kept() = runBlocking { app.libraryPreferences.data.first() }
    until("remembered") { kept().papers["disegno"] == Paper.PLAIN && kept().spacings["disegno"] == PaperSpacing.DEFAULT }
    assertEquals(Paper.PLAIN, kept().paper("disegno", model.device.defaultPaper))
    assertEquals(PaperSpacing.DEFAULT, kept().spacing("disegno", model.device.defaultSpacing))
    // The one of the settings needs no memory of its own.
    model.paper(Paper.RULED); model.spacing(wide)
    until("forgotten") { "disegno" !in kept().papers && "disegno" !in kept().spacings }
  }
}
