package dev.pampa.pampanotes.quaderno.editor

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto AT · The paper moves under a stroke which is still on the fast ink layer, or while a lesson is recorded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InterruptedInkTest {
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val sheet = NotebookSheet(context)
  private val tools = NotebookTools(pen = PenPreset(Brush.MONOLINE, Color.BLACK, 3f), writingGuide = false, shapes = true)
  private var time = 1000L
  private var down = 0L

  private fun rest(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
  private fun size(width: Int) {
    sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, width, 780)
  }
  private fun open() {
    sheet.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene) }
    val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    activity.setContentView(FrameLayout(activity).apply { addView(sheet, FrameLayout.LayoutParams(1080, 780)) })
    rest(0)
    sheet.bind(NotePage(), tools, dark = false, paginated = false)
    size(1080)
    sheet.wet.attach()
  }
  private fun send(action: Int, x: Float, y: Float = 200f) {
    time += 8
    if (action == MotionEvent.ACTION_DOWN) down = time
    val id = MotionEvent.PointerProperties().apply { id = 3; toolType = MotionEvent.TOOL_TYPE_STYLUS }
    val at = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .5f }
    val event = MotionEvent.obtain(down, time, action, 1, arrayOf(id), arrayOf(at), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }
  private fun half() {
    send(MotionEvent.ACTION_DOWN, 100f)
    for (i in 1..8) send(MotionEvent.ACTION_MOVE, 100f + i * 20)
    assertTrue("the stroke is on the fast layer", sheet.wet.drawing)
  }
  private fun rest() {
    for (i in 9..12) send(MotionEvent.ACTION_MOVE, 100f + i * 20)
    send(MotionEvent.ACTION_UP, 340f)
  }
  /** One stroke on the paper, an empty layer, and a pen which writes again at once. */
  private fun assertKept(points: Int) {
    assertEquals(points, sheet.page.strokes.single().points.size)
    assertFalse(sheet.wet.drawing)
    rest(3000)
    assertTrue("the layer is empty", sheet.wet.pending.isEmpty())
    for (line in 1..2) {
      send(MotionEvent.ACTION_DOWN, 100f, 300f + line * 50)
      for (i in 1..5) send(MotionEvent.ACTION_MOVE, 100f + i * 20, 300f + line * 50)
      send(MotionEvent.ACTION_UP, 200f, 300f + line * 50)
    }
    assertEquals(3, sheet.page.strokes.size)
    rest(3000)
    assertTrue("the layer is empty again", sheet.wet.pending.isEmpty())
  }

  @Test fun theFastLayerGivesTheStrokeBackAtEveryWidth() { open(); half(); size(900); size(800); size(1000); rest(); assertKept(9) }
  @Test fun aShapeHeldStillIsKeptAsTheShape() {
    open(); half(); rest(700)
    val points = sheet.liveStroke!!.points.size
    size(800); rest(); assertKept(points)
  }
  @Test fun theFastLayerGivesTheStrokeBackWhenTheNoteLeaves() { open(); half(); assertTrue(sheet.closeMark(leaving = true)); rest(); assertKept(9) }
  @Test fun aCancelAfterTheResizeKeepsWhatWasWritten() { open(); half(); size(800); send(MotionEvent.ACTION_CANCEL, 200f); assertKept(9) }

  @Test fun theAudioEndsWhereTheStrokeWasInterrupted() {
    open()
    var now = 1_000L
    sheet.recordingTime = { AudioAnchor("lesson", now) }
    half(); now = 1_400L
    size(800); now = 9_000L
    rest()
    assertEquals(AudioAnchor("lesson", 1_000L, 1_400L), sheet.page.strokes.single().audio)
    rest(3000)
    half(); now = 9_500L
    assertTrue(sheet.closeMark(leaving = true))
    assertEquals(AudioAnchor("lesson", 9_000L, 9_500L), sheet.page.strokes.last().audio)
  }
}
