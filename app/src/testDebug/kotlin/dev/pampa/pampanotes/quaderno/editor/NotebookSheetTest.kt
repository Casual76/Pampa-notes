package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class NotebookSheetTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private val edits = mutableListOf<NotePage>()

  init {
    sheet.onChange = { edits.add(it) }
    sheet.bind(NotePage(), NotebookTools(), dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun send(action: Int, down: Boolean = false, position: Float = 300f) {
    val props = MotionEvent.PointerProperties().apply {
      id = 4
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    }
    val coords = MotionEvent.PointerCoords().apply {
      x = position
      y = 315f
      pressure = .62f
      orientation = -.25f
      setAxisValue(MotionEvent.AXIS_TILT, .3f)
    }
    val event = MotionEvent.obtain(100, 103, action, 1, arrayOf(props), arrayOf(coords), 0,
      if (down) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    try {
      if (action == MotionEvent.ACTION_HOVER_MOVE) sheet.dispatchGenericMotionEvent(event)
      else sheet.dispatchTouchEvent(event)
    } finally { event.recycle() }
  }

  @Test fun startingToWriteCancelsAPendingPageChangeBeforeTheStrokeIsCommitted() = kotlinx.coroutines.runBlocking {
    val work = SelectionWork()
    val rendering = kotlinx.coroutines.CompletableDeferred<Unit>()
    val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
    var published = false
    val job = requireNotNull(work.transfer(this, emptySet(), {
      rendering.complete(Unit)
      ready.await()
      published = true
      true
    }, { fail("Unexpected change of active page") }))
    rendering.await()
    sheet.onGestureStart = { work.cancel() }
    send(MotionEvent.ACTION_DOWN, position = 300f)
    send(MotionEvent.ACTION_MOVE, position = 325f)
    ready.complete(Unit)
    job.join()
    assertFalse(published)
    send(MotionEvent.ACTION_UP, position = 355f)
    assertEquals(3, sheet.page.strokes.single().points.size)
    assertEquals(1, edits.size)
  }

  @Test fun switchingBackToTextExtendingBelowTheNominalPagePreservesTheReadingPosition() {
    val a = NotePage(height = 1200f, text = PageText("Riga\n".repeat(220)))
    val b = NotePage()
    fun layout() {
      sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 1080, 780)
    }
    val view = doubleArrayOf(2.0, 500.0, 4500.0)
    sheet.lastView = view
    sheet.bind(a, NotebookTools(), false, true)
    layout()
    assertEquals(4500.0, sheet.transform!!.readingPoint.y, .01)
    sheet.lastView = DoubleArray(3)
    sheet.bind(b, NotebookTools(), false, true)
    layout()
    sheet.lastView = view
    sheet.bind(a, NotebookTools(), false, true)
    layout()
    assertEquals(2.0, sheet.transform!!.zoom, .001)
    assertEquals(4500.0, sheet.transform!!.readingPoint.y, .01)
  }

  @Test fun onlyAReleaseWithoutContactOpensOrRepositionsTheWheel() {
    val wheels = mutableListOf<WheelPlacement>()
    sheet.onWheel = { placement -> placement?.let(wheels::add) }
    send(MotionEvent.ACTION_HOVER_MOVE)
    send(MotionEvent.ACTION_HOVER_MOVE, true)
    assertTrue(wheels.isEmpty())
    send(MotionEvent.ACTION_HOVER_MOVE, position = 370f)
    send(MotionEvent.ACTION_HOVER_MOVE, true)
    send(MotionEvent.ACTION_HOVER_MOVE, position = 540f)
    assertEquals(listOf(370.0, 540.0), wheels.map { it.anchor.x })
    send(MotionEvent.ACTION_HOVER_MOVE, true)
    send(MotionEvent.ACTION_DOWN, true)
    send(MotionEvent.ACTION_UP, true)
    send(MotionEvent.ACTION_HOVER_MOVE)
    assertEquals(2, wheels.size)
    assertTrue(edits.isEmpty())
  }

  @Test fun aDotRemainsEditableAndTheSideButtonErasesWithoutInk() {
    send(MotionEvent.ACTION_DOWN)
    send(MotionEvent.ACTION_UP)
    val stroke = edits.single().strokes.single()
    assertEquals(300f, stroke.points.x(0), .001f)
    assertEquals(.62f, stroke.points.pressure(0)!!, .001f)
    assertEquals(.3f, stroke.points.tilt(0)!!, .001f)
    send(MotionEvent.ACTION_DOWN, true)
    send(MotionEvent.ACTION_UP)
    assertEquals(2, edits.size)
    assertTrue(edits.last().strokes.isEmpty())
    send(MotionEvent.ACTION_DOWN)
    send(MotionEvent.ACTION_CANCEL)
    assertEquals(2, edits.size)
  }

  @Test fun aLaserNeverEditsTheDocument() {
    sheet.bind(NotePage(), NotebookTools(selected = EditorTool.LASER), dark = true, paginated = false)
    send(MotionEvent.ACTION_DOWN)
    send(MotionEvent.ACTION_MOVE, position = 450f)
    send(MotionEvent.ACTION_UP, position = 500f)
    assertTrue(edits.isEmpty())
  }

  @Test fun insertingTextAboveTheInkDoesNotChangeTheStroke() {
    send(MotionEvent.ACTION_DOWN)
    send(MotionEvent.ACTION_UP)
    val page = edits.single()
    sheet.bind(page, NotebookTools(selected = EditorTool.TEXT), dark = false, paginated = false)
    sheet.editor.text.insert(0, "Riga\n".repeat(20))
    assertEquals(PageText("Riga\n".repeat(20)), edits.last().text)
    assertSame(page.strokes.single(), edits.last().strokes.single())
  }

  @Test fun defaultFingerInputDoesNotWrite() {
    val down = MotionEvent.obtain(0, 100, MotionEvent.ACTION_DOWN, 300f, 300f, 0)
    val up = MotionEvent.obtain(0, 160, MotionEvent.ACTION_UP, 300f, 100f, 0)
    sheet.dispatchTouchEvent(down)
    sheet.dispatchTouchEvent(up)
    assertTrue(edits.isEmpty())
    down.recycle()
    up.recycle()
  }

  @Test fun movingAFingerWhileTypingPansWithoutChangingTheCursor() {
    val page = NotePage(text = PageText("Riga\n".repeat(8)))
    sheet.bind(page, NotebookTools(selected = EditorTool.TEXT), false, false)
    sheet.editor.setSelection(2)
    for ((step, action) in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).withIndex()) {
      val event = MotionEvent.obtain(100, 100 + step * 30L, action, 250f, 610f - step * 110f, 0)
      sheet.dispatchTouchEvent(event)
      event.recycle()
    }
    assertTrue(sheet.transform!!.origin.y < -50)
    assertEquals(2, sheet.editor.selectionStart)
  }

  @Test fun hoveringWithTheButtonWorksWhileAFingerRestsOnThePaper() {
    val wheels = mutableListOf<WheelPlacement>()
    sheet.onWheel = { it?.let(wheels::add) }
    val down = MotionEvent.obtain(80L, 80L, MotionEvent.ACTION_DOWN, 600f, 600f, 0)
    sheet.dispatchTouchEvent(down)
    down.recycle()
    send(MotionEvent.ACTION_HOVER_MOVE)
    send(MotionEvent.ACTION_HOVER_MOVE, true)
    send(MotionEvent.ACTION_HOVER_MOVE)
    assertEquals(1, wheels.size)
  }

  @Test fun stylusWorkCommitsTheComposingWordBeforeTheStroke() {
    sheet.bind(NotePage(), NotebookTools(selected = EditorTool.TEXT), false, false)
    val input = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    input.setComposingText("caffè", 1)
    send(MotionEvent.ACTION_DOWN)
    send(MotionEvent.ACTION_UP)
    assertEquals("caffè", edits.first().text.value)
    assertTrue(edits.first().strokes.isEmpty())
    assertEquals("caffè", edits.last().text.value)
    assertEquals(1, edits.last().strokes.size)
  }

  @Test fun allTheVisibleThumbnailsFitTheBudgetSimultaneously() {
    val capacity = 40 * 1024 * 1024
    for (count in listOf(1, 7, 55, 500)) {
      val edge = visibleEdge(count, capacity)
      assertTrue(edge > 0 && count.toLong() * edge * edge * 4 < capacity)
    }
  }

  @Test fun timingStartsAtPenContactAndOnlyCommittedTextUsesTheRecordingClock() {
    var time: AudioAnchor? = AudioAnchor("part", 105)
    sheet.recordingTime = { time }
    send(MotionEvent.ACTION_DOWN)
    time = AudioAnchor("part", 380)
    send(MotionEvent.ACTION_UP, position = 410f)
    val page = edits.single()
    assertEquals(AudioAnchor("part", 105, 380), page.strokes.single().audio)
    sheet.bind(page, NotebookTools(selected = EditorTool.TEXT), false, false)
    sheet.editor.text.insert(0, "Forza")
    assertEquals(listOf(TextAnchor(0, 5, AudioAnchor("part", 380))), edits.last().text.anchors)
    time = null
    sheet.editor.text.insert(5, " in pausa")
    assertEquals(listOf(TextAnchor(0, 5, AudioAnchor("part", 380))), edits.last().text.anchors)
  }

  @Test fun tappingALinkedStrokeSeeksOnlyInPlaybackAndManualPanSuspendsFollowing() {
    val part = RecordingPart("part", Asset("a".repeat(64), 100, "audio/wav"), 5000)
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(130f, 340f, 0) }.build(),
      audio = AudioAnchor(part.id, 500))
    val lower = stroke.copy(id = "lower", points = InkPoints.Builder().apply { add(180f, 2200f, 0) }.build(),
      audio = AudioAnchor(part.id, 3000))
    val page = NotePage(height = 3000f, strokes = listOf(stroke, lower))
    sheet.bind(page, NotebookTools(), false, false)
    val note = NotebookDocument(pages = listOf(page), recordings = listOf(Recording(parts = listOf(part))))
    val index = ListeningIndex(note)
    val played = mutableListOf<AudioAnchor>()
    var suspended = false
    sheet.listening.onJump = { played.addAll(it) }
    sheet.listening.onPan = { suspended = true }
    fun touch(action: Int, y: Float, time: Long) {
      val event = MotionEvent.obtain(100L, time, action, 130f, y, 0)
      sheet.dispatchTouchEvent(event)
      event.recycle()
    }
    touch(MotionEvent.ACTION_DOWN, 340f, 100)
    touch(MotionEvent.ACTION_UP, 340f, 130)
    assertTrue(played.isEmpty())
    sheet.listening.index = index
    touch(MotionEvent.ACTION_DOWN, 340f, 100)
    touch(MotionEvent.ACTION_UP, 340f, 130)
    assertEquals(listOf(stroke.audio), played)
    // Where one writes, any touch stops the paper: whoever has chosen what to hear starts it again. While reading a tap is only a tap.
    assertTrue(suspended)
    suspended = false
    sheet.readingOnly = true
    touch(MotionEvent.ACTION_DOWN, 340f, 100)
    touch(MotionEvent.ACTION_UP, 340f, 130)
    assertEquals(2, played.size)
    assertFalse(suspended)
    sheet.readingOnly = false
    sheet.listening.follow(index.at(part.id, 3000), android.graphics.Color.BLUE)
    assertTrue(sheet.transform!!.origin.y < -1000)
    touch(MotionEvent.ACTION_DOWN, 340f, 100)
    touch(MotionEvent.ACTION_MOVE, 160f, 120)
    touch(MotionEvent.ACTION_UP, 68f, 130)
    assertTrue(suspended)
    assertEquals(2, played.size)
    assertTrue(edits.isEmpty())
  }

  @Test fun aStrokeEndingAfterAbortedCaptureDoesNotReintroduceAnOrphanLink() {
    var now: AudioAnchor? = AudioAnchor("missing", 40)
    sheet.recordingTime = { now }
    send(MotionEvent.ACTION_DOWN)
    now = null
    send(MotionEvent.ACTION_UP, position = 370f)
    val drawn = edits.single()
    assertNull(drawn.strokes.single().audio)
    NotebookDocument(pages = listOf(drawn)).validate()
  }

  @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
  @Test fun eitherHalfOfACharacterPointsToThatCharacterInMixedText() {
    val page = NotePage(text = PageText("AB مرحبا Z"))
    sheet.bind(page, NotebookTools(), false, false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    val layout = requireNotNull(sheet.editor.layout)
    val y = sheet.editor.totalPaddingTop + layout.getLineBottom(0) * .5f
    for (offset in listOf(0, 1, 4, 5)) {
      val first = layout.getPrimaryHorizontal(offset)
      val last = layout.getPrimaryHorizontal(offset + 1)
      for (share in listOf(.25f, .75f)) {
        val x = sheet.editor.totalPaddingLeft + first * (1f - share) + last * share
        assertEquals(offset, sheet.listening.textPosition(x, y))
      }
    }
  }

  @Test fun leadingBlankRowsDoNotMakeTextOnlyNotesDisappearFromPreviews() {
    val blank = "\n".repeat(6100)
    val page = NotePage(text = PageText(blank + "Energia", spans =
      listOf(TextSpan(blank.length, blank.length + 7, TextStyle(bold = true)))))
    val preview = page.previewText()
    assertEquals("Energia", preview.text.value)
    assertEquals(0, preview.text.spans.single().start)
    assertTrue(preview.text.spans.single().style.bold)
    assertEquals(blank + "Energia", page.text.value)
  }

  @Test fun changingPageDuringAnImeBatchCannotWriteTheOldTextOnTheNewPage() {
    val first = NotePage(text = PageText("A"))
    val second = NotePage(text = PageText("B"))
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    sheet.bind(first, keyboard, false, true)
    sheet.editor.onBeginBatchEdit()
    sheet.editor.text.append("123")
    sheet.editor.toggleBold()
    sheet.bind(second, keyboard, false, true)
    sheet.editor.onEndBatchEdit()
    assertEquals("A123", edits.first().text.value)
    assertTrue(edits.all { it.id == first.id })
    assertEquals(second, sheet.page)
    assertEquals(second.text, sheet.editor.pageText)
    assertEquals("B", sheet.editor.text.toString())
  }

  @Test fun selectionFromAPreviousPageIsNotAppliedToTheNextOne() {
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    sheet.bind(NotePage(text = PageText("luce")), keyboard, false, true)
    sheet.editor.setSelection(0, 4)
    val next = NotePage(text = PageText("onda lunga"))
    sheet.bind(next, keyboard, false, true)
    assertEquals(0, sheet.editor.selectionStart)
    assertEquals(0, sheet.editor.selectionEnd)
    val input = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    input.commitText("X", 1)
    assertEquals("Xonda lunga", sheet.page.text.value)
    val restored = NotebookSheet(sheet.context)
    restored.savedSelection = intArrayOf(3, 5)
    restored.bind(sheet.page, keyboard, false, true)
    assertEquals(3, restored.editor.selectionStart)
    assertEquals(5, restored.editor.selectionEnd)
  }

  @Test fun anImeCommitBetweenPageSwitchAndRecompositionUpdatesTheOriginalPage() {
    val first = NotePage(text = PageText("A"))
    val second = NotePage(text = PageText("B"))
    val book = NotebookDocument(pages = listOf(first, second), paginated = true)
    val session = dev.pampa.pampanotes.core.quaderno.editing.NotebookSession(book) { note, _ ->
      note.copy(revision = note.revision + 1)
    }
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    sheet.commitPage = { before, edited -> session.editFrom(before, edited) }
    sheet.bind(first, keyboard, false, true)
    sheet.editor.setSelection(1)
    val input = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    input.beginBatchEdit()
    input.commitText("b", 1)
    session.showPage(1)
    sheet.bind(session.state.value.page, keyboard, false, true)
    input.endBatchEdit()
    assertEquals("Ab", session.state.value.document.pages[0].text.value)
    assertEquals(second, session.state.value.page)
    assertEquals("B", sheet.editor.text.toString())
    assertEquals(0, sheet.editor.selectionEnd)
  }

  @Test fun fastTypingContinuesAfterTheRedoEvenBeforeTheNextFrame() {
    val original = NotePage(text = PageText("A"))
    val document = NotebookDocument(pages = listOf(original))
    val session = dev.pampa.pampanotes.core.quaderno.editing.NotebookSession(document) { note, _ ->
      note.copy(revision = note.revision + 1)
    }
    sheet.commitPage = { before, edited -> session.editFrom(before, edited) }
    sheet.bind(original, NotebookTools(selected = EditorTool.TEXT), false, false)
    sheet.editor.setSelection(1)
    val input = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    session.edit(original.copy(text = PageText("AB")))
    session.undo()
    session.redo()
    input.commitText("C", 1)
    assertEquals("ABC", sheet.editor.text.toString())
    input.commitText("D", 1)
    assertEquals("ABCD", session.state.value.page.text.value)
    assertEquals(4, sheet.editor.selectionStart)
  }

  @Test fun ariaUsesTypedSelectionFirstAndOnlyTheVisibleBandOfALongSheet() {
    val page = NotePage(height = 3500f, text = PageText("Energia e lavoro\n".repeat(90)))
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    sheet.bind(page, keyboard, false, false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    sheet.editor.setSelection(0, 7)
    val part = sheet.ariaFocus()
    assertEquals(dev.pampa.pampanotes.core.quaderno.aria.TextRange(0, 7), part.selection)
    assertNull(part.area)
    sheet.editor.setSelection(0)
    sheet.restore(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(540.0, 1450.0), 2.0)
    val view = sheet.ariaFocus()
    assertNull(view.selection)
    assertEquals(540.0, view.area!!.right - view.area.left, 0.1)
    assertEquals(390.0, view.area.bottom - view.area.top, 0.1)
    assertTrue(view.visibleText!!.start > 0)
    assertTrue(view.visibleText.end < page.text.value.length)
    sheet.bind(page, keyboard, false, true)
    assertNull(sheet.ariaFocus().area)
  }

  @Test fun reviewingTheLassoDoesNotClearOrExpandTheSelection() {
    fun point(x: Float) = PenStroke(points = InkPoints.Builder().apply { add(x, 130f, 0) }.build())
    val chosen = point(110f)
    val page = NotePage(strokes = listOf(chosen, point(910f)))
    sheet.bind(page, NotebookTools(selected = EditorTool.LASSO, rectangle = true, drawWithFinger = true), false, false)
    fun at(action: Int, x: Float, y: Float, time: Long) {
      val event = MotionEvent.obtain(100L, time, action, x, y, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    at(MotionEvent.ACTION_DOWN, 60f, 50f, 100)
    at(MotionEvent.ACTION_MOVE, 160f, 160f, 130)
    at(MotionEvent.ACTION_UP, 180f, 190f, 160)
    val target = sheet.ariaFocus()
    assertEquals(setOf(chosen.id), target.objects)
    assertTrue(requireNotNull(target.area).right < 200)
    assertEquals(target, sheet.ariaFocus())
    assertEquals(setOf(chosen.id), sheet.selectedObjects()!!.first)
    assertTrue(edits.isEmpty())
  }

  @Test fun keyboardPhotoKeepsTheOriginalPageAndCursorAndRejectsLateContent() {
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    val page = NotePage(height = 6000f)
    val target = dev.pampa.pampanotes.core.quaderno.input.SheetPoint(610.0, 3300.0)
    val positions = mutableListOf<Pair<String, dev.pampa.pampanotes.core.quaderno.input.SheetPoint>>()
    sheet.onIncomingPhoto = { id, point, image ->
      assertEquals(0, requireNotNull(image.cursor).resolve(page.text.value))
      positions += id to point
      image.close()
      true
    }
    sheet.bind(page, keyboard, false, false)
    sheet.restore(target, 3.0)
    val info = android.view.inputmethod.EditorInfo()
    val connection = requireNotNull(sheet.editor.onCreateInputConnection(info))
    val content = android.view.inputmethod.InputContentInfo(android.net.Uri.parse("content://demo/image/1"),
      android.content.ClipDescription("Image", arrayOf("image/png")), null)
    assertTrue(connection.commitContent(content, 0, null))
    assertEquals(page.id to target, positions.single())
    sheet.bind(NotePage(), keyboard, false, false)
    assertFalse(connection.commitContent(content, 0, null))
    assertEquals(1, positions.size)
    assertTrue(edits.isEmpty())
  }

  @Test fun cursorContinuesBelowThePhotoEvenOnAnEmptyLineOrBetweenTwoLineBreaks() {
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    for (before in listOf("", "\n", "a\n\nb", "a\nb")) {
      val at = before.indexOf('\n').coerceAtLeast(0)
      val page = NotePage(text = PageText(before))
      sheet.bind(page, keyboard, false, false)
      sheet.editor.setSelection(at)
      sheet.bind(page.copy(text = PageText(before.replaceRange(at, at, "\n"),
        figures = listOf(TextFigure(at, 164, "photo")))), keyboard, false, false)
      assertEquals(at + 1, sheet.editor.selectionStart)
      assertEquals(at + 1, sheet.editor.selectionEnd)
    }
  }

  @Test fun aPhotoDeliveredInAnEmptyImeBatchBindsAsSoonAsTheBatchEnds() {
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    val old = NotePage(text = PageText("AB"))
    val photo = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
      left = 40f, top = 120f, width = 300f, height = 140f)
    val updated = old.copy(text = PageText("A\nB", figures = listOf(TextFigure(1, 164, photo.id))),
      images = listOf(photo))
    sheet.bind(old, keyboard, false, false)
    val input = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    assertTrue(input.beginBatchEdit())
    sheet.bind(updated, keyboard, false, false)
    input.endBatchEdit()
    assertEquals(updated.text, sheet.editor.pageText)
    assertEquals(updated, sheet.page)
    assertTrue(edits.isEmpty())
  }

  @Test fun incomingPhotoPreservesASelectionMadeWhileTheCopyWasRunning() {
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    for (text in listOf("abcd", "שלום")) {
      for ((start, end) in listOf(0 to 2, 2 to 0, 2 to 4, 4 to 2)) {
        val old = NotePage(text = PageText(text))
        val next = old.copy(text = PageText(text.replaceRange(2, 2, "\n"),
          figures = listOf(TextFigure(2, 164, "photo"))))
        sheet.bind(old, keyboard, false, false)
        sheet.editor.setSelection(start, end)
        sheet.bind(next, keyboard, false, false)
        val shift = if (minOf(start, end) < 2) 0 else 1
        assertEquals(start + shift, sheet.editor.selectionStart)
        assertEquals(end + shift, sheet.editor.selectionEnd)
      }
    }
  }

  @Test fun previousInputConnectionsCannotReadOrCutWordsOnTheNextPage() {
    val keyboard = NotebookTools(selected = EditorTool.TEXT)
    sheet.bind(NotePage(text = PageText("luce")), keyboard, false, true)
    fun connect() = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    val early = connect()
    val late = connect()
    val next = NotePage(text = PageText("onda lunga"))
    sheet.bind(next, keyboard, false, true)
    sheet.editor.setSelection(0, 4)
    for (old in listOf(early, late)) {
      assertTrue(old.getSelectedText(0).isNullOrEmpty())
      old.performContextMenuAction(android.R.id.cut)
      old.commitText("X", 1)
      old.deleteSurroundingText(0, 2)
      old.setSelection(4, 7)
      old.setComposingText("ritardo", 1)
      old.finishComposingText()
      old.closeConnection()
    }
    assertEquals(next, sheet.page)
    assertEquals("onda lunga", sheet.editor.text.toString())
    assertEquals(0, sheet.editor.selectionStart)
    assertEquals(4, sheet.editor.selectionEnd)
    assertTrue(edits.isEmpty())
    connect().commitText("onda!", 1)
    assertEquals("onda! lunga", sheet.page.text.value)
  }

  @Test fun returningToThePenDismissesTheKeyboardEvenWhenComposeHasAlreadyClearedFocus() {
    val typing = NotebookTools(selected = EditorTool.TEXT)
    sheet.bind(sheet.page, typing, false, false)
    val ime = requireNotNull(sheet.context.getSystemService(android.view.inputmethod.InputMethodManager::class.java))
    val visibility = org.robolectric.Shadows.shadowOf(ime)
    ime.showSoftInput(sheet.editor, 0)
    assertTrue(visibility.isSoftInputVisible)
    sheet.editor.finishEditing()
    sheet.editor.clearFocus()
    assertFalse(sheet.editor.hasFocus())
    sheet.bind(sheet.page, NotebookTools(), false, false)
    assertFalse(visibility.isSoftInputVisible)
    // An ordinary pen redraw must not dismiss the keyboard opened by another field.
    ime.showSoftInput(sheet.editor, 0)
    sheet.bind(sheet.page, NotebookTools(), true, false)
    assertTrue(visibility.isSoftInputVisible)
    ime.hideSoftInputFromWindow(sheet.windowToken, 0)
  }

  @Test fun leavingTypingCommitsTheComposingWordAndRejectsLateEditsUntilTypingResumes() {
    val typing = NotebookTools(selected = EditorTool.TEXT)
    sheet.bind(sheet.page, typing, false, false)
    fun connection() = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    val old = connection()
    old.setComposingText("onde", 1)
    sheet.editor.finishEditing()
    sheet.editor.clearFocus()
    sheet.bind(sheet.page, NotebookTools(), false, false)
    assertEquals("onde", sheet.page.text.value)
    old.commitText("ritardo", 1)
    old.deleteSurroundingText(1, 0)
    assertEquals("onde", sheet.editor.text.toString())
    assertEquals("onde", sheet.page.text.value)
    sheet.bind(sheet.page, typing, false, false)
    val fresh = connection()
    old.commitText("X", 1)
    fresh.commitText(" e lenti", 1)
    assertEquals("onde e lenti", sheet.page.text.value)
    fresh.closeConnection()
  }
}
