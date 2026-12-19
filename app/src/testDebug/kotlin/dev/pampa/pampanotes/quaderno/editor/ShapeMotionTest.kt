package dev.pampa.pampanotes.quaderno.editor

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShapeMotionTest {
  private val activity = Robolectric.buildActivity(Activity::class.java).setup()
  private var drawsRequested = 0
  private val sheet = object : NotebookSheet(activity.get()) {
    override fun invalidate() {
      drawsRequested++
      super.invalidate()
    }
  }
  private val props = arrayOf(MotionEvent.PointerProperties().apply {
    id = 0
    toolType = MotionEvent.TOOL_TYPE_STYLUS
  })
  private var down = 0L
  private var original: PenStroke? = null
  private val live get() = checkNotNull(sheet.liveStroke).points

  init {
    sheet.wet.surfaceFactory = { _, scene -> FakeWetSurface(sheet.context, scene) }
    sheet.onShapeStraightened = { _, raw, _ -> original = raw }
    activity.get().setContentView(FrameLayout(activity.get()).apply {
      addView(sheet, FrameLayout.LayoutParams(1080, 780))
    })
    sheet.bind(NotePage(), NotebookTools(pen = PenPreset(Brush.MONOLINE, -0x1000000, 3f),
      shapes = true, writingGuide = false), false, false)
    waitFor(1)
    sheet.wet.attach()
  }

  @After fun close() { activity.close() }

  private fun waitFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  private fun sample(
    action: Int, x: Float, y: Float, pressure: Float = .4f, tilt: Float = 0f, angle: Float = 0f,
  ) {
    val now = SystemClock.uptimeMillis()
    if (action == MotionEvent.ACTION_DOWN) {
      down = now
      original = null
    }
    val point = MotionEvent.PointerCoords().also {
      it.x = x
      it.y = y
      it.pressure = pressure
      it.orientation = angle
      it.setAxisValue(MotionEvent.AXIS_TILT, tilt)
    }
    val event = MotionEvent.obtain(down, now, action, 1, props, arrayOf(point), 0, 0,
      1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun line() {
    sample(MotionEvent.ACTION_DOWN, 420f, 350f)
    sample(MotionEvent.ACTION_MOVE, 510f, 354f)
    sample(MotionEvent.ACTION_MOVE, 600f, 350f)
    assertTrue(sheet.wet.drawing)
  }

  private fun aligned(expected: Boolean) {
    assertEquals(expected, kotlin.math.abs(live.y(1) - live.y(0)) < .01f)
    assertEquals(live, checkNotNull(sheet.wet.currentWet).committed().points)
  }

  @Test fun crossingBothSidesOfThePauseAreaRestartsTheWait() {
    val radius = 1.4f * sheet.resources.displayMetrics.density
    line()
    waitFor(310)
    sample(MotionEvent.ACTION_MOVE, 600f - radius, 350f)
    waitFor(175)
    sample(MotionEvent.ACTION_MOVE, 600f + radius, 350f)
    waitFor(16)
    aligned(false)
    sample(MotionEvent.ACTION_UP, 600f + radius, 350f)
    assertNull(original)
    assertEquals(5, sheet.page.strokes.single().points.size)
  }

  @Test fun resumingIsMeasuredFromTheTipAtRecognition() {
    val density = sheet.resources.displayMetrics.density
    line()
    sample(MotionEvent.ACTION_MOVE, 600f + 1.4f * density, 350f)
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_MOVE, 600f + 1.6f * density, 350f)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 600f - 1.4f * density, 350f)
    assertNull(original)
    assertEquals(6, sheet.page.strokes.single().points.size)
  }

  @Test fun theSecondPauseDoesNotCountTheTremorAtTheFirst() {
    line()
    repeat(32) { sample(MotionEvent.ACTION_MOVE, 600f + if (it % 2 == 0) .55f else -.55f, 350f) }
    waitFor(510)
    aligned(true)
    sample(MotionEvent.ACTION_MOVE, 625f, 350f)
    aligned(false)
    waitFor(510)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 625f, 350f)
    assertEquals(36, checkNotNull(original).points.size)
  }

  @Test fun theOriginalKeepsPressureChangesOnAStationaryTip() {
    line()
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_MOVE, 600f, 350f, .95f)
    sample(MotionEvent.ACTION_UP, 600f, 350f, .1f)
    val raw = checkNotNull(original).points
    assertEquals(5, raw.size)
    assertEquals(.95f, raw.pressure(3))
    assertEquals(.1f, raw.pressure(4))
  }

  @Test fun changingPressureOrAngleCanPrecedeThePreviewAndFollowTheRestart() {
    line()
    waitFor(490)
    sample(MotionEvent.ACTION_MOVE, 600f, 350f, .98f)
    sample(MotionEvent.ACTION_MOVE, 600f, 350f, .98f, tilt = .25f)
    sample(MotionEvent.ACTION_MOVE, 600f, 350f, .98f, tilt = .25f, angle = .5f)
    waitFor(15)
    aligned(true)
    sample(MotionEvent.ACTION_MOVE, 625f, 350f, .8f)
    sample(MotionEvent.ACTION_MOVE, 625f, 350f, .2f)
    aligned(false)
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 625f, 350f, .1f)
    val raw = checkNotNull(original).points
    assertEquals(9, raw.size)
    assertEquals(.98f, raw.pressure(3))
    assertEquals(.25f, raw.tilt(4))
    assertEquals(.5f, raw.orientation(5))
    assertEquals(.2f, raw.pressure(7))
    assertTrue(raw.timeMs(3) in 490..499)
    assertTrue(raw.timeMs(7) >= 500)
  }

  @Test fun theBoundingBoxCornersAreNotPenPositions() {
    line()
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_MOVE, 600.6f, 350f)
    sample(MotionEvent.ACTION_MOVE, 600f, 349.6f)
    sample(MotionEvent.ACTION_MOVE, 599.4f, 350f)
    sample(MotionEvent.ACTION_MOVE, 600f, 350.4f)
    sample(MotionEvent.ACTION_MOVE, 600f, 350.51f)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 600f, 350.52f)
    assertEquals(9, checkNotNull(original).points.size)
  }

  @Test fun aSmallCircleAtTheTipCannotPreventAlignment() {
    line()
    repeat(80) { i ->
      val angle = i * Math.PI / 4
      sample(MotionEvent.ACTION_MOVE,
        600f + .48f * kotlin.math.cos(angle).toFloat(),
        350f + .48f * kotlin.math.sin(angle).toFloat())
    }
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 600f, 350f)
    assertEquals(84, checkNotNull(original).points.size)
  }

  @Test fun resumingBeyondTheEdgeRedrawsTheOriginalEvenWhenNoNewInkFits() {
    sheet.wet.enabled = false
    sheet.restore(SheetPoint(540.0, 400.0), .75)
    val edge = sheet.pageToScreen(SheetPoint(sheet.page.width.toDouble(), 400.0)).x.toFloat()
    sample(MotionEvent.ACTION_DOWN, edge - 180, 350f)
    sample(MotionEvent.ACTION_MOVE, edge - 90, 354f)
    sample(MotionEvent.ACTION_MOVE, edge, 350f)
    waitFor(505)
    assertFalse(sheet.wet.drawing)
    assertEquals(live.y(0), live.y(1), .001f)
    val before = drawsRequested
    sample(MotionEvent.ACTION_MOVE, edge + 4, 350f)
    assertTrue(live.y(1) > live.y(0))
    assertTrue("The straight line must leave the display", drawsRequested > before)
    sample(MotionEvent.ACTION_UP, edge + 8, 350f)
    assertNull(original)
  }

  @Test fun clippingToThePageCannotTurnMovementIntoAPause() {
    sheet.restore(SheetPoint(540.0, 400.0), .75)
    val edge = sheet.pageToScreen(SheetPoint(sheet.page.width.toDouble(), 400.0)).x.toFloat()
    assertTrue(edge + 52 < sheet.width)
    sample(MotionEvent.ACTION_DOWN, edge - 180, 350f)
    sample(MotionEvent.ACTION_MOVE, edge - 90, 354f)
    sample(MotionEvent.ACTION_MOVE, edge, 350f)
    waitFor(10)
    repeat(24) {
      waitFor(20)
      sample(MotionEvent.ACTION_MOVE, edge + it * 2 + 1, 350f)
    }
    waitFor(15)
    aligned(false)
    sample(MotionEvent.ACTION_UP, edge + 52, 350f)
    assertNull(original)
    assertEquals(sheet.page.width.toFloat(), sheet.page.strokes.single().points.x(2), .001f)
  }

  @Test fun aTinyReversalDoesNotRemoveTheLastStepOfAShortLine() {
    sample(MotionEvent.ACTION_DOWN, 440f, 310f)
    sample(MotionEvent.ACTION_MOVE, 447f, 310.55f)
    for (dx in listOf(13.4f, 13.25f, 14.55f, 14.35f)) sample(MotionEvent.ACTION_MOVE, 440f + dx, 310f)
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 454.35f, 310f)
    assertEquals(6, checkNotNull(original).points.size)
  }

  @Test fun changingPressureAtTheDeadlineDoesNotChangeTheAlignedThickness() {
    line()
    waitFor(498)
    sample(MotionEvent.ACTION_MOVE, 600f, 350f, .98f)
    waitFor(8)
    sample(MotionEvent.ACTION_MOVE, 600f, 350f, .21f)
    aligned(true)
    assertEquals(.4f, live.pressure(live.size - 1))
    sample(MotionEvent.ACTION_UP, 600f, 350f, .12f)
    val raw = checkNotNull(original).points
    assertEquals(6, raw.size)
    assertEquals(.98f, raw.pressure(3))
    assertEquals(.21f, raw.pressure(4))
  }

  @Test fun resumingBetweenTwoInteriorDiagonalPointsRestoresTheCurve() {
    line()
    waitFor(505)
    sample(MotionEvent.ACTION_MOVE, 600.65f, 350f)
    sample(MotionEvent.ACTION_MOVE, 600f, 350.65f)
    sample(MotionEvent.ACTION_MOVE, 600.64f, 350.64f)
    aligned(true)
    sample(MotionEvent.ACTION_MOVE, 599.36f, 349.36f)
    aligned(false)
    sample(MotionEvent.ACTION_UP, 599.36f, 349.36f)
    assertNull(original)
  }

  @Test fun threeShortOscillationsAreEnoughForATremblingTip() {
    sample(MotionEvent.ACTION_DOWN, 420f, 350f)
    sample(MotionEvent.ACTION_MOVE, 430f, 350.5f)
    sample(MotionEvent.ACTION_MOVE, 440f, 350f)
    for (dx in listOf(-.55f, .55f, -.55f)) sample(MotionEvent.ACTION_MOVE, 440f + dx, 350f)
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 440f, 350f)
    assertEquals(7, checkNotNull(original).points.size)
  }

  @Test fun anExtraStepAfterAnUnsuccessfulPauseCanCompleteTheFigure() {
    sample(MotionEvent.ACTION_DOWN, 440f, 310f)
    sample(MotionEvent.ACTION_MOVE, 447f, 310.55f)
    sample(MotionEvent.ACTION_MOVE, 453.4f, 310f)
    waitFor(505)
    aligned(false)
    sample(MotionEvent.ACTION_MOVE, 454.55f, 310f)
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_UP, 454.55f, 310f)
    assertEquals(4, checkNotNull(original).points.size)
  }

  @Test fun aSecondPauseBeyondThePageCannotRepeatAnEarlierPressureOnlyTail() {
    sheet.restore(SheetPoint(540.0, 400.0), .75)
    val edge = sheet.pageToScreen(SheetPoint(sheet.page.width.toDouble(), 400.0)).x.toFloat()
    sample(MotionEvent.ACTION_DOWN, edge - 180, 350f)
    sample(MotionEvent.ACTION_MOVE, edge - 90, 354f)
    sample(MotionEvent.ACTION_MOVE, edge, 350f)
    waitFor(505)
    aligned(true)
    sample(MotionEvent.ACTION_MOVE, edge, 350f, .98f)
    sample(MotionEvent.ACTION_MOVE, edge + 15, 350f, .98f)
    waitFor(505)
    aligned(false)
    sample(MotionEvent.ACTION_UP, edge + 15, 350f, .98f)
    assertNull(original)
    assertEquals(4, sheet.page.strokes.single().points.size)
  }

  @Test fun theFinalStepClosesTheShortFigureZoomedOut() = shortFigure(.75)
  @Test fun theFinalStepClosesTheShortFigureAtActualSize() = shortFigure(1.0)
  @Test fun theFinalStepClosesTheShortFigureAtTripleSize() = shortFigure(3.0)

  private fun shortFigure(zoom: Double) {
    sheet.restore(SheetPoint(540.0, 400.0), zoom)
    fun draw(action: Int, x: Double, y: Double) {
      val p = sheet.pageToScreen(SheetPoint(500.0 + x, 360.0 + y))
      sample(action, p.x.toFloat(), p.y.toFloat())
    }
    draw(MotionEvent.ACTION_DOWN, 0.0, 0.0)
    draw(MotionEvent.ACTION_MOVE, 7.0, .55)
    draw(MotionEvent.ACTION_MOVE, 13.4, 0.0)
    draw(MotionEvent.ACTION_MOVE, 14.55, 0.0)
    waitFor(520)
    aligned(true)
    draw(MotionEvent.ACTION_UP, 14.55, 0.0)
    assertEquals(4, checkNotNull(original).points.size)
  }
}
