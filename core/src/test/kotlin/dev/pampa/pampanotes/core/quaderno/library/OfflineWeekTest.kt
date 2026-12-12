package dev.pampa.pampanotes.core.quaderno.library

import androidx.datastore.core.DataStoreFactory
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflineWeekTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun sevenReopeningsKeepFolderPaperTextInkAndCoversWithoutAnyServices() = runBlocking {
    val directory = folder.newFolder()
    val prefsFile = File(folder.root, "paper.json")
    val expected = linkedMapOf<String, NotebookDocument>()
    var previous = NoteInfo.ROOT
    repeat(7) { day ->
      val job = SupervisorJob()
      try {
        val prefs = DataStoreFactory.create(LibrarySerializer, scope = CoroutineScope(job + Dispatchers.IO)) { prefsFile }
        val library = NotebookStore(directory)
        val catalog = library.catalog()
        assertTrue(catalog.recordingDrafts.isEmpty() && catalog.durations.isEmpty())
        assertEquals(day, catalog.notes.size)
        assertEquals(0, catalog.unreadable)
        val restored = prefs.data.first().recover(catalog.notes)
        assertEquals(previous, restored.currentId)
        if (day > 0) {
          val last = expected.values.last()
          assertEquals(last, library.load(last.info.id))
          assertTrue(restored.visibleNotes(catalog.notes, "").any { it.id == last.info.id })
          assertEquals(last.pages.single().paper, restored.paper(previous))
        }
        if (day == 0) prefs.updateData {
          it.put("year", LibraryFolder("Year"))
            .put("math", LibraryFolder("Geometry", "year"))
            .put("history", LibraryFolder("History", "year"))
            .withPaper("math", Paper.GRID).withPaper("history", Paper.RULED)
        }
        if (day == 3) prefs.updateData { it.put("year", LibraryFolder("New name")) }
        val current = if (day % 2 == 0) "math" else "history"
        val chosen = prefs.updateData { it.visit("year").visit(current) }
        assertEquals(listOf(NoteInfo.ROOT, "year", current), chosen.lastPath)
        assertEquals(if (current == "math") Paper.GRID else Paper.RULED, chosen.paper(current))
        val time = 1_700_000_000_000L + day * 86_400_000L
        val note = library.save(NotebookDocument(info = NoteInfo(folderId = current, createdAt = time,
          cover = Cover.entries.getOrNull(day)), pages = listOf(NotePage(paper = chosen.paper(current)))))
        val session = NotebookSession(note, library::save)
        session.rename("Day " + (day + 1))
        val drawing = PenStroke(points = InkPoints.Builder().apply { add(115f, 260f + day, 0, .63f) }.build())
        session.edit(session.state.value.page.copy(strokes = listOf(drawing)))
        session.edit(session.state.value.page.copy(text = PageText("Entry number " + (day + 1))))
        assertTrue(session.flush())
        val saved = session.state.value.document
        assertTrue(session.finishIfSaved(saved.revision))
        assertEquals(drawing, saved.pages.single().strokes.single())
        assertTrue(saved.assets().isEmpty() && saved.recordings.isEmpty())
        expected[saved.info.id] = saved
        previous = current
      } finally {
        job.cancelAndJoin()
      }
    }
    val library = NotebookStore(directory)
    assertEquals(expected.keys, library.search("entry number"))
    val order = expected.keys.reversed()
    val collection = folder.newFile("week.pn")
    library.export(order, collection)
    val read = NotebookArchive.readCurrent(collection)
    assertEquals(order, read.map { it.info.id })
    assertEquals(expected.values.map { it.pages }.reversed(), read.map { it.pages })
    assertEquals(expected.values.map { it.info.cover }.reversed(), read.map { it.info.cover })
    val extra = NotebookStore(folder.newFolder())
    extra.importCurrent(collection)
    assertEquals(7, extra.list().size)
    assertTrue(extra.list().all { it.id !in expected })
    assertTrue(directory.listFiles()!!.all { it.extension == "pn" })
  }
}
