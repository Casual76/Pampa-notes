package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto CO · Out of the paper nothing is drawn: a stroke ends at the edge, and where the pen comes back another one begins. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PenAtTheEdgeTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup()
  private val edits = mutableListOf<NotePage>()
  private val tools = NotebookTools(selected = EditorTool.PEN, writingGuide = false, shapes = false)
  private var time = 1_000L
  private var kind = MotionEvent.TOOL_TYPE_STYLUS

  @After fun close() { activity.pause().stop().destroy() }

  private fun open(tools: NotebookTools = this.tools) {
    sheet.wet.surfaceFactory = { _, _ -> null }
    sheet.onChange = { edits.add(it) }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply { addView(sheet, android.widget.FrameLayout.LayoutParams(1080, 780)) })
    shadowOf(Looper.getMainLooper()).idle()
    sheet.bind(listOf(NotePage(id = "a", height = 700f), NotePage(id = "b", height = 700f)), 0, tools, dark = false, paginated = true)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  /** Where the pen goes, in the units of the first page, also where there is no page. */
  private fun draw(vararg way: Pair<Double, Double>, lift: Boolean = true, meanwhile: () -> Unit = {}) {
    val began = time
    fun send(action: Int, at: Pair<Double, Double>) {
      val screen = sheet.pageToScreen(SheetPoint(at.first, at.second))
      val finger = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = kind })
      val where = arrayOf(MotionEvent.PointerCoords().apply { x = screen.x.toFloat(); y = screen.y.toFloat(); pressure = .6f; size = 1f })
      val event = MotionEvent.obtain(began, time, action, 1, finger, where, 0, 0, 1f, 1f, 0, 0, if (kind == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN, 0)
      sheet.dispatchTouchEvent(event)
      event.recycle()
      time += 12
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(12))
    }
    send(MotionEvent.ACTION_DOWN, way.first())
    for (at in way.drop(1)) send(MotionEvent.ACTION_MOVE, at)
    meanwhile()
    if (lift) send(MotionEvent.ACTION_UP, way.last())
    time += 1_000
  }
  private val PenStroke.way get() = (0 until points.size).map { points.x(it) to points.y(it) }
  private fun near(expected: Pair<Double, Double>, actual: Pair<Float, Float>) {
    assertEquals("$actual", expected.first, actual.first.toDouble(), .6)
    assertEquals("$actual", expected.second, actual.second.toDouble(), .6)
  }

  @Test fun outOnTheRightAndBackLowerDownLeavesNoLineOnTheMargin() {
    open()
    val minutes = ArrayDeque(listOf(AudioAnchor("voce", 1_000L), AudioAnchor("voce", 2_000L), AudioAnchor("voce", 3_000L)))
    sheet.recordingTime = { minutes.first().also { if (minutes.size > 1) minutes.removeFirst() } }
    var kept = 0
    draw(900.0 to 100.0, 1_000.0 to 100.0, 1_160.0 to 180.0, 1_200.0 to 300.0, 1_160.0 to 400.0, 1_000.0 to 480.0, 900.0 to 480.0) { kept = sheet.page.strokes.size }
    assertEquals("the first one is in the note while the pen goes on", 1, kept)
    // One at a time, as any other stroke: so the journal has them at once, and a page full of ink is not read again.
    assertEquals(2, edits.size)
    assertTrue(edits.all { it.strokes is StrokeAppend })
    val (first, second) = sheet.page.strokes
    assertEquals(2, sheet.page.strokes.size)
    near(1_080.0 to 140.0, first.way.last())
    near(1_080.0 to 440.0, second.way.first())
    near(900.0 to 480.0, second.way.last())
    assertNotEquals(first.id, second.id)
    assertEquals(first.color to first.width, second.color to second.width)
    for (stroke in sheet.page.strokes) for (i in 0 until stroke.points.size) assertEquals(.6f, stroke.points.pressure(i)!!, .01f)
    assertEquals("each one counts from its own beginning", listOf(0, 0), listOf(first, second).map { it.points.timeMs(0) })
    assertEquals(listOf(AudioAnchor("voce", 1_000L, 2_000L), AudioAnchor("voce", 2_000L, 3_000L)), listOf(first.audio, second.audio))
  }

  /** It can still be a hand, or the first of two which come to zoom: nothing of it is in the note before it is lifted. */
  @Test fun aFingerWhichDrawsIsOneStroke() {
    open(tools.copy(drawWithFinger = true))
    kind = MotionEvent.TOOL_TYPE_FINGER
    var early = -1
    draw(900.0 to 100.0, 1_000.0 to 100.0, 1_160.0 to 180.0, 1_160.0 to 400.0, 1_000.0 to 480.0, 900.0 to 480.0) { early = edits.size }
    assertEquals(0, early)
    assertEquals(1, sheet.page.strokes.size)
  }

  /** The pen comes back, and goes out again, in the same breath: every piece is there, each in its own stroke. */
  @Test fun manyTimesInAndOut() {
    open()
    draw(900.0 to 50.0, 1_000.0 to 50.0, 1_200.0 to 100.0, 1_000.0 to 150.0, 1_200.0 to 200.0, 1_000.0 to 250.0, 1_200.0 to 300.0, 1_000.0 to 350.0)
    val strokes = sheet.page.strokes
    assertEquals(4, strokes.size)
    assertEquals(4, strokes.map { it.id }.toSet().size)
    for (stroke in strokes) for (i in 1 until stroke.points.size) {
      assertFalse("along the edge", stroke.points.x(i) > 1_079f && stroke.points.x(i - 1) > 1_079f)
      assertTrue(stroke.points.timeMs(i) >= stroke.points.timeMs(i - 1))
    }
  }

  @Test fun aNoteWhichTakesNothingIsNotAskedTwice() {
    open()
    var asked = 0
    sheet.commitPage = { _, _ -> asked++; null }
    draw(900.0 to 100.0, 1_000.0 to 100.0, 1_160.0 to 180.0, 1_160.0 to 400.0, 1_000.0 to 480.0, 1_160.0 to 520.0, 1_000.0 to 600.0)
    assertEquals(1, asked)
    assertTrue(sheet.page.strokes.isEmpty())
  }

  @Test fun aPenWhichEndsOutsideStopsAtTheEdge() {
    open()
    draw(500.0 to 600.0, 500.0 to 680.0, 560.0 to 720.0, 900.0 to 760.0)
    val way = sheet.page.strokes.single().way
    near(530.0 to 700.0, way.last())
    assertEquals("and does not run along it", 1, way.count { it.second > 699f })
    assertTrue("the page below has nothing", sheet.pages[1].strokes.isEmpty())
  }

  /** The tip is wider than that: it is the same stroke, along the edge. */
  @Test fun aHairOutsideIsNotOut() {
    open()
    draw(900.0 to 100.0, 1_078.0 to 200.0, 1_082.0 to 250.0, 1_078.0 to 300.0, 900.0 to 400.0)
    assertEquals(1, sheet.page.strokes.size)
    near(900.0 to 400.0, sheet.page.strokes.single().way.last())
  }

  @Test fun theHighlighterIsCutAndATapeIsNot() {
    val way = arrayOf(900.0 to 100.0, 1_000.0 to 100.0, 1_160.0 to 180.0, 1_160.0 to 400.0, 1_000.0 to 480.0, 900.0 to 480.0)
    open(tools.copy(selected = EditorTool.HIGHLIGHTER))
    draw(*way)
    assertEquals(listOf(Brush.HIGHLIGHTER, Brush.HIGHLIGHTER), sheet.page.strokes.map { it.brush })
    sheet.bind(listOf(NotePage(id = "a", height = 700f), NotePage(id = "b", height = 700f)), 0, tools.copy(selected = EditorTool.TAPE, tapeStraight = false), false, true)
    draw(*way)
    assertEquals(1, sheet.page.strokes.count { it.brush == Brush.TAPE })
  }

  /** The note goes away with the pen still down: what was drawn stays, all of it. */
  @Test fun whatWasDrawnBeforeTheEdgeIsKeptWithTheRest() {
    open()
    draw(900.0 to 100.0, 1_000.0 to 100.0, 1_160.0 to 180.0, 1_160.0 to 400.0, 1_000.0 to 480.0, 900.0 to 480.0, lift = false)
    sheet.keepStroke()
    assertEquals(2, sheet.page.strokes.size)
  }
}
