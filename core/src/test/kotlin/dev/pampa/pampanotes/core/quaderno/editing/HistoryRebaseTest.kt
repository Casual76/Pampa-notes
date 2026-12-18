package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.ink.EraseGesture
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HistoryRebaseTest {
  private val word = AudioAnchor("part", 100)
  private val voice = Recording("voice", parts = listOf(
    RecordingPart("part", Asset("a".repeat(64), 100, "audio/wav"), 1000),
  ))
  private val italic = TextStyle(italic = true)
  private val bold = TextStyle(bold = true)

  private fun line(id: String = "line", y: Float = 220f) = PenStroke(
    id, Brush.MONOLINE, width = 4f, audio = AudioAnchor("part", 400, 800),
    points = InkPoints.Builder().apply { add(100f, y, 0); add(500f, y, 400) }.build(),
  )

  private fun book(page: NotePage) = NotebookDocument(pages = listOf(page), recordings = listOf(voice))

  private fun session(page: NotePage) = NotebookSession(book(page)) { note, _ ->
    note.validate()
    note.copy(revision = note.revision + 1)
  }

  private fun NotePage.merge(before: NotePage, edited: NotePage): NotePage {
    val note = book(this)
    val result = note.applyPageChange(this, before, edited)
    note.copy(pages = listOf(result)).validate()
    return result
  }

  private fun cut(page: NotePage, x: Double, whole: Boolean = false) = InkEdits.erase(
    page, listOf(SheetPoint(x, 180.0), SheetPoint(x, 350.0)), 16f, highlighterOnly = false, wholeStroke = whole,
  )

  @Test fun anOldCutAfterUndoCannotTruncateTheRestoredLineOrConsumeRedo() = runBlocking {
    val initial = NotePage("page", strokes = listOf(line()))
    val session = session(initial)
    val split = cut(initial, 300.0)
    session.edit(split)
    session.undo()
    session.editFrom(split, cut(split, 200.0))
    val state = session.state.value
    assertEquals(initial, state.page)
    assertTrue(state.canRedo)
    assertFalse(state.canUndo)
    assertEquals(listOf(line().audio), ListeningIndex(state.document).hit("page", 450f, 220f, 1f))
    session.redo()
    assertEquals(split, session.state.value.page)
    assertTrue(session.flush())
  }

  @Test fun anOldCutAfterRedoCannotBridgeTheGapOrDuplicateTheTail() = runBlocking {
    val initial = NotePage("page", strokes = listOf(line()))
    val session = session(initial)
    val split = cut(initial, 300.0)
    session.edit(split)
    session.undo()
    val onScreen = session.state.value.page
    session.redo()
    session.editFrom(onScreen, cut(onScreen, 200.0))
    val state = session.state.value
    val index = ListeningIndex(state.document)
    assertTrue(index.hit("page", 300f, 220f, 1f).isEmpty())
    assertEquals(listOf(AudioAnchor("part", 618, 800)), index.hit("page", 450f, 220f, 1f))
    assertEquals(split, state.page)
    // The same gesture calculated on the restored page is a real edit.
    session.editFrom(state.page, cut(state.page, 200.0))
    assertEquals(listOf(100f to 182f, 218f to 282f, 318f to 500f),
      session.state.value.page.strokes.map { it.points.x(0) to it.points.x(it.points.size - 1) })
    session.undo()
    assertEquals(split, session.state.value.page)
    assertTrue(session.flush())
  }

  @Test fun delayedLiveCutsKeepOnlyTheFamiliesOfUnchangedRootsInDrawingOrder() {
    val old = NotePage(strokes = listOf(line(), line("same", 310f), line("gone", 330f)))
    val gesture = EraseGesture(old, 16f, highlighterOnly = false, wholeStroke = false)
    gesture.extend(listOf(SheetPoint(200.0, 180.0), SheetPoint(200.0, 350.0)))
    gesture.extend(listOf(SheetPoint(400.0, 350.0), SheetPoint(400.0, 180.0)))
    val restored = line().copy(audio = word)
    val top = line("new", 340f)
    val current = old.copy(strokes = listOf(restored, line("same", 310f), top))
    val merged = current.merge(old, gesture.result())
    val expected = gesture.rebase(current).result()
    assertEquals(5, expected.strokes.size)
    assertEquals(expected, merged)
    assertSame(restored, merged.strokes.first())
    assertSame(top, merged.strokes.last())
  }

  @Test fun wholeEraserAndLassoOnlyChangeObjectsStillMatchingTheSelection() {
    val old = NotePage(strokes = listOf(line(), line("same", 310f)))
    val moved = InkEdits.move(old, setOf("line"), 8f, 0f)
    assertEquals(listOf(moved.strokes.first()), moved.merge(old, cut(old, 200.0, whole = true)).strokes)
    val drag = InkEdits.move(old, setOf("line", "same"), 1f, 3f)
    assertEquals(listOf(moved.strokes.first(), drag.strokes.last()), moved.merge(old, drag).strokes)
    val trimmed = cut(old, 100.0)
    assertEquals(listOf(moved.strokes.first(), trimmed.strokes.last()), moved.merge(old, trimmed).strokes)
  }

  @Test fun delayedPenAdditionStillFollowsTheLatestPrefixAndOriginalFragmentsStayIndependent() {
    val root = NotePage(strokes = listOf(line()))
    val old = cut(root, 300.0)
    val current = old.copy(strokes = listOf(old.strokes.last()))
    val fresh = line("fresh")
    val added = current.merge(old, old.copy(strokes = StrokeAppend(old.strokes, fresh))).strokes
    assertEquals(current.strokes + fresh, added)
    assertTrue(added is StrokeAppend && added.follows(current.strokes))
    assertEquals(cut(current, 400.0), current.merge(old, cut(old, 400.0)))
  }

  private fun PageText.type(at: Int, insert: String, audio: AudioAnchor? = null, chooseBold: Boolean = false): PageText {
    val editor = PageTextEditor(this)
    editor.select(at)
    if (chooseBold) editor.toggleBold()
    val edits = PendingTextEdits()
    edits.record(at, 0, insert.length)
    assertTrue(edits.commit(editor, value.replaceRange(at, at, insert), audio))
    return editor.page
  }

  @Test fun lateImeAfterRestoringARecordingPreservesTheOldJumpAndTheNewKeystroke() = runBlocking {
    val body = PageText("a", anchors = listOf(TextAnchor(0, 1, word)))
    val initial = NotePage("page", text = body, strokes = listOf(line()))
    val session = session(initial)
    session.removeRecording("voice")
    val old = session.state.value.page
    assertTrue(old.text.anchors.isEmpty())
    session.undo()
    session.editFrom(old, old.copy(text = old.text.type(1, "b")))
    val state = session.state.value
    assertEquals(initial.copy(text = body.copy(value = "ab")), state.page)
    assertEquals(listOf(word), ListeningIndex(state.document).hit("page", 0f, 0f, 1f, 0))
    session.undo()
    assertEquals(initial, session.state.value.page)
    session.redo()
    assertEquals(state.page, session.state.value.page)
    assertTrue(session.flush())
  }

  @Test fun aRestoredAnchorSplitsAroundNewTimedTextAndAnObsoleteOneStaysRemoved() {
    val plain = NotePage(text = PageText("ab"))
    val linked = plain.copy(text = PageText("ab", anchors = listOf(TextAnchor(0, 2, word))))
    val now = AudioAnchor("part", 950, 1050)
    for ((old, current) in listOf(plain to linked, linked to plain)) {
      val typed = old.copy(text = old.text.type(1, "🙂", now))
      val expected = current.text.type(1, "🙂", now.copy(endMs = 1000))
      assertEquals(expected, current.merge(old, typed).text)
    }
  }

  @Test fun clippingToTheFinishedRecordingCannotTurnARemovedAnchorIntoANewOne() {
    val draft = AudioAnchor("part", 950, 1050)
    val old = NotePage(text = PageText("a", anchors = listOf(TextAnchor(0, 1, draft))))
    val restored = old.copy(text = PageText("a"))
    val typed = old.copy(text = old.text.type(1, "b"))
    assertEquals(PageText("ab"), restored.merge(old, typed).text)
  }

  @Test fun lateTypingInheritsRestoredFormattingInBothDirectionsIncludingParagraphs() {
    val plain = NotePage(text = PageText("a", anchors = listOf(TextAnchor(0, 1, word))))
    val styled = plain.copy(text = plain.text.copy(spans = listOf(TextSpan(0, 1, italic)),
      paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(quote = true)))))
    for ((old, current) in listOf(styled to plain, plain to styled)) {
      for (chooseBold in listOf(false, true)) {
        val typed = old.copy(text = old.text.type(1, "b\nc", chooseBold = chooseBold))
        assertEquals(current.text.type(1, "b\nc", chooseBold = chooseBold), current.merge(old, typed).text)
      }
    }
  }

  @Test fun aRestoredSuffixComesBeforeTheNewKeyWithoutBringingBackAnUndoneStyle() {
    val old = NotePage(text = PageText("a", spans = listOf(TextSpan(0, 1, italic))))
    val restored = old.copy(text = PageText("ab", anchors = listOf(TextAnchor(1, 2, word))))
    for (chooseBold in listOf(false, true)) {
      val typed = old.copy(text = old.text.type(1, "c", chooseBold = chooseBold))
      assertEquals(restored.text.type(2, "c", chooseBold = chooseBold), restored.merge(old, typed).text)
    }
  }

  @Test fun aDelayedFormatCommandKeepsIndependentRestoredStylesAndAudio() {
    val old = NotePage(text = PageText("ab", listOf(TextSpan(0, 1, italic))))
    val restored = old.copy(text = PageText("ab", anchors = listOf(TextAnchor(0, 2, word))))
    val editor = PageTextEditor(old.text)
    editor.select(1, 2)
    editor.toggleBold()
    val merged = restored.merge(old, old.copy(text = editor.page))
    assertEquals(restored.text.copy(spans = listOf(TextSpan(1, 2, bold))), merged.text)
  }

  @Test fun whenOnlyInkChangedDoNotReinterpretIndependentImeCorrectionsOrTheirTiming() {
    val old = NotePage(text = PageText("ab", listOf(TextSpan(0, 1, bold), TextSpan(1, 2, italic))))
    val current = old.copy(strokes = listOf(line()))
    val editor = PageTextEditor(old.text)
    val edits = PendingTextEdits()
    edits.record(0, 1, 2)
    edits.record(2, 1, 3)
    assertTrue(edits.commit(editor, "AABBB", word))
    assertEquals(listOf(TextSpan(0, 2, bold), TextSpan(2, 5, italic)), editor.page.spans)
    assertEquals(current.copy(text = editor.page), current.merge(old, old.copy(text = editor.page)))
  }

  @Test fun anExistingStrokeKeepsItsIdIfItCollidesWithANewFragment() {
    val old = NotePage(strokes = listOf(line()))
    val split = cut(old, 200.0)
    val existing = line(split.strokes.last().id, 340f)
    val current = old.copy(strokes = old.strokes + existing)
    val result = current.merge(old, split)
    assertSame(existing, result.strokes.last())
    assertEquals(split.strokes.map { it.points }, result.strokes.dropLast(1).map { it.points })
    assertNotEquals(existing.id, result.strokes[1].id)
  }

  @Test fun aRejectedLassoMoveDoesNotDetachTheRestoredPhoto() {
    val photo = PageImage("photo", Asset("b".repeat(64), 100, "image/png"), 0f, 20f, 60f, 40f)
    val old = NotePage(text = PageText("a\n", figures = listOf(TextFigure(1, 64, photo.id))),
      strokes = listOf(line()), images = listOf(photo))
    val locked = old.copy(images = listOf(photo.copy(locked = true)))
    val moved = InkEdits.move(old, setOf("line", photo.id), 20f, 20f)
    assertEquals(locked.copy(strokes = moved.strokes), locked.merge(old, moved))
    val other = line("extra", 310f)
    val current = old.copy(strokes = old.strokes + other)
    assertEquals(moved.copy(strokes = moved.strokes + other), current.merge(old, moved))
  }

  @Test fun aNewTimestampIdentifiesAnInsertionBeforeAnIdenticalLetter() {
    val old = NotePage(text = PageText("a"))
    val restored = old.copy(text = PageText("a", anchors = listOf(TextAnchor(0, 1, word))))
    val now = AudioAnchor("part", 950)
    for (offset in 0..1) {
      val typed = old.copy(text = old.text.type(offset, "a", now))
      assertEquals(restored.text.type(offset, "a", now), restored.merge(old, typed).text)
    }
  }

  @Test fun anOldJumpShiftedAcrossIdenticalLettersIsNotAFreshRecordingTime() {
    val old = NotePage(text = PageText("a", anchors = listOf(TextAnchor(0, 1, word))))
    val restored = old.copy(text = PageText("a", anchors = listOf(TextAnchor(0, 1, AudioAnchor("part", 200)))))
    val typed = old.copy(text = old.text.type(0, "a"))
    val expected = restored.copy(text = restored.text.type(0, "a"))
    assertEquals(expected, restored.merge(old, typed))
    assertEquals(restored, expected.merge(typed, old))
  }

  @Test fun unrelatedAnchorRestorationDoesNotCoalesceTheTimesOfMultipleCorrections() {
    val old = NotePage(text = PageText("ab cd"))
    val restored = old.copy(text = PageText("ab cd", anchors = listOf(TextAnchor(0, 1, word))))
    fun correct(text: PageText): PageText {
      val editor = PageTextEditor(text)
      val edits = PendingTextEdits()
      edits.record(1, 1, 1)
      edits.record(4, 1, 1)
      assertTrue(edits.commit(editor, "aB cD", AudioAnchor("part", 850)))
      return editor.page
    }
    assertEquals(correct(restored.text), restored.merge(old, old.copy(text = correct(old.text))).text)
  }

  @Test fun correctionsAroundARestoredWordRetainTheWordsStyleAndTime() {
    fun corrected(text: PageText): Pair<PageText, PendingTextEdits.Batch> {
      val editor = PageTextEditor(text)
      val edits = PendingTextEdits()
      edits.record(0, 1, 1)
      edits.record(2, 1, 1)
      val batch = requireNotNull(edits.batch(text.value))
      assertTrue(edits.commit(editor, "AbC"))
      return editor.page to batch
    }
    val before = NotePage(text = PageText("abc"))
    val middle = PageText("abc", spans = listOf(TextSpan(1, 2, italic)), anchors = listOf(TextAnchor(1, 2, word)))
    val restored = before.copy(text = middle)
    val (next, commands) = corrected(before.text)
    val result = book(restored).applyPageChange(restored, before, before.copy(text = next), commands)
    assertEquals(corrected(middle).first, result.text)
  }

  @Test fun replacingTheWholeWordDoesNotInventTwoSeparateCommands() {
    val old = NotePage(text = PageText("abc"))
    val live = old.copy(text = PageText("abc", spans = listOf(TextSpan(1, 2, italic)),
      anchors = listOf(TextAnchor(1, 2, word))))
    val expected = PageTextEditor(live.text).apply { replace(0, 3, "AbC") }.page
    assertEquals(expected, live.merge(old, old.copy(text = PageText("AbC"))).text)
  }
}
