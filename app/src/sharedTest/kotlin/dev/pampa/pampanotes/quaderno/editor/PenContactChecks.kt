package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.MotionEvent.*
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetRuler
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*

/** Synthetic samples, without a real window, personal library or system input. Call on Main. */
internal class PenContactChecks(context: Context) {
  private val sheet = NotebookSheet(context)
  private var now = SystemClock.uptimeMillis()
  private var down = now
  private var wheels = 0
  private var changes = 0
  private val density = context.resources.displayMetrics.density
  private data class Tip(val x: Float, val y: Float, val id: Int = 4, val size: Float = 4f)
  private val pen = Tip(320f, 320f)
  private val finger = Tip(720f, 600f, id = 2)
  private val palm = finger.copy(size = 220f * density)

  private fun open(pages: Int = 1, useFinger: Boolean = false) {
    sheet.wet.surfaceFactory = { _, _ -> null }
    sheet.onWheel = { if (it != null) wheels++ }
    sheet.onChange = { changes++ }
    val tools = NotebookTools(shapes = false, writingGuide = false, drawWithFinger = useFinger, wholeStroke = true)
    sheet.bind(List(pages) { NotePage() }, 0, tools, dark = false, paginated = pages > 1)
    size()
    wheels = 0
    changes = 0
    now += 1_000
  }

  /** One MOVE which carries all of [path]: the last one is where the pen is, the others are its history. */
  private fun sweep(vararg path: Tip) {
    val props = arrayOf(MotionEvent.PointerProperties().apply { id = pen.id; toolType = TOOL_TYPE_STYLUS })
    fun at(tip: Tip) = arrayOf(MotionEvent.PointerCoords().apply { x = tip.x; y = tip.y; pressure = .6f; touchMajor = tip.size })
    now += 10
    val event = MotionEvent.obtain(down, now, ACTION_MOVE, 1, props, at(path.first()), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    for (tip in path.drop(1)) { now += 5; event.addBatch(now, at(tip), 0) }
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun send(action: Int, vararg points: Tip, pressed: Boolean = false, withdrawn: Boolean = false) {
    now += 10
    if (action == ACTION_DOWN) down = now
    val props = Array(points.size) { i -> MotionEvent.PointerProperties().apply {
      id = points[i].id
      toolType = if (id == pen.id) TOOL_TYPE_STYLUS else TOOL_TYPE_FINGER
    } }
    val coords = Array(points.size) { i -> MotionEvent.PointerCoords().apply {
      x = points[i].x
      y = points[i].y
      pressure = .6f
      touchMajor = points[i].size
    } }
    val source = if (points.any { it.id == pen.id }) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
    val event = MotionEvent.obtain(down, now, action, points.size, props, coords, 0,
      if (pressed) BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0, source, if (withdrawn) FLAG_CANCELED else 0)
    try {
      if (action == ACTION_HOVER_MOVE || action == ACTION_HOVER_ENTER) sheet.dispatchGenericMotionEvent(event)
      else sheet.dispatchTouchEvent(event)
    } finally { event.recycle() }
  }

  private fun arm() {
    send(ACTION_HOVER_ENTER, pen)
    send(ACTION_HOVER_MOVE, pen, pressed = true)
  }

  private fun dot(at: Tip = pen) {
    send(ACTION_DOWN, at)
    send(ACTION_UP, at)
  }

  private fun freshDot(expected: Int) {
    dot(Tip(700f, 320f))
    assertEquals(expected, sheet.page.strokes.size)
    assertEquals(1, sheet.page.strokes.last().points.size)
    assertEquals(0, wheels)
  }

  fun hideDuringTheButtonCycle() {
    for (contact in listOf(false, true)) {
      open()
      dot()
      val first = sheet.page
      arm()
      if (contact) {
        send(ACTION_DOWN, pen, pressed = true)
        assertTrue(sheet.displayedStrokes().isEmpty())
      }
      sheet.onVisibilityAggregated(false)
      sheet.onVisibilityAggregated(true)
      if (contact) send(ACTION_UP, pen)
      assertSame(first, sheet.page)
      dot()
      assertEquals(2, sheet.page.strokes.size)
      assertEquals(2, changes)
      assertEquals(0, wheels)
    }
    open()
    arm()
    sheet.onVisibilityAggregated(false)
    sheet.onVisibilityAggregated(true)
    send(ACTION_HOVER_MOVE, pen)
    freshDot(1)
  }

  fun navigateWithTipDown() {
    open(pages = 2)
    sheet.scrollToPage(1)
    dot()
    val second = sheet.page
    sheet.scrollToPage(0)
    arm()
    send(ACTION_DOWN, pen, pressed = true)
    sheet.scrollToPage(1)
    send(ACTION_UP, pen)
    assertSame(second, sheet.page)
    freshDot(2)
    open(pages = 2)
    send(ACTION_DOWN, pen)
    send(ACTION_MOVE, pen.copy(x = 340f))
    assertTrue(sheet.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
    assertEquals(1, sheet.activeIndex)
    send(ACTION_UP, pen.copy(x = 360f))
    assertTrue(sheet.pages.all { it.strokes.isEmpty() })
    freshDot(1)
    open()
    dot(pen.copy(x = 216f))
    val original = sheet.page
    arm()
    send(ACTION_DOWN, pen.copy(x = 180f), pressed = true)
    sheet.zoomStep(1.25)
    send(ACTION_UP, pen.copy(x = 180f))
    assertSame(original, sheet.page)
    freshDot(2)
  }

  fun aSecondPointerReportsRealSamples() {
    fun path(startY: Float, bendY: Float, pressed: Boolean, other: Tip) {
      if (pressed) arm()
      send(ACTION_DOWN, pen.copy(y = startY), pressed = pressed)
      // The pen changes index between events. Always follow its pointer id.
      send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), Tip(420f, bendY), other, pressed = pressed)
      send(ACTION_POINTER_UP, other, Tip(520f, bendY), pressed = pressed)
      send(ACTION_UP, Tip(620f, startY), pressed = pressed)
      if (pressed) send(ACTION_HOVER_MOVE, pen)
    }
    open()
    path(320f, 200f, false, finger)
    val points = sheet.page.strokes.single().points
    assertEquals(4, points.size)
    assertEquals(10, points.timeMs(1))
    assertEquals(20, points.timeMs(2))
    assertEquals(.6f, points.pressure(2)!!, .001f)
    open()
    dot(Tip(470f, 320f))
    val original = sheet.page
    path(320f, 200f, true, finger)
    assertSame(original, sheet.page)
    path(200f, 320f, true, palm)
    assertTrue(sheet.page.strokes.isEmpty())
    freshDot(1)
  }

  fun expandingContactCannotCommitInk() {
    for (late in listOf(false, true)) {
      open(useFinger = true)
      send(ACTION_DOWN, finger)
      if (!late) send(ACTION_MOVE, palm.copy(x = 710f))
      send(ACTION_UP, palm.copy(x = 710f))
      assertEquals(0, changes)
      freshDot(1)
    }
  }

  fun reflowRespectsTheLocalPositionOnTheSecondPage() {
    fun resizeFirst(height: Float) {
      val pages = listOf(sheet.pages[0].copy(height = height), sheet.pages[1])
      sheet.bind(pages, sheet.activeIndex, sheet.tools, false, true)
      size()
    }
    open(pages = 2)
    resizeFirst(440f)
    dot(Tip(300f, 680f))
    assertEquals(1, sheet.activeIndex)
    val existing = sheet.page
    val down = Tip(300f, 620f)
    val origin = sheet.pageOrigin()
    arm()
    send(ACTION_DOWN, down, pressed = true)
    assertEquals(1, sheet.displayedStrokes().size)
    resizeFirst(320f)
    assertNotEquals(origin, sheet.pageOrigin())
    send(ACTION_UP, down)
    assertSame(existing, sheet.page)

    open(pages = 2)
    sheet.scrollToPage(1)
    val fixed = sheet.pageOrigin()
    val strip = sheet.transform!!.origin
    send(ACTION_DOWN, pen)
    send(ACTION_MOVE, pen.copy(x = 390f))
    resizeFirst(sheet.pages[0].height + 120f)
    assertNotEquals(strip, sheet.transform!!.origin)
    assertEquals(fixed, sheet.pageOrigin())
    send(ACTION_UP, pen.copy(x = 440f))
    assertEquals(3, sheet.page.strokes.single().points.size)
  }

  fun ignoreMovesUntilAnotherContact() {
    open()
    send(ACTION_DOWN, pen)
    send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), pen, palm)
    sheet.zoomStep(1.25)
    val zoom = sheet.transform!!.zoom
    send(ACTION_MOVE, pen.copy(x = 305f), palm)
    send(ACTION_MOVE, palm, pen.copy(x = 265f))
    send(ACTION_POINTER_UP, palm, pen)
    send(ACTION_UP, pen)
    assertEquals(zoom, sheet.transform!!.zoom, .00001)
    freshDot(1)
    open(pages = 2)
    sheet.scrollToPage(1)
    dot()
    sheet.scrollToPage(0)
    send(ACTION_DOWN, finger)
    arm()
    sheet.scrollToPage(1)
    send(ACTION_UP, finger)
    dot()
    assertEquals(2, sheet.page.strokes.size)
  }

  fun aPalmDoesNotInvokeUndoOrCancelAnIndependentHover() {
    open()
    var undos = 0
    sheet.onUndoGesture = { undos++ }
    val other = finger.copy(x = 400f, id = 9)
    send(ACTION_DOWN, finger)
    send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), finger, other)
    send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), finger, other.copy(size = palm.size))
    send(ACTION_UP, finger)
    assertEquals(0, undos)
    send(ACTION_DOWN, palm)
    arm()
    send(ACTION_UP, palm)
    send(ACTION_HOVER_MOVE, pen)
    assertEquals(1, wheels)
  }

  fun aLostContactDoesNotSeekAudioOnTheDestinationPage() {
    val part = RecordingPart("part", Asset("a".repeat(64), 100, "audio/mp4"), 20_000)
    try {
      open(pages = 2)
      sheet.scrollToPage(1)
      sheet.recordingTime = { AudioAnchor("part", 400) }
      dot()
      val note = NotebookDocument(recordings = listOf(Recording(parts = listOf(part))),
        pages = sheet.pages, paginated = true)
      sheet.listening.index = ListeningIndex(note)
      var jumps = 0
      var pans = 0
      sheet.listening.onPan = { pans++ }
      sheet.listening.onJump = { jumps++ }
      val at = finger.copy(x = 320f, y = 320f)
      sheet.scrollToPage(0)
      send(ACTION_DOWN, at)
      sheet.scrollToPage(1)
      val other = at.copy(id = 9, x = 520f)
      send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), at, other)
      send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), at, other)
      // Lotto DN · Each hand which lands where one writes stops the paper. The lost contact adds nothing of its own.
      assertEquals(2, pans)
      assertTrue(sheet.listening.hitsAnchorAt(ScreenPoint(320.0, 320.0)))
      send(ACTION_UP, at)
      assertEquals(0, jumps)
      send(ACTION_DOWN, at)
      send(ACTION_UP, at.copy(size = palm.size))
      assertEquals(0, jumps)
      send(ACTION_DOWN, at.copy(size = palm.size))
      send(ACTION_UP, at)
      assertEquals(0, jumps)
      send(ACTION_DOWN, at)
      send(ACTION_MOVE, at.copy(y = 319f))
      send(ACTION_UP, at.copy(y = 319f))
      assertEquals(1, jumps)
    } finally {
      sheet.listening.index = null
      sheet.recordingTime = { null }
    }
  }

  fun textCannotBeReplayedOnTheNextPage() {
    open(pages = 2)
    sheet.scrollToPage(1)
    dot()
    val destination = sheet.page
    val keyboard = sheet.tools.copy(selected = EditorTool.TEXT, drawWithFinger = true)
    sheet.bind(sheet.pages, 0, keyboard, false, true)
    size()
    send(ACTION_DOWN, finger.copy(x = 220f, y = 320f))
    sheet.bind(sheet.pages, 1, keyboard.copy(selected = EditorTool.ERASER), false, true)
    size()
    send(ACTION_MOVE, finger.copy(x = 440f, y = 320f))
    send(ACTION_UP, finger.copy(x = 440f, y = 320f))
    assertSame(destination, sheet.page)
  }

  fun cancelStillClearsTheButtonWhileWaitingForAFreshContact() {
    open(pages = 2)
    sheet.scrollToPage(1)
    dot()
    sheet.scrollToPage(0)
    send(ACTION_DOWN, pen.copy(x = 440f))
    sheet.scrollToPage(1)
    arm()
    send(ACTION_CANCEL, pen)
    dot()
    assertEquals(2, sheet.page.strokes.size)
  }

  fun everyPointerParticipatesInPalmRejection() {
    open()
    val other = finger.copy(x = 400f, id = 9)
    var undos = 0
    sheet.onUndoGesture = { undos++ }
    val start = sheet.transform!!.zoom
    send(ACTION_DOWN, palm)
    send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), palm, other)
    send(ACTION_MOVE, palm, other.copy(x = 250f))
    send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), palm, other)
    send(ACTION_UP, finger)
    assertEquals(start, sheet.transform!!.zoom, .00001)
    for (first in listOf(false, true)) {
      send(ACTION_DOWN, finger)
      send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), if (first) palm else finger, other)
      send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), if (first) finger else palm, other)
      send(ACTION_UP, finger)
      assertEquals(0, undos)
    }
    open(pages = 2)
    send(ACTION_DOWN, finger)
    send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), finger, other)
    sheet.scrollToPage(1)
    send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), finger, other)
    send(ACTION_UP, finger)
    assertEquals(0, undos)
  }

  fun stationaryReflowAtFractionalScale() {
    for (width in intArrayOf(917, 990, 1_000, 1_051, 1_080, 1_100, 1_180, 1_200, 1_230, 1_270, 1_300, 1_317, 1_332, 1_366)) {
      open(pages = 2)
      size(width)
      sheet.scrollToPage(1)
      send(ACTION_DOWN, pen)
      send(ACTION_MOVE, pen.copy(x = 390f))
      val first = sheet.pages[0]
      sheet.bind(listOf(first.copy(height = first.height + 120f), sheet.page), 1, sheet.tools, false, true)
      size(width)
      send(ACTION_UP, pen.copy(x = 440f))
      assertEquals("width=$width", 1, sheet.page.strokes.size)
      assertEquals(3, sheet.page.strokes.single().points.size)
    }
  }

  fun cancelledChildDoesNotLeaveAnArmedButton() {
    for (bar in listOf(false, true)) {
      open(pages = 2)
      dot()
      val at = if (bar) {
        sheet.scroll.shown()
        val handle = checkNotNull(sheet.scroll.thumb())
        finger.copy(x = handle.centerX(), y = handle.centerY())
      } else {
        val page = sheet.page.copy(text = PageText("Scrivo qui"))
        sheet.bind(page, sheet.tools.copy(selected = EditorTool.TEXT), false, false)
        size()
        finger.copy(x = 84f, y = 84f)
      }
      send(ACTION_DOWN, at)
      assertEquals(bar, sheet.scroll.dragging)
      arm()
      send(ACTION_CANCEL, at)
      assertFalse(sheet.scroll.dragging)
      dot()
      assertEquals("scroll bar=$bar", 2, sheet.page.strokes.size)
      send(ACTION_HOVER_MOVE, pen)
      assertEquals(0, wheels)
    }
  }

  fun interruptingTheEraserWithTheEyedropperLeavesTheOriginal() {
    for (inContact in listOf(true, false)) {
      open()
      dot()
      val before = sheet.page
      arm()
      if (inContact) send(ACTION_DOWN, pen, pressed = true)
      sheet.eyedropperActive = true
      sheet.eyedropperActive = false
      if (inContact) send(ACTION_UP, pen)
      assertSame(before, sheet.page)
      dot()
      assertEquals(2, sheet.page.strokes.size)
    }
  }

  fun turningOffFingerDrawingCancelsOnlyTheFingerEraser() {
    for (usePen in listOf(false, true)) {
      open(useFinger = true)
      dot()
      val tool = sheet.tools.copy(selected = EditorTool.ERASER)
      sheet.bind(sheet.page, tool, false, false)
      val point = if (usePen) pen else finger.copy(x = pen.x, y = pen.y)
      send(ACTION_DOWN, point)
      sheet.bind(sheet.page, tool.copy(drawWithFinger = false), false, false)
      send(ACTION_UP, point)
      assertEquals(if (usePen) 0 else 1, sheet.page.strokes.size)
    }
  }

  fun movementBetweenPointerTransitionsIsNotATap() {
    val first = finger.copy(x = 320f)
    val second = finger.copy(id = 9)
    val moved = first.copy(x = 520f)
    var undos = 0
    sheet.onUndoGesture = { undos++ }
    for (shift in 0..2) {
      open()
      send(ACTION_DOWN, first)
      send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), if (shift == 1) moved else first, second)
      send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), if (shift == 2) moved else first, second)
      send(ACTION_UP, first)
      assertEquals(1, undos)
    }
  }

  fun draggingTheRulerIgnoresASeparatePalm() {
    open()
    sheet.rulerVisible = true
    try {
      val ruler = requireNotNull(sheet.ruler).copy(cx = 540.0, cy = 390.0)
      val first = finger.copy(x = 540f, y = 390f)
      val moved = first.copy(x = 620f, y = 450f)
      val other = palm.copy(id = 9)
      val start = sheet.transform
      for (swapped in listOf(false, true)) {
        // Independent drags, never a pair of taps on the central angle badge.
        now += 1_000
        sheet.ruler = ruler
        send(ACTION_DOWN, first)
        if (swapped) send(ACTION_POINTER_DOWN, other, first)
        else send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), first, other)
        send(ACTION_MOVE, moved, other.copy(x = 910f))
        send(ACTION_POINTER_UP, other, moved)
        send(ACTION_UP, moved)
        val current = requireNotNull(sheet.ruler)
        assertEquals(620.0, current.cx, 1.0)
        assertEquals(450.0, current.cy, 1.0)
        assertEquals(ruler.displayDegrees, current.displayDegrees)
        assertEquals(start, sheet.transform)
        // If the ruler's own finger turns out to be a palm it must stop moving.
        send(ACTION_DOWN, moved)
        send(ACTION_MOVE, moved.copy(x = 750f, size = palm.size))
        send(ACTION_UP, moved.copy(x = 750f))
        assertEquals(current, sheet.ruler)
      }
    } finally { sheet.rulerVisible = false }
  }

  fun navigationSeparatesTapsAndReleasesBothRulerHandles() {
    open(pages = 2)
    dot(finger)
    sheet.scrollToPage(1)
    dot(finger)
    assertEquals(1.0, sheet.transform!!.zoom, .0001)
    sheet.zoomStep(1.1)
    dot(finger)
    assertEquals(1.1, sheet.transform!!.zoom, .0001)

    sheet.rulerVisible = true
    try {
      val first = finger.copy(x = 400f, y = 390f)
      val second = finger.copy(x = 700f, y = 390f, id = 9)
      send(ACTION_DOWN, first)
      send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), first, second)
      val ruler = requireNotNull(sheet.ruler)
      sheet.scrollToPage(0)
      send(ACTION_MOVE, first.copy(y = 490f), second.copy(y = 490f))
      send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), first, second)
      send(ACTION_UP, first)
      assertEquals(ruler, sheet.ruler)
    } finally { sheet.rulerVisible = false }
  }

  /** Lotto BR · Another app, the notifications, a turn of the tablet: the stroke stays as far as it got. */
  fun theSheetGoesAwayUnderThePen() {
    for (hidden in listOf(false, true)) {
      fun leave() {
        for (back in listOf(false, true)) if (hidden) sheet.onVisibilityAggregated(back) else sheet.onWindowFocusChanged(back)
      }
      open()
      send(ACTION_DOWN, pen)
      send(ACTION_MOVE, pen.copy(x = 420f))
      send(ACTION_MOVE, pen.copy(x = 520f, y = 380f))
      leave()
      val stroke = sheet.page.strokes.single()
      assertEquals(3, stroke.points.size)
      assertEquals(1, changes)
      // What is left of that contact is nobody's.
      send(ACTION_MOVE, pen.copy(x = 620f))
      send(ACTION_UP, pen.copy(x = 620f))
      assertSame(stroke, sheet.page.strokes.single())
      freshDot(2)

      // An accent, and a line which came back to where it began in a single delivery.
      open()
      send(ACTION_DOWN, pen)
      send(ACTION_MOVE, pen.copy(x = pen.x + 6f * density))
      leave()
      send(ACTION_UP, pen)
      assertEquals(1, sheet.page.strokes.size)
      open()
      send(ACTION_DOWN, pen)
      sweep(pen.copy(x = 420f), pen.copy(x = 440f, y = 360f), pen.copy(x = 321f))
      leave()
      send(ACTION_UP, pen)
      assertEquals(4, sheet.page.strokes.single().points.size)

      // A pen which was only resting has not written.
      open()
      send(ACTION_DOWN, pen)
      sweep(pen, pen.copy(x = pen.x + density))
      leave()
      send(ACTION_UP, pen)
      assertEquals(0, changes)

      // A finger in view may be the one which pulls down the notifications.
      open(useFinger = true)
      send(ACTION_DOWN, finger)
      send(ACTION_MOVE, finger.copy(x = 560f))
      leave()
      send(ACTION_UP, finger.copy(x = 560f))
      assertEquals(if (hidden) 1 else 0, sheet.page.strokes.size)

      // The eraser gives up, and what it was crossing is whole.
      open()
      dot()
      val written = sheet.page
      sheet.bind(sheet.pages, 0, sheet.tools.copy(selected = EditorTool.ERASER), false, false)
      send(ACTION_DOWN, pen.copy(x = 200f))
      send(ACTION_MOVE, pen.copy(x = 420f))
      assertTrue(sheet.displayedStrokes().isEmpty())
      leave()
      send(ACTION_UP, pen.copy(x = 420f))
      assertSame(written, sheet.page)
    }
  }

  /** Lotto BR · Two fingers hold the ruler, and the pen draws along it. */
  fun theHandHoldsTheRulerWhileThePenDraws() {
    open()
    sheet.rulerVisible = true
    try {
      val first = finger.copy(x = 400f, y = 390f)
      val second = finger.copy(x = 700f, y = 390f, id = 9)
      val third = 2 shl ACTION_POINTER_INDEX_SHIFT
      send(ACTION_DOWN, first)
      send(ACTION_POINTER_DOWN or (1 shl ACTION_POINTER_INDEX_SHIFT), first, second)
      val held = requireNotNull(sheet.ruler)
      val tip = pen.copy(x = 300f, y = 200f)
      send(ACTION_POINTER_DOWN or third, first, second, tip)
      send(ACTION_MOVE, first, second, tip.copy(x = 450f))
      send(ACTION_MOVE, first, second, tip.copy(x = 600f))
      send(ACTION_POINTER_UP or third, first, second, tip.copy(x = 600f))
      assertEquals(1, sheet.page.strokes.size)
      assertTrue(sheet.page.strokes.single().points.size >= 3)
      assertEquals(held, sheet.ruler)
      // The line is done and the hand is still there: it moves the ruler, not the page.
      val view = sheet.transform
      send(ACTION_MOVE, first.copy(y = 400f), second.copy(x = 730f, y = 400f))
      send(ACTION_MOVE, first.copy(y = 430f), second.copy(x = 760f, y = 430f))
      assertEquals(view, sheet.transform)
      val moved = requireNotNull(sheet.ruler)
      assertTrue("$moved", moved.cy > held.cy + 30)
      // A finger goes away while the pen draws again: the other one still holds it.
      send(ACTION_POINTER_DOWN or third, first, second, tip)
      send(ACTION_MOVE, first, second, tip.copy(x = 500f))
      send(ACTION_POINTER_UP, first, second, tip.copy(x = 500f))
      send(ACTION_POINTER_UP or (1 shl ACTION_POINTER_INDEX_SHIFT), second, tip.copy(x = 500f))
      assertEquals(2, sheet.page.strokes.size)
      send(ACTION_MOVE, second.copy(y = 450f))
      assertEquals(moved.cy + 60, requireNotNull(sheet.ruler).cy, 1.0)
      send(ACTION_UP, second.copy(y = 450f))
      assertEquals(view, sheet.transform)
      // Both go away under the pen: nothing is left to hold, and the next touch is a touch like any other.
      send(ACTION_DOWN, pen.copy(y = 120f))
      send(ACTION_UP, pen.copy(y = 120f))
      assertEquals(3, sheet.page.strokes.size)
    } finally { sheet.rulerVisible = false }
  }

  /** Lotto BR · Whatever happens to the pen or lands beside it, the page does not move under the fingers on the ruler. */
  fun theHandKeepsTheRulerThroughThePen() {
    val first = finger.copy(x = 400f, y = 390f)
    val second = finger.copy(x = 700f, y = 390f, id = 9)
    val side = palm.copy(x = 900f, y = 700f, id = 7)
    val next = 1 shl ACTION_POINTER_INDEX_SHIFT
    val third = 2 shl ACTION_POINTER_INDEX_SHIFT
    val fourth = 3 shl ACTION_POINTER_INDEX_SHIFT
    fun round(what: String, pen: () -> Unit) {
      open()
      sheet.rulerVisible = true
      sheet.ruler = SheetRuler.centeredIn(1080.0, 780.0, density.toDouble())
      try {
        send(ACTION_DOWN, first)
        send(ACTION_POINTER_DOWN or next, first, second)
        pen()
        val view = sheet.transform
        val held = requireNotNull(sheet.ruler)
        send(ACTION_MOVE, first, second.copy(x = 705f))
        send(ACTION_MOVE, first.copy(y = 430f), second.copy(x = 730f, y = 430f))
        assertEquals(what, view, sheet.transform)
        assertTrue(what, requireNotNull(sheet.ruler).cy > held.cy + 30)
        send(ACTION_POINTER_UP or next, first, second)
        send(ACTION_UP, first)
      } finally { sheet.rulerVisible = false }
    }
    round("the tip took the ruler and not its edge") {
      val tip = pen.copy(x = 540f, y = 385f)
      send(ACTION_POINTER_DOWN or third, first, second, tip)
      send(ACTION_POINTER_UP or third, first, second, tip)
      assertTrue(sheet.page.strokes.isEmpty())
    }
    round("Android took the tip back") {
      val tip = pen.copy(x = 300f, y = 200f)
      send(ACTION_POINTER_DOWN or third, first, second, tip)
      send(ACTION_MOVE, first, second, tip.copy(x = 420f))
      send(ACTION_POINTER_UP or third, first, second, tip.copy(x = 420f), withdrawn = true)
      assertTrue(sheet.page.strokes.isEmpty())
    }
    round("the side of the hand rests") {
      val tip = pen.copy(x = 300f, y = 200f)
      send(ACTION_POINTER_DOWN or third, first, second, tip)
      send(ACTION_POINTER_DOWN or fourth, first, second, tip, side)
      send(ACTION_MOVE, first, second, tip.copy(x = 420f), side)
      send(ACTION_POINTER_UP or third, first, second, tip.copy(x = 420f), side)
      assertEquals(1, sheet.page.strokes.size)
      send(ACTION_MOVE, first, second, side)
      send(ACTION_POINTER_UP or third, first, second, side)
    }
    // The hand changes its hold while the pen draws: whoever held the ruler is gone, and the page stays where it is.
    open()
    sheet.rulerVisible = true
    try {
      sheet.ruler = SheetRuler.centeredIn(1080.0, 780.0, density.toDouble())
      val alone = first.copy(x = 540f)
      val left = finger.copy(x = 400f, y = 390f, id = 5)
      val tip = pen.copy(x = 300f, y = 200f)
      val view = sheet.transform
      send(ACTION_DOWN, alone)
      send(ACTION_POINTER_DOWN or next, alone, tip)
      send(ACTION_MOVE, alone, tip.copy(x = 420f))
      send(ACTION_POINTER_DOWN or third, alone, tip.copy(x = 420f), left)
      send(ACTION_POINTER_DOWN or fourth, alone, tip.copy(x = 420f), left, second)
      send(ACTION_POINTER_UP, alone, tip.copy(x = 420f), left, second)
      send(ACTION_POINTER_UP, tip.copy(x = 420f), left, second)
      assertEquals(1, sheet.page.strokes.size)
      send(ACTION_MOVE, left, second)
      send(ACTION_MOVE, left, second.copy(x = 730f))
      assertEquals(view, sheet.transform)
      send(ACTION_POINTER_UP or next, left, second.copy(x = 730f))
      send(ACTION_UP, left)
      // A new gesture away from the ruler zooms as always.
      val low = finger.copy(x = 400f, y = 600f, id = 5)
      val wide = finger.copy(x = 700f, y = 600f, id = 9)
      send(ACTION_DOWN, low)
      send(ACTION_POINTER_DOWN or next, low, wide)
      send(ACTION_MOVE, low, wide.copy(x = 760f))
      send(ACTION_MOVE, low, wide.copy(x = 860f))
      assertNotEquals(view, sheet.transform)
      send(ACTION_POINTER_UP or next, low, wide.copy(x = 860f))
      send(ACTION_UP, low)
    } finally { sheet.rulerVisible = false }
    // Letting the ruler go is not a second touch on its middle, after the one of the pen.
    open()
    sheet.rulerVisible = true
    try {
      sheet.ruler = SheetRuler.centeredIn(1080.0, 780.0, density.toDouble())
      val middle = first.copy(x = 515f)
      val tip = pen.copy(x = 560f, y = 385f)
      send(ACTION_DOWN, middle)
      send(ACTION_POINTER_DOWN or next, middle, second)
      send(ACTION_POINTER_DOWN or third, middle, second, tip)
      send(ACTION_POINTER_UP or third, middle, second, tip)
      send(ACTION_POINTER_UP or next, middle, second)
      send(ACTION_UP, middle)
      assertEquals(0, requireNotNull(sheet.ruler).displayDegrees)
      now += 1_000
      repeat(2) { send(ACTION_DOWN, first.copy(x = 540f)); send(ACTION_UP, first.copy(x = 540f)) }
      assertEquals("two real touches still turn it", 45, requireNotNull(sheet.ruler).displayDegrees)
    } finally { sheet.rulerVisible = false }
    // A finger which left and another one far from the ruler, which Android gives the same number.
    open()
    sheet.rulerVisible = true
    sheet.ruler = SheetRuler.centeredIn(1080.0, 780.0, density.toDouble())
    try {
      val tip = pen.copy(x = 300f, y = 200f)
      send(ACTION_DOWN, first)
      send(ACTION_POINTER_DOWN or next, first, second)
      send(ACTION_POINTER_DOWN or third, first, second, tip)
      send(ACTION_POINTER_UP or next, first, second, tip)
      send(ACTION_POINTER_DOWN or third, first, tip, second.copy(x = 200f, y = 700f))
      send(ACTION_POINTER_UP or next, first, tip, second.copy(x = 200f, y = 700f))
      val held = requireNotNull(sheet.ruler)
      send(ACTION_MOVE, first, second.copy(x = 300f, y = 760f))
      assertEquals(held, sheet.ruler)
      send(ACTION_MOVE, first.copy(y = 420f), second.copy(x = 300f, y = 760f))
      assertEquals(held.cy + 30, requireNotNull(sheet.ruler).cy, 1.0)
      assertEquals(held.degrees, requireNotNull(sheet.ruler).degrees, .001)
    } finally { sheet.rulerVisible = false }
  }

  /** Lotto BR · A «u» at the end of the sheet goes down and comes back up: there is room under it anyway. */
  fun aLetterWhichComesBackUpMakesRoom() {
    open()
    sheet.bind(NotePage(height = 900f), sheet.tools, false, false)
    size()
    send(ACTION_DOWN, pen.copy(y = 400f))
    send(ACTION_MOVE, pen.copy(x = 360f, y = 700f))
    send(ACTION_UP, pen.copy(x = 400f, y = 400f))
    assertEquals(1, sheet.page.strokes.size)
    assertTrue("${sheet.page.height}", sheet.page.height > 900f)
  }

  private fun size(width: Int = 1080) {
    sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, width, 780)
  }
}
