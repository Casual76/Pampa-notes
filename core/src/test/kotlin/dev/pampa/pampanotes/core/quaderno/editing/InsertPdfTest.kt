package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto CC · A handout enters the open note: its pages, their file, and one step to take them back. */
class InsertPdfTest {
  @get:Rule val folder = TemporaryFolder()

  private fun handout(count: Int): Pair<File, List<NotePage>> {
    val file = folder.newFile().apply { writeText("%PDF-1.6\n${System.nanoTime()}\n%%EOF") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "application/pdf")
    return file to List(count) { NotePage(width = 1080f, height = 1526f, pdf = PdfBackground(asset, it)) }
  }
  private fun open(paginated: Boolean = true, pages: Int = 3): Pair<NotebookStore, NotebookSession> {
    val store = NotebookStore(folder.newFolder())
    val note = store.save(NotebookDocument(paginated = paginated, pages = List(pages) { NotePage(id = "p$it", text = PageText("Pagina $it")) }))
    return store to NotebookSession(note, store::save)
  }

  @Test fun thePagesGoAfterTheOneWhichWasShownAndTheirFileIsSavedOnce() = runBlocking {
    val (store, session) = open()
    val (file, pages) = handout(2)
    val gone = AtomicInteger()
    assertTrue(session.insertPdf("p0", pages, file) { gone.incrementAndGet() })
    val order = listOf("p0", pages[0].id, pages[1].id, "p1", "p2")
    assertEquals(order, session.state.value.document.pages.map { it.id })
    assertEquals("the first of them is shown", pages[0].id, session.state.value.page.id)
    assertTrue(session.flush())
    assertEquals(1, gone.get())
    assertTrue(file.delete())
    val saved = store.load(session.noteId)
    assertEquals(order, saved.pages.map { it.id })
    val copy = folder.newFile()
    copy.outputStream().use { store.copyAsset(saved.info.id, pages[0].pdf!!.asset, it) }
    assertEquals(pages[0].pdf!!.asset.sha256, NotebookArchive.sha256(copy))
    // One step takes them all back, and one puts them there again: the file is still in the note.
    session.undo()
    assertEquals(listOf("p0", "p1", "p2"), session.state.value.document.pages.map { it.id })
    assertTrue(session.flush())
    session.redo()
    assertTrue(session.flush())
    assertEquals(order, store.load(session.noteId).pages.map { it.id })
    val again = folder.newFile()
    again.outputStream().use { store.copyAsset(saved.info.id, pages[0].pdf!!.asset, it) }
    assertEquals(pages[0].pdf!!.asset.sha256, NotebookArchive.sha256(again))
  }

  @Test fun takenBackBeforeItIsSavedAndPutThereAgainItIsWhole() = runBlocking {
    val (store, session) = open()
    val (file, pages) = handout(2)
    val gone = AtomicInteger()
    assertTrue(session.insertPdf("p2", pages, file) { gone.incrementAndGet() })
    session.undo()
    session.redo()
    assertTrue(session.flush())
    assertEquals(listOf("p0", "p1", "p2", pages[0].id, pages[1].id), store.load(session.noteId).pages.map { it.id })
    val copy = folder.newFile()
    copy.outputStream().use { store.copyAsset(session.noteId, pages[0].pdf!!.asset, it) }
    assertEquals(pages[0].pdf!!.asset.sha256, NotebookArchive.sha256(copy))
    assertEquals(1, gone.get())
  }

  @Test fun theSameHandoutTwiceIsOneFileAndItsPagesAreDifferentOnes() = runBlocking {
    val (store, session) = open(pages = 1)
    val (file, pages) = handout(1)
    assertTrue(session.insertPdf("p0", pages, file))
    val second = folder.newFile().apply { writeBytes(file.readBytes()) }
    val gone = AtomicInteger()
    val more = listOf(pages.single().copy(id = "altra"))
    assertTrue(session.insertPdf("p0", more, second) { gone.incrementAndGet() })
    assertTrue(session.flush())
    val saved = store.load(session.noteId)
    assertEquals(listOf("p0", "altra", pages[0].id), saved.pages.map { it.id })
    assertEquals(1, saved.assets().size)
    assertEquals("the second copy is given back too", 1, gone.get())
  }

  @Test fun aFullDiskKeepsThePagesAndTheirFileForTheNextTry() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(NotePage(id = "p0"))))
    var full = true
    val session = NotebookSession(note) { next, files -> if (full) throw java.io.IOException("No space left on device") else store.save(next, files) }
    val (file, pages) = handout(1)
    val gone = AtomicInteger()
    assertTrue(session.insertPdf("p0", pages, file) { gone.incrementAndGet() })
    assertFalse(session.flush())
    assertEquals(0, gone.get())
    assertEquals(2, session.state.value.document.pages.size)
    full = false
    session.retry()
    assertTrue(session.flush())
    assertEquals(1, gone.get())
    assertEquals(2, store.load(session.noteId).pages.size)
  }

  @Test fun aPageWhichHasGoneMeansTheOneWhichIsShown() {
    val (_, session) = open()
    session.showPage(1)
    val (file, pages) = handout(1)
    assertTrue(session.insertPdf("tolta", pages, file))
    assertEquals(listOf("p0", "p1", pages[0].id, "p2"), session.state.value.document.pages.map { it.id })
  }

  @Test fun whatCannotEnterChangesNothing() {
    val (_, roll) = open(paginated = false, pages = 1)
    val (file, pages) = handout(1)
    val before = roll.state.value.document
    assertFalse("a sheet which goes on has no pages", roll.insertPdf("p0", pages, file))
    assertSame(before, roll.state.value.document)
    val (_, session) = open()
    val whole = session.state.value.document
    assertFalse(session.insertPdf("p0", emptyList(), file))
    assertFalse("not this file", session.insertPdf("p0", pages, folder.newFile().apply { writeText("altro") }))
    assertFalse("a page without the PDF", session.insertPdf("p0", pages + NotePage(), file))
    val (large, many) = handout(NotebookDocument.MAX_PAGES - 2)
    assertFalse("too many", session.insertPdf("p0", many, large))
    assertSame(whole, session.state.value.document)
    assertFalse(session.state.value.canUndo)
  }
}
