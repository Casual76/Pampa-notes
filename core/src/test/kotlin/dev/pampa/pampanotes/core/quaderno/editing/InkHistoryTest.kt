package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class InkHistoryTest {
  private val points = InkPoints.Builder(4000).apply {
    repeat(4000) { add(240f + it % 10, 70f, it) }
  }.build()
  private val stroke = PenStroke(brush = Brush.MONOLINE, points = points)
  private val source = NotePage(strokes = listOf(stroke))
  private val target = NotePage(width = 160f, height = 180f)
  private val note = NotebookDocument(pages = listOf(source, target), paginated = true)

  private fun open(value: NotebookDocument = note) = NotebookSession(value, 210_000L) { next, _ ->
    next.validate()
    next.copy(revision = next.revision + 1)
  }

  @Test fun repeatedlyCopyingToANarrowPageCannotAccumulateUnboundedTranslatedBuffers() = runBlocking {
    val session = open()
    repeat(20) {
      session.showPage(0)
      assertTrue(session.transferSelectionAsync(source, setOf(stroke.id), target.id, true))
      val current = session.state.value.page
      assertNotSame(points, current.strokes.single().points)
      session.edit(current.copy(strokes = emptyList()))
    }
    assertTrue(withTimeout(5_000) { session.flush() })
    var depth = 0
    var copies = 0
    while (session.state.value.canUndo) {
      session.undo()
      if (session.state.value.document.pages[1].strokes.isNotEmpty()) copies++
      depth++
    }
    assertEquals(2, copies)
    assertTrue(depth in 3..5)
    repeat(depth) { session.redo() }
    assertTrue(session.state.value.document.pages[1].strokes.isEmpty())
    assertFalse(session.state.value.canRedo)
    assertTrue(withTimeout(5_000) { session.flush() })
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun unchangedSharedInkDoesNotCostItsFullSizeForEachUndoOrRedoStep() = runBlocking {
    val shared = target.copy(width = 350f)
    val session = open(note.copy(pages = listOf(source, shared)))
    repeat(12) {
      session.showPage(0)
      assertTrue(session.transferSelection(source, setOf(stroke.id), shared.id, true))
      val current = session.state.value.page
      assertSame(points, current.strokes.single().points)
      session.edit(current.copy(strokes = emptyList()))
    }
    repeat(24) {
      assertTrue(session.state.value.canUndo)
      session.undo()
    }
    assertFalse(session.state.value.canUndo)
    repeat(24) {
      assertTrue(session.state.value.canRedo)
      session.redo()
    }
    assertFalse(session.state.value.canRedo)
    assertTrue(withTimeout(5_000) { session.flush() })
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun replacingTheSameStrokeCountsOnlyRetiredGeometryAndHonorsBothHistoryDirections() = runBlocking {
    val session = open()
    repeat(16) {
      val current = session.state.value.page
      val old = current.strokes.single()
      session.edit(current.copy(strokes = listOf(old.copy(points = old.points.translated(1f, 0f)))))
    }
    session.undo()
    session.undo()
    assertEquals(254f, session.state.value.page.strokes.single().points.x(0))
    assertFalse(session.state.value.canUndo)
    assertTrue(session.state.value.canRedo)
    session.redo()
    session.redo()
    assertEquals(256f, session.state.value.page.strokes.single().points.x(0))
    assertFalse(session.state.value.canRedo)
    session.undo()
    session.rename("Nuovo ramo")
    assertFalse(session.state.value.canRedo)
    assertTrue(withTimeout(5_000) { session.flush() })
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun everyOfferedUndoOfALargePasteCanBeRedoneAllTheWayToTheLatestState() = runBlocking {
    val session = open(NotebookDocument(pages = listOf(NotePage(id = "p"))))
    repeat(8) { i ->
      val line = stroke.copy(id = "copy-$i", points = points.translated(5f * i, 0f))
      assertEquals(PasteResult.PASTED, session.paste("p", listOf(line), emptyList(), emptyMap()))
    }
    val complete = session.state.value.page
    repeat(3) {
      var removed = 0
      while (session.state.value.canUndo) {
        session.undo()
        removed++
      }
      assertTrue(removed > 0)
      repeat(removed) {
        assertTrue("missing redo $it after $removed undo commands", session.state.value.canRedo)
        session.redo()
      }
      assertEquals(complete, session.state.value.page)
      // Two buffers of 4000 points fit in 210000 bytes, a third does not.
      assertEquals(2, removed)
    }
    assertTrue(withTimeout(5_000) { session.flush() })
  }

  @Test fun aSingleOversizeStepKeepsItsInverseButNotAnUnreachablePredecessor() = runBlocking {
    val session = NotebookSession(NotebookDocument(pages = listOf(NotePage(id = "p"))), 256L) { d, _ -> d }
    session.rename("Lezione")
    assertEquals(PasteResult.PASTED, session.paste("p", listOf(stroke), emptyList(), emptyMap()))
    session.undo()
    assertTrue(session.state.value.page.strokes.isEmpty())
    assertFalse(session.state.value.canUndo)
    assertTrue(session.state.value.canRedo)
    session.redo()
    assertEquals(listOf(stroke), session.state.value.page.strokes)
    assertEquals("Lezione", session.state.value.document.info.title)
    assertTrue(session.flush())
  }

  @Test fun extendingARecordingDoesNotClearTheRedoOfTheTwoLastStrokes() = runBlocking {
    val part = RecordingPart("part", Asset("a".repeat(64), 100L, "audio/wav"), 800L)
    val recording = Recording("lesson", parts = listOf(part))
    val session = open(NotebookDocument(pages = listOf(NotePage(id = "p")), recordings = listOf(recording)))
    repeat(2) { i ->
      val page = session.state.value.page
      session.edit(page.copy(strokes = page.strokes + stroke.copy(id = "s$i", audio = AudioAnchor("part", 300))))
    }
    val full = session.state.value.page
    repeat(2) { session.undo() }
    val draft = CaptureDraft(recordingId = recording.id, title = "Esercizi", append = true)
    assertTrue(session.reserveRecording(draft))
    assertTrue(session.state.value.canRedo)
    repeat(2) { session.redo() }
    assertEquals(full, session.state.value.page)
    assertEquals(draft, session.state.value.document.draft)
    assertTrue(session.finishRecording(draft.partId, null, null))
    assertEquals(listOf(recording), session.state.value.document.recordings)
    assertTrue(session.flush())
  }

  @Test fun startingAnAppendDoesNotReplayAnOlderRemovalOrStripItsVoiceLinks() = runBlocking {
    val part = RecordingPart("part", Asset("a".repeat(64), 100L, "audio/wav"), 800L)
    val recording = Recording("lesson", parts = listOf(part))
    val linked = stroke.copy(audio = AudioAnchor("part", 300))
    val page = NotePage(id = "p", strokes = listOf(linked))
    val session = open(NotebookDocument(pages = listOf(page), recordings = listOf(recording)))
    val drawing = page.copy(strokes = page.strokes + stroke.copy(id = "ordinary"))
    session.edit(drawing)
    session.removeRecording(recording.id)
    // A dependent edit on the page with the removed voice links must
    // not bring the detached version of that page back.
    session.edit(session.state.value.page.copy(strokes = emptyList()))
    repeat(3) { session.undo() }
    val draft = CaptureDraft(recordingId = recording.id, title = "Esercizi", append = true)
    assertTrue(session.reserveRecording(draft))
    session.redo()
    assertEquals(drawing, session.state.value.page)
    assertFalse(session.state.value.canRedo)
    assertTrue(session.finishRecording(draft.partId, null, null))
    session.redo()
    assertEquals(recording, session.state.value.document.recordings.single())
    assertEquals(drawing, session.state.value.page)
    assertTrue(session.flush())
  }

  @Test fun unequalStepCostsLeaveTheLongestSuffixThatFitsAtEveryPosition() = runBlocking {
    val budget = 45_000L
    val random = kotlin.random.Random(5626)
    val book = NotebookDocument(pages = listOf(NotePage(id = "p")))
    val session = NotebookSession(book, budget) { next, _ -> next }
    val pages = mutableListOf(book.pages.single())
    val costs = mutableListOf(0L)
    val latest = session.state
    repeat(160) { n ->
      // Each replacement owns a fresh packed buffer, so the two sides
      // cost exactly the old and new list, stroke and sample storage.
      val count = if (n % 5 == 4) 0 else random.nextInt(1, 770)
      val line = if (count == 0) emptyList() else listOf(stroke.copy(id = "step-$n",
        points = InkPoints.Builder(count).apply { repeat(count) { add(100f + it, 200f, it) } }.build()))
      val next = pages.last().copy(strokes = line)
      session.edit(next)
      pages += next
      costs += if (count == 0) 0L else 72L + 24L * count
      // At every possible cursor all the states except the current one
      // are retained. The most expensive position has the cheapest page.
      while (costs.size > 65 || costs.sum() - costs.min() > budget) {
        costs.removeAt(0)
        pages.removeAt(0)
      }
      if (n % 8 == 7) {
        for (i in pages.lastIndex - 1 downTo 0) {
          assertTrue(latest.value.canUndo)
          session.undo()
          assertEquals(pages[i], latest.value.page)
        }
        assertFalse(latest.value.canUndo)
        for (i in 1 until pages.size) {
          assertTrue(latest.value.canRedo)
          session.redo()
          assertEquals(pages[i], latest.value.page)
        }
        assertFalse(latest.value.canRedo)
      }
    }
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(latest.value.document.revision))
  }

  @Test fun continuingARecordingPreservesRedoAcrossARenameAndBookmark() = runBlocking {
    val part = RecordingPart("part", Asset("a".repeat(64), 100L, "audio/wav"), 800L)
    val recording = Recording("lecture", title = "Prima", parts = listOf(part))
    for (during in listOf(false, true)) {
      val first = NotePage(id = "p")
      val session = open(NotebookDocument(pages = listOf(first), recordings = listOf(recording)))
      val one = first.copy(strokes = listOf(stroke))
      val both = one.copy(strokes = one.strokes + stroke.copy(id = "second"))
      session.edit(one)
      session.renameRecording(recording.id, "Dopo")
      assertTrue(session.addBookmark(recording.id, part.id, 40, "Inizio"))
      session.edit(both)
      repeat(4) { session.undo() }
      val draft = CaptureDraft(recordingId = recording.id, append = true)
      assertTrue(session.reserveRecording(draft))
      if (during) {
        repeat(4) { session.redo() }
        assertEquals(both, session.state.value.page)
        assertEquals("Dopo", session.state.value.document.recordings.single().title)
        repeat(4) { session.undo() }
      }
      assertTrue(session.mark(draft.partId, 20, "Ripresa"))
      val added = part.copy(id = draft.partId)
      assertTrue(session.finishRecording(draft.partId, added, java.io.File("synthetic.wav")))
      repeat(2) {
        repeat(4) {
          assertTrue(session.state.value.canRedo)
          session.redo()
        }
        assertEquals(both, session.state.value.page)
        val current = session.state.value.document.recordings.single()
        assertEquals("Dopo", current.title)
        assertEquals(listOf(part, added), current.parts)
        assertEquals(listOf("Inizio", "Ripresa"), current.bookmarks.map { it.label })
        repeat(4) { session.undo() }
        val original = session.state.value.document.recordings.single()
        assertEquals("Prima", original.title)
        assertEquals(listOf(part, added), original.parts)
        assertEquals(listOf("Ripresa"), original.bookmarks.map { it.label })
      }
      assertTrue(session.flush())
    }
  }

  @Test fun closingOrDiscardingACaptureKeepsEachInkAppendSharedWithItsPredecessor() = runBlocking {
    val part = RecordingPart("audio", Asset("a".repeat(64), 100L, "audio/wav"), 800L)
    val initial = List(750) { stroke.copy(id = "ink-$it", points = InkPoints.Builder().apply { add(100f, 20f, it) }.build()) }
    val start = NotebookDocument(pages = listOf(NotePage(strokes = initial)))
    val budget = 120_000L
    for (finish in listOf(true, false)) {
      val session = NotebookSession(start, budget) { next, _ -> next.also { it.validate() } }
      val draft = CaptureDraft(partId = part.id)
      assertTrue(session.reserveRecording(draft))
      repeat(70) { i ->
        val old = session.state.value.page
        val addition = initial[i].copy(id = "appended-$i", audio = AudioAnchor(part.id, i * 15L))
        session.edit(old.copy(strokes = StrokeAppend(old.strokes, addition)))
      }
      // Some of the references are just beyond the final duration.
      repeat(6) { session.undo() }
      assertTrue(session.finishRecording(part.id, part.takeIf { finish }, java.io.File("synthetic.wav")))
      repeat(6) { session.redo() }
      val complete = session.state.value.document
      var charge = 0L
      repeat(64) {
        val after = session.state.value.document
        assertTrue(session.state.value.canUndo)
        session.undo()
        val before = session.state.value.document
        val appended = after.pages.single().strokes
        assertTrue(appended is StrokeAppend && appended.follows(before.pages.single().strokes))
        charge += after.retainedInkBytes(before)
        assertTrue(charge <= budget)
      }
      repeat(64) { session.redo() }
      assertEquals(complete.pages, session.state.value.document.pages)
      val last = complete.pages.single().strokes.last()
      if (finish) assertEquals(800L, last.audio?.startMs) else assertNull(last.audio)
      assertTrue(session.flush())
    }
  }

  @Test fun resumingSkipsAScheduledVoiceRemovalButKeepsWritingOnTheOtherPage() = runBlocking {
    val part = RecordingPart("part", Asset("a".repeat(64), 100L, "audio/wav"), 800L)
    val recording = Recording("lesson", parts = listOf(part))
    val link = AudioAnchor(part.id, 100)
    val a = NotePage(id = "a", text = PageText("a", anchors = listOf(TextAnchor(0, 1, link))),
      strokes = listOf(stroke.copy(audio = link)))
    val b = NotePage(id = "b")
    val session = open(NotebookDocument(paginated = true, pages = listOf(a, b), recordings = listOf(recording)))
    session.showPage(1)
    val one = b.copy(strokes = StrokeAppend(b.strokes, stroke.copy(id = "one")))
    session.edit(one)
    session.removeRecording(recording.id)
    val other = session.state.value.page
    val two = other.copy(strokes = StrokeAppend(other.strokes, stroke.copy(id = "two")))
    session.edit(two)
    repeat(3) { session.undo() }
    val draft = CaptureDraft(recordingId = recording.id, append = true)
    assertTrue(session.reserveRecording(draft))
    session.redo()
    assertEquals(one, session.state.value.page)
    assertTrue(session.finishRecording(draft.partId, null, null))
    session.redo()
    assertEquals(two, session.state.value.page)
    assertEquals(a, session.state.value.document.pages.first())
    assertEquals(listOf(recording), session.state.value.document.recordings)
    assertFalse(session.state.value.canRedo)
    repeat(2) { session.undo() }
    assertEquals(listOf(a, b), session.state.value.document.pages)
    assertTrue(session.flush())
  }

  @Test fun aRestoredCaptureSharesPrefixesEvenIfTheUserReplayedThemInReverseOrder() = runBlocking {
    val note = NotebookDocument(pages = listOf(NotePage(id = "p")))
    val session = NotebookSession(note, 4_000_000L) { next, _ -> next }
    val draft = CaptureDraft(recordingId = "lesson")
    assertTrue(session.reserveRecording(draft))
    val pages = mutableListOf(note.pages.single())
    repeat(12) { i ->
      val previous = pages.last()
      val addition = stroke.copy(id = "s$i", audio = AudioAnchor(draft.partId, 120L))
      val page = previous.copy(strokes = StrokeAppend(previous.strokes, addition))
      session.edit(page)
      pages += page
    }
    for (i in 11 downTo 1) session.edit(pages[i])
    repeat(4) { session.undo() }
    assertTrue(session.finishRecording(draft.partId, null, null))
    repeat(4) { session.redo() }
    repeat(11) {
      val shorter = session.state.value.page.strokes
      session.undo()
      val longer = session.state.value.page.strokes
      assertTrue(longer is StrokeAppend && longer.follows(shorter))
      assertNull(longer.last().audio)
    }
    assertTrue(session.flush())
  }
}
