package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.timeline.SpokenMoments
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NotebookFindTest {
  private val word = TextStyle(bold = true)
  private val link = AudioAnchor("part", 22)
  private val page = NotePage(text = PageText("luce LUCE\nonda", listOf(TextSpan(0, 4, word)),
    listOf(TextAnchor(10, 14, link)), listOf(ParagraphSpan(10, ParagraphStyle(indent = 2)))),
    strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(120f, 260f, 0) }.build())))
  private val part = RecordingPart("part", Asset("a".repeat(64), 1000, "audio/mp4"), 100L)
  private val transcript = RecordingVersion(text = "Luce nel testo registrato", model = "pc")
  private val note = NotebookDocument(
    pages = listOf(page, NotePage(text = PageText("Luce nel testo"))), paginated = true,
    recordings = listOf(Recording(parts = listOf(part), versions = listOf(transcript), currentVersion = transcript.id)))
  private fun editor() = NotebookSession(note) { current, _ ->
    current.validate()
    current.copy(revision = current.revision + 1)
  }

  @Test fun matchesOnlyTypedTextAndOneUndoRestoresEveryPage() = runBlocking {
    val result = note.findTyped("luCe")
    assertFalse(result.truncated)
    assertEquals(3, result.matches.size)
    val session = editor()
    assertTrue(session.replaceTyped(result.matches, "Fotone"))
    val updated = session.state.value.document
    assertEquals("Fotone Fotone\nonda", updated.pages.first().text.value)
    assertEquals("Fotone nel testo", updated.pages.last().text.value)
    assertEquals(listOf(TextSpan(0, 6, word)), updated.pages.first().text.spans)
    assertEquals(TextAnchor(14, 18, link), updated.pages.first().text.anchors.single())
    assertEquals(14, updated.pages.first().text.paragraphs.single().start)
    assertSame(page.strokes, updated.pages.first().strokes)
    assertEquals(note.recordings, updated.recordings)
    session.undo()
    assertEquals(note.pages, session.state.value.document.pages)
    assertFalse(session.state.value.canUndo)
    assertTrue(session.flush())
  }

  @Test fun noPartialReplacementWhenTextChangedAndNoMatchesInsideACharacter() = runBlocking {
    val body = note.findTyped("luce")
    val editor = editor()
    editor.edit(page.copy(text = PageText("e\u0301 📝")))
    assertFalse(editor.replaceTyped(body.matches, "Chiaro"))
    val actual = editor.state.value.document
    assertEquals("Luce nel testo", actual.pages.last().text.value)
    val combined = actual.copy(pages = listOf(actual.pages.first()))
    assertTrue(combined.findTyped("e").matches.isEmpty())
    assertEquals(1, combined.findTyped("e\u0301").matches.size)
    assertEquals(1, combined.findTyped("📝").matches.size)
    assertTrue(combined.findTyped("").matches.isEmpty())
    assertTrue(editor.flush())
  }

  @Test fun resultCapIsVisibleAndCancelIsCooperative() {
    val result = note.findTyped("luce", 2)
    assertEquals(2, result.matches.size)
    assertTrue(result.truncated)
    assertThrows(java.util.concurrent.CancellationException::class.java) {
      note.findTyped("testo") { throw java.util.concurrent.CancellationException() }
    }
  }

  @Test fun findHeardSkipsMomentsOnMissAndReusesProvidedLookup() {
    var built = 0
    val cache = HashMap<String, SpokenMoments>()
    val lookup: (RecordingVersion) -> SpokenMoments = { v ->
      cache.getOrPut(v.id) { built++; SpokenMoments(v) }
    }
    assertTrue(note.findHeard("inesistente", momentsOf = lookup).matches.isEmpty())
    assertEquals("No SpokenMoments should be built when a recording has no match", 0, built)
    assertEquals(1, note.findHeard("luce", momentsOf = lookup).matches.size)
    assertEquals(1, note.findHeard("registrato", momentsOf = lookup).matches.size)
    assertEquals("SpokenMoments must be built once per version across queries", 1, built)
  }
}
