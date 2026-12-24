package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.library.LibraryAction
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

  @Test fun aNoteClosedAndOpenedAgainIsNotASecondTouch() {
    model.createFromShortcut(); model.settle()
    val first = model.session!!.noteId
    model.close(); model.settle()
    model.open(first); model.settle()
    model.createFromShortcut(); model.settle()
    assertNotEquals("another one was asked for", first, model.session!!.noteId)
    assertEquals(2, notes().size)
  }

  private fun QuadernoViewModel.indexed(word: String) = runBlocking { searchDetailed(word) }.noteHits.map { it.noteId }

  /** D54 · If the app dies between the note on the disk and the news of it, nothing of the note is left in the index. */
  @Test fun aNoteLeavesTheIndexBeforeItIsProtected() {
    val note = store.save(NotebookDocument(info = NoteInfo(title = "Diario"), pages = listOf(NotePage(text = PageText("segretissima"))))).info.id
    val index = File(app.noBackupFilesDir, "quaderno-search")
    val yes = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    model.open(note); model.settle()
    until("found") { model.indexed("segretissima") == listOf(note) }
    model.searchIndex.flush()
    fun kept() = NotebookSearchIndex(File(app.cacheDir, "copia-${System.nanoTime()}").also { index.copyRecursively(it) }).use {
      it.search("segretissima", { true }).noteHits.size
    }
    assertEquals(1, kept())
    val news = model.store.onNoteChanged!!
    val seen = mutableListOf<Int>()
    model.store.onNoteChanged = { doc -> if (doc.info.locked) seen += kept(); news(doc) }
    model.toggleActiveNoteLock(yes); model.settle()
    assertTrue(model.session!!.state.value.document.info.locked)
    assertEquals("nothing of it is there when the lock is written", listOf(0), seen.distinct())
    model.toggleActiveNoteLock(yes); model.settle()
    until("found again") { model.indexed("segretissima") == listOf(note) }
  }

  /** D54 · The disk refuses to forget the words: better a note which says it is not protected than one which only looks so. */
  @Test fun withoutCleaningTheIndexANoteIsNotProtected() {
    val note = store.save(NotebookDocument(info = NoteInfo(title = "Diario"), pages = listOf(NotePage(text = PageText("segretissima"))))).info.id
    val index = File(app.noBackupFilesDir, "quaderno-search")
    val yes = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    model.open(note); model.settle()
    until("found") { model.indexed("segretissima") == listOf(note) }
    model.searchIndex.flush()
    assertTrue(index.setWritable(false))
    try {
      model.toggleActiveNoteLock(yes); model.settle()
      assertFalse(model.session!!.state.value.document.info.locked)
      assertFalse(store.load(note).info.locked)
      assertEquals(app.getString(R.string.qn_write_failed), model.message)
      assertFalse(model.relocked)
    } finally { assertTrue(index.setWritable(true)) }
    until("found again") { model.indexed("segretissima") == listOf(note) }
    model.dismissMessage()
    // Nor when the folder cannot even be looked into: what is not seen may still be there.
    assertTrue(index.setExecutable(false))
    try {
      model.toggleActiveNoteLock(yes); model.settle()
      assertFalse(store.load(note).info.locked)
    } finally { assertTrue(index.setExecutable(true)) }
    until("and again") { model.indexed("segretissima") == listOf(note) }
    model.dismissMessage()
    // What an interrupted writing left there goes away with the rest.
    File(index, "pdf-text-v2.bin.next").writeText("segretissima")
    model.toggleActiveNoteLock(yes); model.settle()
    assertTrue(store.load(note).info.locked)
    val left = index.walk().filter { it.isFile && "segretissima" in it.readBytes().decodeToString() }.map { it.name }.toList()
    assertEquals(emptyList<String>(), left)
  }

  @Test fun aNoteBroughtBackWithItsFolderIsFoundAgain() {
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences().put("storia", LibraryFolder("Storia")) } }
    fun save(folder: String, word: String) = store.save(NotebookDocument(info = NoteInfo(title = word, folderId = folder),
      pages = listOf(NotePage(text = PageText("$word antica"))))).info.id
    save(NoteInfo.ROOT, "Filosofia"); val roma = save("storia", "Roma")
    until("both") { model.indexed("antica").size == 2 }
    model.deleteFolder("storia"); model.settle()
    until("one") { model.indexed("antica").size == 1 }
    model.manage(listOf(roma), LibraryAction.Restore); model.settle()
    assertEquals(2, model.indexed("antica").size)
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
