package dev.pampa.pampanotes.quaderno.editor

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import org.junit.Assert.*

/** A single change in history, including the last occurrence in a long typed page. */
internal suspend fun replaceLesson(directory: File, clock: () -> Long): Long {
  val (part, wav) = lessonAudio(directory)
  val root = File(directory, "notes")
  val store = NotebookStore(root)
  val word = "a".repeat(396) + "luce"
  val accent = TextStyle(italic = true)
  val page = NotePage(text = PageText(word.repeat(500),
    spans = List(500) { TextSpan(it * 400 + 396, it * 400 + 400, accent) },
    anchors = List(500) { TextAnchor(it * 400, it * 400 + 2, AudioAnchor(part.id, it * 5L)) }))
  val table = TextTable("t", 4, listOf(listOf("570", "nm")))
  val mixed = NotePage(text = PageText("sole\nraggio 👩‍🔬 क्ष शक्ति 🇮🇹🇫🇷 👍🏽 👨‍❤️‍💋‍👨", tables = listOf(table)))
  val before = NotebookDocument(paginated = true, pages = listOf(page, mixed),
    recordings = listOf(Recording("recording", parts = listOf(part))))
  val note = store.save(before, mapOf(part.asset.sha256 to wav))
  val session = NotebookSession(note, store::save)
  try {
    assertTrue(note.findTyped("ष").matches.isEmpty())
    assertTrue(note.findTyped("ति").matches.isEmpty())
    assertEquals(1, note.findTyped("क्ष").matches.size)
    for (term in listOf("👩", "🔬", "🇮", "🇹🇫", "👍", "🏽", "💋")) {
      assertTrue("Unexpected partial hit for $term", note.findTyped(term).matches.isEmpty())
    }
    for (term in listOf("👩‍🔬", "🇫🇷", "👍🏽", "👨‍❤️‍💋‍👨")) {
      assertEquals(term, 1, note.findTyped(term).matches.size)
    }
    val cross = note.findTyped("sole raggio").matches.single()
    assertTrue(cross.crossesBlock)
    assertFalse(session.replaceTyped(listOf(cross), "sole"))
    assertFalse(session.state.value.canUndo)
    val result = note.findTyped("luce")
    assertFalse(result.truncated)
    assertEquals(500, result.matches.size)
    val start = clock()
    val done = session.replaceTyped(result.matches, "fotone")
    val elapsed = clock() - start
    assertTrue(done)
    assertTrue(session.flush())
    val expected = PageText(("a".repeat(396) + "fotone").repeat(500),
      spans = List(500) { TextSpan(it * 402 + 396, it * 402 + 402, accent) },
      anchors = List(500) { TextAnchor(it * 402, it * 402 + 2, AudioAnchor(part.id, it * 5L)) })
    val updated = listOf(page.copy(text = expected), mixed)
    fun read() = NotebookStore(root).load(note.info.id).pages
    assertEquals(updated, read())
    session.undo()
    assertFalse(session.state.value.canUndo)
    assertTrue(session.flush())
    assertEquals(note.pages, read())
    session.redo()
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    assertEquals(updated, read())
    return elapsed
  } finally { session.releaseInk() }
}
