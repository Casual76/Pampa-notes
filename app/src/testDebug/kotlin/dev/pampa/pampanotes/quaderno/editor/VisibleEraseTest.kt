package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VisibleEraseTest {
  @get:Rule val folder = TemporaryFolder()

  private fun row(id: String, y: Float, width: Float, brush: Brush = Brush.MONOLINE) =
    PenStroke(id = id, brush = brush, color = Color.BLACK, width = 4f, points = InkPoints.Builder().apply {
      add(100f, y, 0)
      add(width - 100f, y, 900)
    }.build())

  private inner class Book(
    partial: Boolean = false, secondaryOnly: Boolean = false, markerOnly: Boolean = false,
    val tools: NotebookTools = NotebookTools(selected = EditorTool.ERASER, wholeStroke = !partial,
      eraseHighlighterOnly = markerOnly, eraserRadius = 12f),
  ) {
    private val store = NotebookStore(folder.newFolder())
    private val first = if (secondaryOnly) emptyList() else listOf(row("line1", 690f, 1080f))
    private val second = listOf(row("line2", 50f, 720f))
    private val note = store.save(NotebookDocument(info = NoteInfo(id = "lesson"), paginated = true, pages = listOf(
      NotePage(id = "a", height = 760f, strokes = if (markerOnly) first + row("mark1", 690f, 1080f, Brush.HIGHLIGHTER) else first),
      NotePage(id = "b", width = 720f, height = 620f, strokes = if (markerOnly) second + row("mark2", 50f, 720f, Brush.HIGHLIGHTER) else second),
      NotePage(id = "c", strokes = listOf(row("hidden", 50f, 1080f))),
    )))
    val original = note.pages
    val session = NotebookSession(note) { next, files -> store.save(next, files) }
    val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>()).apply {
      noteId = session.noteId
      commitPage = { before, after -> session.editFrom(before, after) }
      commitErase = session::erasePages
      onActivePage = { session.showPage(it) }
      bind(original, 0, this@Book.tools, false, true)
      measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
      layout(0, 0, 1080, 780)
      restore(SheetPoint(540.0, 760.0), 1.0)
    }
    val pages get() = session.state.value.document.pages
    fun at(i: Int, y: Double, x: Double = .5) =
      sheet.pageToScreen(SheetPoint(original[i].width * x, y), sheet.strip.slot(i))
    val top = at(0, 630.0)
    val bottom = at(1, 100.0)
    private var start = SystemClock.uptimeMillis()
    private var time = start
    private fun sample(p: ScreenPoint) = MotionEvent.PointerCoords().apply {
      x = p.x.toFloat()
      y = p.y.toFloat()
      pressure = .5f
    }

    fun send(action: Int, p: ScreenPoint, then: ScreenPoint? = null) {
      time += 12
      if (action == MotionEvent.ACTION_DOWN) start = time
      val pen = MotionEvent.PointerProperties().apply {
        id = 0
        toolType = MotionEvent.TOOL_TYPE_STYLUS
      }
      val event = MotionEvent.obtain(start, time, action, 1, arrayOf(pen), arrayOf(sample(p)),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      if (then != null) {
        time += 12
        event.addBatch(time, arrayOf(sample(then)), 0)
      }
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
    }

    fun rendered(ink: Boolean) {
      val bitmap = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
      try {
        sheet.draw(Canvas(bitmap))
        for (point in listOf(at(0, 690.0), at(1, 50.0))) {
          val color = bitmap.getPixel(point.x.toInt(), point.y.toInt())
          assertEquals("at $point ink $ink color $color", ink, Color.red(color) < 100)
        }
      } finally { bitmap.recycle() }
    }

    fun saved() {
      assertTrue(runBlocking { session.flush() })
      assertEquals(session.state.value.document, store.load(session.noteId))
    }

    fun reversible() {
      val final = pages
      assertSame(original[2], final[2])
      assertEquals(final, sheet.pages)
      saved()
      assertTrue(sheet.stepHistory(session, redo = false))
      assertFalse(session.state.value.canUndo)
      assertEquals(original, pages)
      saved()
      assertTrue(sheet.stepHistory(session, redo = true))
      assertEquals(final, pages)
      assertFalse(session.state.value.canRedo)
      saved()
      assertTrue(session.finishIfSaved(session.state.value.document.revision))
    }
  }

  @Test fun liveInkDisappearsOnBothSheetsBeforeTheSingleHistoryEntry() {
    val book = Book()
    with(book) {
      assertEquals(0..1, sheet.visiblePageRange())
      rendered(true)
      send(MotionEvent.ACTION_DOWN, top)
      send(MotionEvent.ACTION_MOVE, bottom)
      assertEquals(original, pages)
      rendered(false)
      send(MotionEvent.ACTION_UP, bottom)
      assertTrue(pages[0].strokes.isEmpty())
      assertTrue(pages[1].strokes.isEmpty())
      rendered(false)
      reversible()
    }
  }

  @Test fun anUpWithoutAMoveWorksInBothDirectionsAndUsesOnePhysicalRadius() {
    for (reverse in listOf(false, true)) with(Book(partial = true)) {
      val begin = if (reverse) bottom else top
      val end = if (reverse) top else bottom
      send(MotionEvent.ACTION_DOWN, begin)
      send(MotionEvent.ACTION_UP, end)
      for (i in 0..1) {
        val lines = pages[i].strokes
        assertEquals(2, lines.size)
        val gap = (lines[1].points.x(0) - lines[0].points.x(1) - 4f) * sheet.pageScale(sheet.strip.slot(i))
        val source = sheet.strip.slot(if (reverse) 1 else 0)
        assertEquals(24.0 * sheet.pageScale(source), gap, .001)
      }
      reversible()
    }
  }

  @Test fun oneHistoricalSampleReachesTheOtherSheetAndKeepsTheFilter() {
    with(Book(markerOnly = true)) {
      send(MotionEvent.ACTION_DOWN, top)
      send(MotionEvent.ACTION_MOVE, bottom, top)
      send(MotionEvent.ACTION_UP, top)
      assertEquals(listOf("line1", "line2"), pages.take(2).flatMap { it.strokes.map { ink -> ink.id } })
      reversible()
    }
  }

  @Test fun aPassCanAffectOnlyTheSecondSheet() {
    with(Book(secondaryOnly = true)) {
      send(MotionEvent.ACTION_DOWN, top)
      send(MotionEvent.ACTION_UP, bottom)
      assertSame(original[0], pages[0])
      assertTrue(pages[1].strokes.isEmpty())
      reversible()
    }
  }

  @Test fun anExtrapolatedSampleCannotTouchTheThirdPageOutsideTheViewport() {
    with(Book()) {
      send(MotionEvent.ACTION_DOWN, top)
      send(MotionEvent.ACTION_UP, at(2, 200.0))
      assertTrue(pages.take(2).all { it.strokes.isEmpty() })
      reversible()
    }
  }

  @Test fun aHiddenLineWithinTheEraserRadiusCannotTriggerACut() {
    for (partial in listOf(false, true)) with(Book(partial = partial)) {
      val end = ScreenPoint(540.0, sheet.height - 1.0)
      val slot = sheet.strip.slot(1)
      val hidden = row("just-outside", sheet.screenToPage(end, slot).y.toFloat() + 5f, 720f)
      val other = pages[1]
      assertNotNull(session.editFrom(other, other.copy(strokes = other.strokes + hidden)))
      sheet.bind(pages, 0, tools, false, true)
      val y = at(1, hidden.points.y(0).toDouble()).y
      assertTrue(y - 2 * sheet.pageScale(slot) > sheet.height)
      assertTrue(y < end.y + tools.eraserRadius * sheet.pageScale())
      send(MotionEvent.ACTION_DOWN, top)
      send(MotionEvent.ACTION_UP, end)
      for (i in 0..1) assertNotEquals(original[i].strokes.first(), pages[i].strokes.firstOrNull())
      assertEquals(hidden, pages[1].strokes.single { it.id == hidden.id })
      saved()
    }
  }

  @Test fun updatingEitherPageDoesNotBringBackTheInkWhileThePenIsStill() {
    for (i in 0..1) with(Book()) {
      send(MotionEvent.ACTION_DOWN, top)
      send(MotionEvent.ACTION_MOVE, bottom)
      rendered(false)
      val before = pages[i]
      val extra = row("extra", if (i == 1) 175f else 500f, before.width)
      assertNotNull(session.editFrom(before, before.copy(strokes = before.strokes + extra)))
      sheet.bind(pages, 0, tools, false, true)
      rendered(false)
      send(MotionEvent.ACTION_UP, bottom)
      assertEquals(listOf(extra), pages[i].strokes)
      rendered(false)
      saved()
    }
  }

  @Test fun cancellingZoomingOrJumpingRollsBackBothPreviewsAndIgnoresTheOldUp() {
    for (stop in 0..2) with(Book()) {
      send(MotionEvent.ACTION_DOWN, top)
      send(MotionEvent.ACTION_MOVE, bottom)
      when (stop) {
        0 -> send(MotionEvent.ACTION_CANCEL, bottom)
        1 -> sheet.restore(SheetPoint(540.0, 760.0), 1.5)
        else -> sheet.scrollToPage(2)
      }
      send(MotionEvent.ACTION_UP, bottom)
      assertEquals(original, pages)
      assertFalse(session.state.value.canUndo)
      saved()
    }
  }
}
