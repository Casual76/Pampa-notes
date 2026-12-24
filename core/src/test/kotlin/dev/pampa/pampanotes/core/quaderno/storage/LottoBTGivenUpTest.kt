package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto BT · «Annulla» while a note is being written: either it is in the library whole, or nothing is left of it. */
class LottoBTGivenUpTest {
  @get:Rule val folder = TemporaryFolder()
  private val directory by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(directory) }
  private val photo by lazy { folder.newFile().apply { writeBytes(ByteArray(5_000) { (it % 11).toByte() }) } }

  private fun note(title: String): NotebookDocument {
    val asset = Asset(NotebookArchive.sha256(photo), photo.length(), "application/pdf")
    return NotebookDocument(info = NoteInfo(title = title), pages = listOf(NotePage(pdf = PdfBackground(asset, 0))))
  }
  private fun files(note: NotebookDocument) = note.assets().associate { it.sha256 to photo }

  @Test fun aNoteGivenUpWhileItsFileIsCopiedLeavesNothing() {
    val note = note("Dispensa")
    val kept = store.save(NotebookDocument(info = NoteInfo(title = "Prima")))
    var staged = false
    assertThrows(CancellationException::class.java) {
      store.saveNew(note, files(note)) {
        staged = directory.listFiles()!!.any { it.name.startsWith(note.info.id) && it.length() > 5_00L }
        throw CancellationException()
      }
    }
    assertTrue("all of it was already written", staged)
    assertEquals(setOf("${kept.info.id}.pn"), directory.list()!!.toSet())
    assertEquals(listOf("Prima"), store.catalog().notes.map { it.title })
    var asked = 0
    assertEquals("Dispensa", store.saveNew(note, files(note)) { asked++ }.info.title)
    assertEquals(1, asked)
    assertEquals(2, store.catalog().notes.size)
  }

  @Test fun anArchiveGivenUpAtItsLastNoteLeavesNoneOfThem() {
    val notes = List(3) { note("Lezione $it") }
    for (stop in 1..4) {
      var asked = 0
      assertThrows(CancellationException::class.java) {
        store.importCopies(notes, NoteInfo.ROOT, checkCancelled = { if (++asked == stop) throw CancellationException() }) { photo.inputStream() }
      }
      assertEquals("stopped at $stop", emptyList<String>(), directory.list()!!.toList())
    }
    assertEquals(3, store.importCopies(notes, NoteInfo.ROOT) { photo.inputStream() }.size)
    assertEquals(3, store.catalog().notes.size)
  }
}
