package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.MotionEvent.*
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*

/** Deterministic contacts on the same sheet and history callbacks as the editor. */
internal class HandOnPaper(context: Context, private val directory: File, pages: Int = 1) {
  private val store = NotebookStore(directory)
  private val sheet = NotebookSheet(context)
  private val density = context.resources.displayMetrics.density
  private val session = NotebookSession(NotebookDocument(pages = List(pages) { NotePage() }, paginated = pages > 1)) { doc, files ->
    store.save(doc, files)
  }
  private val page get() = session.state.value.page
  private val view get() = requireNotNull(sheet.transform)
  private var now = SystemClock.uptimeMillis()
  private var down = now
  private var undos = 0
  private var redos = 0

  init {
    sheet.wet.surfaceFactory = { _, _ -> null }
    sheet.noteId = session.noteId
    sheet.commitPage = { before, after -> session.editFrom(before, after) }
    sheet.onActivePage = { sheet.selectPage(session, null, it) }
    sheet.commitErase = { session.erasePages(it) }
    sheet.onUndoGesture = { undos++; sheet.stepHistory(session, redo = false) }
    sheet.onRedoGesture = { redos++; sheet.stepHistory(session, redo = true) }
    use()
  }

  private fun use(tool: EditorTool = EditorTool.PEN, finger: Boolean = false) {
    val tools = NotebookTools(selected = tool, shapes = false, writingGuide = false,
      drawWithFinger = finger, wholeStroke = true)
    val document = session.state.value.document
    sheet.bind(document.pages, 0, tools, dark = false, paginated = document.paginated)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private data class Contact(
    val id: Int, val x: Float, val y: Float, val width: Float = 12f, val type: Int = TOOL_TYPE_FINGER,
  )

  private fun send(action: Int, vararg contacts: Contact, index: Int = 0, elapsed: Long = 8, flags: Int = 0,
    earlierWidth: Float? = null, earlierX: Float? = null,
  ) {
    now += elapsed
    if (action == ACTION_DOWN) down = now
    val code = action or (index shl ACTION_POINTER_INDEX_SHIFT)
    val source = if (contacts.any { it.type == TOOL_TYPE_STYLUS }) InputDevice.SOURCE_STYLUS
      else InputDevice.SOURCE_TOUCHSCREEN
    val props = Array(contacts.size) { i -> MotionEvent.PointerProperties().also {
      it.id = contacts[i].id
      it.toolType = contacts[i].type
    } }
    fun sample(past: Float?, priorX: Float? = null) = Array(contacts.size) { i ->
      val c = contacts[i]
      MotionEvent.PointerCoords().also {
        it.x = priorX ?: c.x
        it.y = c.y
        it.pressure = .6f
        it.touchMajor = (if (i == contacts.lastIndex) past ?: c.width else c.width) * density
        it.touchMinor = it.touchMajor * .7f
      }
    }
    val hasHistory = earlierWidth != null || earlierX != null
    val event = MotionEvent.obtain(down, if (hasHistory) now - 1 else now, code, contacts.size,
      props, sample(earlierWidth, earlierX), 0, 0, 1f, 1f, 0, 0, source, flags)
    try {
      if (hasHistory) event.addBatch(now, sample(null), 0)
      sheet.dispatchTouchEvent(event)
    } finally { event.recycle() }
  }

  private fun line(y: Float) {
    val pen = Contact(4, 200f, y, 120f, TOOL_TYPE_STYLUS)
    send(ACTION_DOWN, pen)
    send(ACTION_MOVE, pen.copy(x = 320f))
    send(ACTION_UP, pen.copy(x = 420f))
  }

  private suspend fun saved() {
    assertTrue(session.flush())
    val note = withContext(Dispatchers.IO) { NotebookStore(directory).load(session.noteId) }
    assertEquals(session.state.value.document, note)
    assertEquals(note.pages[sheet.activeIndex].strokes, sheet.page.strokes)
  }

  private fun tapTogether(count: Int, width: Float, canceled: Boolean = false, earlierWidth: Float? = null) {
    val one = Contact(3, 560f, 440f, width)
    val two = Contact(7, 710f, 520f, 28f)
    val three = Contact(1, 810f, 565f, 21f)
    send(ACTION_DOWN, one)
    send(ACTION_POINTER_DOWN, one, two, index = 1)
    if (count == 3) {
      send(ACTION_POINTER_DOWN, one, two, three, index = 2)
      send(ACTION_POINTER_UP, one, two, three, index = 2)
    }
    send(ACTION_MOVE, one, two, elapsed = 80, earlierWidth = earlierWidth)
    send(ACTION_POINTER_UP, one, two, index = 1, flags = if (canceled) FLAG_CANCELED else 0)
    send(ACTION_UP, one)
  }

  suspend fun keepWriting() {
    line(200f)
    line(300f)
    for (width in listOf(60f, 120f, 159f, 180f)) tapTogether(2, width)
    tapTogether(2, 12f, canceled = true)
    tapTogether(2, 12f, earlierWidth = 100f)
    line(400f)
    assertEquals(0, undos)
    assertEquals(3, page.strokes.size)
    assertFalse(session.state.value.canRedo)
    saved()
    tapTogether(2, 15f)
    assertEquals(1, undos)
    assertEquals(2, page.strokes.size)
    tapTogether(3, 120f)
    tapTogether(3, 12f, canceled = true)
    assertEquals(0, redos)
    tapTogether(3, 15f)
    assertEquals(1, redos)
    assertEquals(3, page.strokes.size)
    saved()
  }

  suspend fun immediateHistory(finger: Boolean) {
    use(finger = finger)
    line(200f)
    val first = page.strokes.single()
    line(340f)
    val written = page
    // First fingertip 8 ms after the pen. No simulated pause or save in between.
    tapTogether(2, 28f)
    assertEquals(listOf(first), page.strokes)
    tapTogether(3, 28f)
    assertEquals(written, page)
    assertEquals(1, undos)
    assertEquals(1, redos)
    saved()
  }

  fun ordinaryPinch() {
    val finger = Contact(3, 360f, 340f, 28f)
    val second = Contact(8, 650f, 370f, 32f)
    send(ACTION_DOWN, finger)
    send(ACTION_POINTER_DOWN, finger, second, index = 1)
    val moved = second.copy(x = 900f)
    send(ACTION_MOVE, finger, moved)
    assertTrue(view.zoom > 1.5)
    val zoom = view.zoom
    send(ACTION_POINTER_UP, finger, moved, index = 1)
    send(ACTION_UP, finger)
    assertEquals(zoom, view.zoom, .001)
    assertEquals(0, undos)
    assertEquals(0, redos)
  }

  suspend fun aHandCannotDrawOrErase() {
    line(300f)
    val before = page
    use(finger = true)
    val palm = Contact(3, 290f, 270f, 90f)
    send(ACTION_DOWN, palm)
    send(ACTION_UP, palm)
    assertEquals(before, page)
    use(EditorTool.ERASER, finger = true)
    send(ACTION_DOWN, palm.copy(width = 120f))
    send(ACTION_MOVE, palm.copy(y = 310f, width = 120f))
    send(ACTION_UP, palm.copy(y = 340f, width = 120f))
    assertEquals(before, page)
    saved()
  }

  suspend fun keepTheDrawingFinger(width: Float, canceled: Boolean, liftFingerFirst: Boolean) {
    use(finger = true)
    val start = Contact(5, 270f, 260f)
    val hand = Contact(2, 700f, 590f, width)
    val y = view.origin.y
    send(ACTION_DOWN, start)
    var finger = start
    repeat(8) {
      finger = finger.copy(x = finger.x + 6f)
      send(ACTION_MOVE, finger)
    }
    send(ACTION_POINTER_DOWN, finger, hand, index = 1)
    finger = finger.copy(x = finger.x + 6f, y = 273f)
    send(ACTION_MOVE, hand, finger)
    val flags = if (canceled) FLAG_CANCELED else 0
    if (liftFingerFirst) {
      send(ACTION_POINTER_UP, hand, finger, index = 1)
      send(ACTION_UP, hand, flags = flags)
    } else {
      send(ACTION_POINTER_UP, hand, finger, index = 0, flags = flags)
      repeat(8) {
        finger = finger.copy(x = finger.x + 6f, y = finger.y - 5f)
        send(ACTION_MOVE, finger)
      }
      send(ACTION_UP, finger)
    }
    assertEquals(1, page.strokes.size)
    val path = page.strokes.single().points
    assertEquals(start.x, path.x(0), .01f)
    assertEquals(finger.x, path.x(path.size - 1), .01f)
    assertEquals(finger.y, path.y(path.size - 1), .01f)
    assertTrue((0 until path.size).any { path.y(it) == 273f })
    assertEquals(y, view.origin.y, .01)
    assertEquals(0, undos)
    line(400f)
    assertEquals(2, page.strokes.size)
    saved()
  }

  fun withdrawPan(growing: Boolean, atEnd: Boolean = false) {
    if (atEnd) assertTrue(sheet.dispatchKeyEvent(KeyEvent(ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
    val y = view.origin.y
    val height = page.height
    val contact = Contact(0, 600f, 550f, 30f)
    send(ACTION_DOWN, contact)
    repeat(12) {
      send(ACTION_MOVE, contact.copy(y = 547f - 3f * it, width = if (growing) 40f + 10 * it else 30f))
    }
    send(if (growing) ACTION_UP else ACTION_CANCEL, contact.copy(y = 511f),
      flags = if (growing) 0 else FLAG_CANCELED)
    assertEquals(y, view.origin.y, .01)
    assertEquals(height, page.height)
    assertFalse(session.state.value.canUndo)
  }

  suspend fun keepAnIntentionalPanAtTheEnd() {
    line(200f)
    assertTrue(sheet.dispatchKeyEvent(KeyEvent(ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
    val y = view.origin.y
    val height = page.height
    val contact = Contact(7, 450f, 600f)
    send(ACTION_DOWN, contact)
    repeat(8) {
      send(ACTION_MOVE, contact.copy(y = 575f - 25f * it))
    }
    assertTrue("The paper must follow the finger", view.origin.y < y - 100f)
    send(ACTION_UP, contact.copy(y = 400f))
    assertTrue(page.height > height)
    assertEquals(1, page.strokes.size)
    saved()
  }

  suspend fun aPalmGrowsBeforeTheEraserTouchesDown() {
    line(300f)
    val y = view.origin.y
    val finger = Contact(3, 550f, 550f, 25f)
    val palm = finger.copy(y = 520f, width = 120f)
    val pen = Contact(4, 310f, 300f, type = TOOL_TYPE_ERASER)
    send(ACTION_DOWN, finger)
    send(ACTION_MOVE, finger.copy(y = 530f))
    send(ACTION_POINTER_DOWN, palm, pen, index = 1)
    send(ACTION_POINTER_UP, palm, pen, index = 1)
    send(ACTION_CANCEL, palm, flags = FLAG_CANCELED)
    assertTrue(page.strokes.isEmpty())
    assertEquals(y, view.origin.y, .01)
    saved()
  }

  suspend fun anEarlierSampleCanEstablishThatTheFingerIsWriting(batched: Boolean) {
    use(finger = true)
    val finger = Contact(5, 270f, 260f)
    val hand = Contact(2, 700f, 590f, 160f)
    val drawn = finger.copy(x = 320f)
    send(ACTION_DOWN, finger)
    if (batched) send(ACTION_MOVE, finger, earlierX = drawn.x)
    val at = if (batched) finger else drawn
    send(ACTION_POINTER_DOWN, at, hand, index = 1)
    send(ACTION_POINTER_UP, at, hand, index = 1)
    send(ACTION_UP, finger.copy(x = 380f))
    val points = page.strokes.single().points
    assertTrue((0 until points.size).any { points.x(it) == 320f })
    assertEquals(380f, points.x(points.size - 1), .01f)
    saved()
  }

  suspend fun pinchWithFingerEraser(width: Float, drift: Float) {
    for (row in 0..2) line(300f + 60 * row)
    val original = page
    use(EditorTool.ERASER, finger = true)
    val first = Contact(3, 350f, 300f)
    val next = Contact(7, 640f, 580f, width)
    val moved = first.copy(y = first.y + drift)
    send(ACTION_DOWN, first)
    send(ACTION_MOVE, moved)
    send(ACTION_POINTER_DOWN, moved, next, index = 1)
    var end = moved
    var thumb = next
    repeat(8) {
      end = end.copy(x = end.x - 5, y = end.y + 14)
      thumb = thumb.copy(x = thumb.x + 18, y = thumb.y + 14)
      send(ACTION_MOVE, end, thumb)
    }
    send(ACTION_POINTER_UP, end, thumb, index = 1)
    send(ACTION_UP, end)
    assertEquals(original, page)
    if (width <= 60f) assertTrue(view.zoom > 1.2)
    saved()
  }

  fun panThenRest(width: Float, withdrawFirst: Boolean, third: Boolean = false) {
    val initial = view
    val finger = Contact(1, 420f, 550f)
    val moved = finger.copy(y = 370f)
    val other = Contact(4, 800f, 340f, width)
    send(ACTION_DOWN, finger)
    send(ACTION_MOVE, moved)
    val afterPan = view
    assertTrue(afterPan.origin.y < initial.origin.y)
    send(ACTION_POINTER_DOWN, moved, other, index = 1)
    val shifted = other.copy(x = 900f)
    send(ACTION_MOVE, moved, shifted)
    if (third) {
      val extra = Contact(7, 350f, 200f)
      send(ACTION_POINTER_DOWN, moved, shifted, extra, index = 2)
      send(ACTION_POINTER_UP, moved, shifted, extra, index = 2)
    }
    send(ACTION_POINTER_UP, moved, shifted, index = if (withdrawFirst) 0 else 1, flags = FLAG_CANCELED)
    send(ACTION_UP, if (withdrawFirst) shifted else moved)
    val expected = if (withdrawFirst) initial else afterPan
    assertEquals(expected.zoom, view.zoom, .001)
    assertEquals(expected.origin.y, view.origin.y, .01)
  }

  suspend fun paperAfterZoom() {
    assertTrue(sheet.dispatchKeyEvent(KeyEvent(ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
    val original = page.height
    val finger = Contact(3, 410f, 690f)
    send(ACTION_DOWN, finger)
    repeat(10) { send(ACTION_MOVE, finger.copy(y = 646f - 44f * it)) }
    assertTrue(view.sheetHeight > page.height)
    sheet.zoomStep(1.1)
    send(ACTION_CANCEL, finger.copy(y = 250f))
    assertEquals(original, page.height)
    assertEquals(original.toDouble(), view.sheetHeight, .01)
    assertEquals(1.1, view.zoom, .001)
    val origin = floatArrayOf(0f, 0f)
    sheet.screenMatrix().mapPoints(origin)
    assertEquals(view.origin.y, sheet.editor.translationY.toDouble(), .01)
    assertEquals(view.origin.y, origin[1].toDouble(), .01)
    assertTrue(view.readingPoint.y <= original)
    line(690f)
    assertEquals(1, page.strokes.size)
    saved()
  }

  suspend fun withdrawTheSecondFingerAtTheEnd() {
    assertTrue(sheet.dispatchKeyEvent(KeyEvent(ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
    val original = page.height
    val finger = Contact(3, 410f, 690f)
    val other = Contact(7, 710f, 260f)
    send(ACTION_DOWN, finger)
    repeat(10) { send(ACTION_MOVE, finger.copy(y = 646f - 44f * it)) }
    val moved = finger.copy(y = 250f)
    assertTrue(view.sheetHeight > original)
    send(ACTION_POINTER_DOWN, moved, other, index = 1)
    send(ACTION_POINTER_UP, moved, other, index = 1, flags = FLAG_CANCELED)
    send(ACTION_UP, moved)
    assertEquals(page.height.toDouble(), view.sheetHeight, .01)
    line(690f)
    assertEquals(1, page.strokes.size)
    saved()
  }

  fun keepAValidPinchAfterTheThirdContactIsWithdrawn() {
    val finger = Contact(3, 410f, 360f)
    val other = Contact(7, 710f, 360f)
    val apart = other.copy(x = 890f)
    val extra = Contact(9, 550f, 550f)
    send(ACTION_DOWN, finger)
    send(ACTION_POINTER_DOWN, finger, other, index = 1)
    send(ACTION_MOVE, finger, apart)
    val before = view
    assertEquals(1.6, before.zoom, .001)
    send(ACTION_POINTER_DOWN, finger, apart, extra, index = 2)
    send(ACTION_POINTER_UP, extra, apart, finger, index = 0, flags = FLAG_CANCELED)
    send(ACTION_POINTER_UP, finger, apart, index = 1)
    send(ACTION_UP, finger)
    assertEquals(before.zoom, view.zoom, .001)
    assertEquals(before.origin, view.origin)
    assertTrue(page.strokes.isEmpty())
  }

  fun keepRedoDuringAPinch(fixed: Boolean) {
    use(finger = true)
    line(500f)
    sheet.stepHistory(session, redo = false)
    assertTrue(session.state.value.canRedo)
    val finger = Contact(3, 410f, 360f)
    val other = Contact(7, 710f, 360f)
    send(ACTION_DOWN, finger)
    repeat(4) { send(ACTION_MOVE, finger.copy(x = 404f - 6f * it)) }
    send(ACTION_POINTER_DOWN, finger.copy(x = 386f), other, index = 1)
    var end = finger
    var second = other
    repeat(10) {
      end = finger.copy(x = 372f - 14f * it)
      if (!fixed) second = second.copy(x = second.x + 12f)
      send(ACTION_MOVE, end, second)
    }
    send(ACTION_POINTER_UP, end, second, index = 1)
    send(ACTION_UP, end)
    assertTrue(view.zoom > 1.3)
    assertTrue(page.strokes.isEmpty())
    assertTrue(session.state.value.canRedo)
  }

  suspend fun keepInkWithBothHandsResting(hands: Int, length: Float) {
    use(finger = true)
    val finger = Contact(3, 410f, 360f)
    val other = Contact(7, 710f, 360f, 125f)
    val extra = Contact(9, 550f, 550f, 140f)
    send(ACTION_DOWN, finger)
    repeat(4) { send(ACTION_MOVE, finger.copy(x = finger.x + length * (it + 1) / 4)) }
    val start = finger.copy(x = finger.x + length)
    send(ACTION_POINTER_DOWN, start, other, index = 1)
    if (hands == 2) {
      send(ACTION_POINTER_DOWN, start, other, extra, index = 2)
      send(ACTION_POINTER_UP, start, other, extra, index = 2)
    }
    send(ACTION_POINTER_UP, start, other, index = 1)
    repeat(12) { send(ACTION_MOVE, start.copy(x = start.x + 6f * (it + 1))) }
    send(ACTION_UP, start.copy(x = start.x + 72f))
    assertEquals(17, page.strokes.single().points.size)
    saved()
  }

  suspend fun contactDuringTheFirstFewPoints(wide: Boolean, canceled: Boolean, continues: Boolean) {
    use(finger = true)
    line(200f)
    val first = page.strokes.single()
    line(280f)
    val original = page.strokes
    val finger = Contact(3, 410f, 360f)
    val other = Contact(7, 710f, 510f, if (wide) 125f else 20f)
    send(ACTION_DOWN, finger)
    repeat(4) { send(ACTION_MOVE, finger.copy(x = finger.x + 1.5f * (it + 1))) }
    val start = finger.copy(x = finger.x + 6f)
    send(ACTION_POINTER_DOWN, start, other, index = 1)
    send(ACTION_POINTER_UP, start, other, index = 1, flags = if (canceled) FLAG_CANCELED else 0)
    if (continues) {
      repeat(8) { send(ACTION_MOVE, start.copy(x = start.x + 6f * (it + 1))) }
      send(ACTION_UP, start.copy(x = start.x + 48f))
      assertEquals(3, page.strokes.size)
      val points = page.strokes.last().points
      assertEquals(13, points.size)
      assertEquals(finger.x, points.x(0), .01f)
      assertEquals(464f, points.x(12), .01f)
    } else {
      send(ACTION_UP, start)
      if (!wide && !canceled) {
        assertEquals(1, undos)
        assertEquals(listOf(first), page.strokes)
        tapTogether(3, width = 24f)
        assertEquals(1, redos)
      }
      assertEquals(original, page.strokes)
    }
    saved()
  }

  suspend fun resumeWhenTheSecondFingerIsWithdrawn(writerFirst: Boolean, neighbour: Boolean) {
    use(finger = true)
    if (neighbour) {
      sheet.display(view.panBy(0.0, 510.0 - sheet.strip.slots[1].top), fromScroll = true)
      assertEquals(0, sheet.activeIndex)
    }
    val start = Contact(3, 410f, if (neighbour) 565f else 360f)
    val second = Contact(7, 710f, start.y, 20f)
    send(ACTION_DOWN, start)
    var finger = start
    repeat(8) { finger = finger.copy(x = finger.x - 6); send(ACTION_MOVE, finger) }
    send(ACTION_POINTER_DOWN, finger, second, index = 1)
    repeat(12) {
      finger = finger.copy(x = finger.x - 6, y = start.y + ((it + 1) % 4) * 4f)
      send(ACTION_MOVE, finger, second)
    }
    if (writerFirst) {
      send(ACTION_POINTER_UP, finger, second, index = 0)
      send(ACTION_CANCEL, second, flags = FLAG_CANCELED)
    } else {
      send(ACTION_POINTER_UP, finger, second, index = 1, flags = FLAG_CANCELED)
      send(ACTION_UP, finger)
    }
    assertEquals(if (neighbour) 1 else 0, sheet.activeIndex)
    assertEquals(1.0, view.zoom, .001)
    val points = page.strokes.single().points
    assertEquals(21, points.size)
    assertEquals(if (neighbour) 55f else 360f, points.y(20), .01f)
    assertEquals(290f, points.x(20), .01f)
    if (neighbour) assertTrue(session.state.value.document.pages.first().strokes.isEmpty())
    saved()
  }

  suspend fun rulerWithPalm() {
    use(finger = true)
    sheet.rulerVisible = true
    sheet.ruler = requireNotNull(sheet.ruler).copy(cx = 540.0, cy = 390.0)
    val finger = Contact(3, 410f, 360f)
    val palm = Contact(7, 710f, 520f, 120f)
    send(ACTION_DOWN, finger)
    val moved = finger.copy(x = 320f)
    send(ACTION_MOVE, moved)
    send(ACTION_POINTER_DOWN, moved, palm, index = 1)
    send(ACTION_MOVE, moved.copy(x = 285f, y = 375f), palm)
    val end = moved.copy(x = 235f, y = 350f)
    send(ACTION_POINTER_UP, end, palm, index = 1)
    send(ACTION_UP, end)
    val points = page.strokes.single().points
    assertEquals(235f, points.x(points.size - 1), .01f)
    for (i in 0 until points.size) assertEquals(362f, points.y(i), .01f)
    saved()
  }

  suspend fun dragWithHorizontalDrift() {
    sheet.zoomStep(1.5)
    assertTrue(sheet.dispatchKeyEvent(KeyEvent(ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
    val original = page.height
    val y = view.origin.y
    val f = Contact(3, 410f, 690f)
    send(ACTION_DOWN, f)
    for (i in 1..40) send(ACTION_MOVE, f.copy(x = f.x + (i / 2) % 2, y = f.y - 6 * i))
    send(ACTION_UP, f.copy(y = 450f))
    assertEquals(y - 240, view.origin.y, .01)
    assertTrue(page.height > original)
    saved()
  }

  fun pinchAtBottom() {
    assertTrue(sheet.dispatchKeyEvent(KeyEvent(ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END)))
    var busy = false
    sheet.onInteractingChange = { busy = it }
    val finger = Contact(3, 410f, 690f)
    val end = finger.copy(y = 250f)
    send(ACTION_DOWN, finger)
    repeat(10) { send(ACTION_MOVE, finger.copy(y = 646f - 44f * it)) }
    assertTrue(view.sheetHeight > page.height)
    val second = Contact(7, 710f, end.y)
    val apart = second.copy(x = 890f)
    send(ACTION_POINTER_DOWN, end, second, index = 1)
    send(ACTION_MOVE, end, apart)
    send(ACTION_POINTER_UP, end, apart, index = 1)
    send(ACTION_UP, end)
    assertEquals(1.6, view.zoom, .01)
    assertEquals(page.height.toDouble(), view.sheetHeight, .01)
    assertFalse(busy)
  }

  fun withdrawPinch() {
    val first = Contact(1, 400f, 400f)
    val second = Contact(4, 640f, 450f)
    send(ACTION_DOWN, first)
    send(ACTION_MOVE, first.copy(y = 380f))
    val before = view
    val moved = first.copy(y = 380f)
    send(ACTION_POINTER_DOWN, moved, second, index = 1)
    send(ACTION_MOVE, moved, second.copy(x = 738f))
    assertTrue(view.zoom > before.zoom)
    send(ACTION_POINTER_UP, moved, second.copy(x = 738f), index = 1, flags = FLAG_CANCELED)
    send(ACTION_UP, moved)
    assertEquals(before.zoom, view.zoom, .001)
    assertEquals(before.origin.y, view.origin.y, .01)
    assertEquals(before.origin.x, view.origin.x, .01)
  }

  fun doubleTap() {
    fun twice(size: Float) {
      val f = Contact(1, 460f, 410f, size)
      repeat(2) {
        send(ACTION_DOWN, f, elapsed = 100L)
        send(ACTION_UP, f, elapsed = 40L)
      }
    }
    twice(80f)
    assertEquals(1.0, view.zoom, .001)
    twice(12f)
    assertEquals(1.75, view.zoom, .001)
  }
}
