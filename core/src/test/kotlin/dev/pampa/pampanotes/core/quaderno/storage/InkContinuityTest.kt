package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class InkContinuityTest {
  private val page = NotePage(id = "p", text = PageText("Appunti"), attributes = mapOf("future" to "preserve"))
  private val note = NotebookDocument(info = NoteInfo(id = "n"), revision = 4, pages = listOf(page))
  private val index = Index(4, "1".repeat(64))
  private val base = Base(Scope("library", "generation", "n"), UUID.randomUUID(), index, 10)
  private fun stroke(id: String) = PenStroke(id = id, brush = Brush.TAPE, tape = TapeStyle(TapePattern.GRID),
    points = InkPoints.Builder().apply { add(10f, 35f, 0) }.buildOwned())
  private val a = stroke("a")
  private val b = stroke("b")
  private val edited = page.copy(strokes = StrokeAppend(page.strokes, a), height = 1900f)
  private val first = Addition(11, page.id, edited.height, 123, a)
  private val second = Addition(12, page.id, 2000f, 124, b)
  private val snapshot = Snapshot(base, listOf(first, second), null, emptyList())

  @Test fun onlyAnActualAppendCanSupplyAnInkCommand() {
    assertEquals(a, note.inkAddition(page, edited))
    assertEquals(b, note.inkAddition(edited, edited.copy(strokes = StrokeAppend(edited.strokes, b))))
    for (other in listOf(
      edited.copy(height = page.height - 1), edited.copy(height = Float.NaN), edited.copy(id = "other"),
      edited.copy(text = PageText("Dopo")), edited.copy(paper = Paper.GRID), edited.copy(width = 1900f),
      edited.copy(attributes = emptyMap()), edited.copy(strokes = listOf(a)), edited.copy(strokes = StrokeAppend(arrayListOf(), a)),
    )) assertNull(note.inkAddition(page, other))
    assertNull(note.copy(paginated = true).inkAddition(page, edited))
    assertSame(a, note.copy(paginated = true).inkAddition(page, edited.copy(height = page.height)))
    val linked = a.copy(audio = AudioAnchor("recording", 0))
    assertSame(linked, note.copy(draft = CaptureDraft()).inkAddition(page, edited.copy(strokes = StrokeAppend(page.strokes, linked))))
  }

  @Test fun lockedTrashAndUnknownKindsCannotCreateOrReplayAnAddition() {
    for (excluded in listOf(
      note.copy(info = note.info.copy(locked = true)), note.copy(info = note.info.copy(trashedAt = 1)),
      note.copy(info = note.info.copy(kind = "sheet")), note.copy(revision = 0),
    )) {
      assertNull(excluded.inkAddition(page, edited))
      assertThrows(IllegalArgumentException::class.java) { snapshot.replay(excluded, index) }
    }
  }

  @Test fun continuousPageReplaysInOrderWithTheExactTimestampAndWithoutChangingItsContents() {
    val result = checkNotNull(snapshot.replay(note, index))
    assertEquals(note.copy(info = note.info.copy(updatedAt = 124),
      pages = listOf(page.copy(height = 2000f, strokes = listOf(a, b)))), result)
    assertTrue(page.strokes.isEmpty())
    assertNull(snapshot.copy(additions = emptyList()).replay(note, index))
  }

  @Test fun installedPrefixIsSkippedOnceAndOnlyOnItsOwnIndex() {
    val installed = Index(5, "2".repeat(64))
    val recent = Index(5, "3".repeat(64))
    val receipt = Receipt(11, installed, "4".repeat(64))
    val history = snapshot.copy(receipts = listOf(receipt, receipt.copy(through = 12, candidate = recent)))
    val n = note.copy(revision = 5, pages = listOf(edited))
    val result = checkNotNull(history.replay(n, installed))
    assertEquals(listOf(a, b), result.pages.single().strokes)
    assertNull(history.replay(result, recent))
    for (other in listOf(Index(5, "9".repeat(64)), Index(6, recent.sha256), index)) {
      assertThrows(StaleRevision::class.java) { history.replay(n, other) }
    }
    assertThrows(StaleRevision::class.java) { history.replay(note, index.copy(sha256 = "d".repeat(64))) }
  }

  @Test fun interleavedPagesKeepTheirOwnOrderAndDimensions() {
    val other = page.copy(id = "other", height = 1700f)
    val multi = note.copy(pages = listOf(page, other), paginated = true)
    val all = snapshot.copy(additions = listOf(first.copy(height = page.height), second.copy(pageId = other.id,
      height = other.height), first.copy(command = 13, height = page.height, stroke = stroke("c"))))
    val result = checkNotNull(all.replay(multi, index))
    assertEquals(listOf(a, stroke("c")), result.pages.first().strokes)
    assertEquals(listOf(b), result.pages.last().strokes)
    assertThrows(IllegalArgumentException::class.java) { snapshot.replay(multi, index) }
  }

  @Test fun barriersHolesMissingPagesAndDuplicateIdsNeverProducePartialDocuments() {
    for (bad in listOf(
      snapshot.copy(barrier = 13), snapshot.copy(additions = listOf(second)),
      snapshot.copy(additions = listOf(first, second.copy(pageId = "gone"))),
      snapshot.copy(additions = listOf(first, second.copy(height = 1700f))),
      snapshot.copy(additions = listOf(first, second.copy(stroke = a))),
      snapshot.copy(additions = listOf(first, second.copy(stroke = b.copy(id = page.id)))),
    )) assertThrows(IllegalArgumentException::class.java) { bad.replay(note, index) }
    assertTrue(note.pages.single().strokes.isEmpty())
  }

  /** The voice may still be open, be in the note, have ended before the pen did or not exist any more. */
  @Test fun aStrokeKeepsOnlyTheMomentsItsVoiceHas() {
    fun replay(note: NotebookDocument, from: Long, to: Long) = checkNotNull(snapshot.copy(additions = listOf(
      first.copy(stroke = a.copy(audio = AudioAnchor("live", from, to))))).replay(note, index)).pages.single().strokes.single().audio
    val open = note.copy(draft = CaptureDraft(partId = "live"))
    val part = RecordingPart("live", Asset("e".repeat(64), 44, "audio/wav"), 5_000)
    val ended = note.copy(recordings = listOf(Recording(title = "Lezione", parts = listOf(part))))
    for (voice in listOf(open, ended)) assertEquals(AudioAnchor("live", 4_000, 4_500), replay(voice, 4_000, 4_500))
    assertEquals(AudioAnchor("live", 9_000, 9_500), replay(open, 9_000, 9_500))
    assertEquals(AudioAnchor("live", 4_900, 5_000), replay(ended, 4_900, 9_000))
    assertEquals(AudioAnchor("live", 5_000, 5_000), replay(ended, 5_200, 9_000))
    for (gone in listOf(replay(ended, 5_251, 9_000), replay(note, 0, 10))) assertNull(gone)
  }
}
