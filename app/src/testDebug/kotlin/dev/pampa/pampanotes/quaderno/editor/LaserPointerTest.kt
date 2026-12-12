package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.ink.LaserStyle
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
class LaserPointerTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private val tools = NotebookTools(EditorTool.LASER, laserRainbow = false, laserColor = Color.RED)
  private val image = createBitmap(1080, 780)
  private val canvas = Canvas(image)
  private val tape = PenStroke(brush = Brush.TAPE, color = Color.BLUE, width = 64f,
    points = InkPoints.Builder().apply { add(76f, 85f, 0); add(290f, 85f, 88) }.build())
  private val original = NotePage(text = PageText("Colori primari"), strokes = listOf(tape))

  init {
    sheet.onChange = { fail("A pointer must not edit the document") }
    sheet.recordingTime = { fail("A pointer must not start a writing interval"); null }
    sheet.bind(original, tools, dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun pen(action: Int, x: Float, y: Float, time: Long) {
    val p = sheet.transform!!.toScreen(SheetPoint(x.toDouble(), y.toDouble()))
    val props = MotionEvent.PointerProperties().apply {
      id = 4
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = p.x.toFloat()
      this.y = p.y.toFloat()
      pressure = .62f
    }
    val event = MotionEvent.obtain(0L, time, action, 1, arrayOf(props), arrayOf(coords), 0,
      0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  // D42: the pointer stays for five seconds after the pen leaves the screen, then fades.
  @Test fun staysOverTapeForFiveSecondsAfterLiftAndThenDisappearsWithoutUndoOrAudio() {
    pen(MotionEvent.ACTION_DOWN, 110f, 85f, 100)
    pen(MotionEvent.ACTION_MOVE, 220f, 85f, 130)
    sheet.draw(canvas)
    assertEquals(Color.RED, image.getPixel(220, 85))
    pen(MotionEvent.ACTION_UP, 234f, 85f, 140)
    sheet.draw(canvas)
    assertEquals(Color.RED, image.getPixel(234, 85))
    ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    sheet.draw(canvas)
    assertEquals(Color.RED, image.getPixel(234, 85))
    // The default beam is hollow: its rails run either side of the path.
    assertTrue((78..92).any { image.getPixel(160, it) != Color.BLUE })
    ShadowSystemClock.advanceBy(Duration.ofMillis(2900))
    sheet.draw(canvas)
    assertEquals(Color.RED, image.getPixel(234, 85))
    ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
    sheet.draw(canvas)
    assertEquals(Color.BLUE, image.getPixel(234, 85))
    assertTrue((78..92).all { image.getPixel(160, it) == Color.BLUE })
    assertSame(original, sheet.page)
    assertTrue(sheet.study.revealed.isEmpty())
  }

  @Test fun everyStrokeStaysWhileThePresenterKeepsPointingAndAllFadeTogether() {
    sheet.bind(original, tools.copy(laserStyle = LaserStyle.SOLID), false, false)
    fun line(y: Float, start: Long) {
      pen(MotionEvent.ACTION_DOWN, 420f, y, start)
      pen(MotionEvent.ACTION_MOVE, 620f, y, start + 40)
      pen(MotionEvent.ACTION_UP, 640f, y, start + 50)
    }
    line(300f, 0)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
    line(400f, 4000)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
    // Eight seconds after the first stroke, four after the second: both are still there.
    sheet.draw(canvas)
    assertNotEquals(Color.WHITE, image.getPixel(520, 300))
    assertNotEquals(Color.WHITE, image.getPixel(520, 400))
    ShadowSystemClock.advanceBy(Duration.ofMillis(1150))
    sheet.draw(canvas)
    val fading = image.getPixel(520, 400)
    assertNotEquals(Color.WHITE, fading)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    sheet.draw(canvas)
    assertEquals(Color.WHITE, image.getPixel(520, 300))
    assertEquals(Color.WHITE, image.getPixel(520, 400))
    assertSame(original, sheet.page)
  }

  @Test fun withReducedMotionTheTrailLeavesAtOnceAfterFiveSeconds() {
    android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
      .invoke(null, 0f)
    try {
      pen(MotionEvent.ACTION_DOWN, 420f, 300f, 0)
      pen(MotionEvent.ACTION_MOVE, 620f, 300f, 40)
      pen(MotionEvent.ACTION_UP, 640f, 300f, 50)
      ShadowSystemClock.advanceBy(Duration.ofMillis(4900))
      sheet.draw(canvas)
      assertTrue((292..308).any { image.getPixel(520, it) != Color.WHITE })
      ShadowSystemClock.advanceBy(Duration.ofMillis(200))
      sheet.draw(canvas)
      assertTrue((292..308).all { image.getPixel(520, it) == Color.WHITE })
    } finally {
      android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        .invoke(null, 1f)
    }
  }

  @Test fun neverStallsAfterTheMaximumSavedStrokeAndClearsOnCancellation() {
    sheet.bind(original, tools.copy(laserStyle = LaserStyle.DOT), false, false)
    val pointer = LaserPointer(sheet)
    pointer.begin(tools.copy(laserStyle = LaserStyle.DOT))
    repeat(InkPoints.MAX_POINTS + 20) { i -> pointer.point(150f + (i % 80), 88f, i.toLong()) }
    pointer.point(801f, 303f, 900000L)
    val matrix = android.graphics.Matrix()
    pointer.draw(canvas, matrix)
    assertEquals(Color.RED, image.getPixel(801, 303))
    assertTrue(pointer.retained in 1..LaserPointer.CAPACITY)
    pointer.cancel()
    assertEquals(0, pointer.retained)
  }

  @Test fun aLongHoldKeepsItsTrailAndSwitchingToolsClearsThePoint() {
    sheet.bind(original, tools.copy(laserStyle = LaserStyle.SOLID), false, false)
    pen(MotionEvent.ACTION_DOWN, 104f, 319f, 50)
    pen(MotionEvent.ACTION_MOVE, 224f, 319f, 111)
    sheet.draw(canvas)
    assertFalse(image.getPixel(192, 319) == Color.WHITE)
    ShadowSystemClock.advanceBy(Duration.ofMillis(8100))
    sheet.draw(canvas)
    assertNotEquals(Color.WHITE, image.getPixel(192, 319))
    assertEquals(Color.RED, image.getPixel(224, 319))
    pen(MotionEvent.ACTION_UP, 224f, 319f, 921)
    sheet.bind(original, tools.copy(selected = EditorTool.PEN), false, false)
    sheet.draw(canvas)
    assertEquals(Color.WHITE, image.getPixel(224, 319))
    assertSame(original, sheet.page)
  }

  // M4: pulling down the notification shade must not wipe what the presenter showed (D42).
  @Test fun pointerSurvivesLosingFocusButNeverDrawsIntoTheNextPage() {
    pen(MotionEvent.ACTION_DOWN, 111f, 400f, 0)
    sheet.onWindowFocusChanged(false)
    sheet.draw(canvas)
    assertNotEquals(Color.WHITE, image.getPixel(111, 400))
    sheet.onWindowFocusChanged(true)
    pen(MotionEvent.ACTION_DOWN, 111f, 400f, 100)
    pen(MotionEvent.ACTION_UP, 111f, 400f, 110)
    sheet.bind(NotePage(), tools, false, false)
    sheet.draw(canvas)
    assertEquals(Color.WHITE, image.getPixel(111, 400))
  }

  @Test fun physicalEraserAndSideButtonCannotCutTheNoteDuringPointing() {
    val linked = original.copy(strokes = listOf(tape.copy(audio = AudioAnchor("part", 25))))
    sheet.bind(linked, tools, false, false)
    for (rear in listOf(false, true)) {
      fun send(action: Int) {
        val props = MotionEvent.PointerProperties().apply {
          id = 4
          toolType = if (rear) MotionEvent.TOOL_TYPE_ERASER else MotionEvent.TOOL_TYPE_STYLUS
        }
        val coords = MotionEvent.PointerCoords().apply { x = 170f; y = 85f }
        val event = MotionEvent.obtain(100L, 108L, action, 1, arrayOf(props), arrayOf(coords), 0,
          if (rear) 0 else MotionEvent.BUTTON_STYLUS_PRIMARY, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      }
      send(MotionEvent.ACTION_DOWN)
      send(MotionEvent.ACTION_UP)
      assertSame(linked, sheet.page)
      assertEquals(25L, sheet.page.strokes.single().audio?.startMs)
    }
  }

  @Test fun panningThePointerPastThePaperBottomNeverGrowsTheNote() {
    sheet.restore(SheetPoint(540.0, original.height.toDouble()), 1.0)
    listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).forEachIndexed { index, action ->
      val finger = MotionEvent.obtain(100L, 100L + index * 16, action, 540f, 550f - index * 100, 0)
      try { sheet.dispatchTouchEvent(finger) } finally { finger.recycle() }
    }
    assertSame(original, sheet.page)
  }

  @Test fun aSecondFingerImmediatelyInvalidatesTheCancelledTrail() {
    sheet.bind(original, tools.copy(drawWithFinger = true), false, false)
    val finger = MotionEvent.obtain(0, 1, MotionEvent.ACTION_DOWN, 300f, 384f, 0)
    try { sheet.dispatchTouchEvent(finger) } finally { finger.recycle() }
    sheet.draw(canvas)
    assertEquals(Color.RED, image.getPixel(300, 384))
    val shadow = org.robolectric.Shadows.shadowOf(sheet)
    shadow.clearWasInvalidated()
    val second = MotionEvent.obtain(0L, 6L,
      MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2,
      Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } },
      Array(2) { i -> MotionEvent.PointerCoords().apply { x = 300f + 150f * i; y = 384f } },
      0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    try { sheet.dispatchTouchEvent(second) } finally { second.recycle() }
    assertTrue(shadow.wasInvalidated())
    sheet.draw(canvas)
    assertEquals(Color.WHITE, image.getPixel(300, 384))
    assertSame(original, sheet.page)
  }

  // M4: a palm that the system cancels is not a reason to lose the trail.
  @Test fun aCancelledTouchKeepsTheTrail() {
    sheet.bind(original, tools.copy(laserStyle = LaserStyle.SOLID), false, false)
    pen(MotionEvent.ACTION_DOWN, 420f, 300f, 0)
    pen(MotionEvent.ACTION_MOVE, 620f, 300f, 40)
    pen(MotionEvent.ACTION_UP, 640f, 300f, 50)
    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)) {
      val palm = MotionEvent.obtain(100L, 110L, action, 700f, 600f, 0)
      try { sheet.dispatchTouchEvent(palm) } finally { palm.recycle() }
    }
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    sheet.draw(canvas)
    assertNotEquals(Color.WHITE, image.getPixel(520, 300))
    assertSame(original, sheet.page)
  }

  private fun trace(pointer: LaserPointer, y: Float, start: Long) {
    pointer.begin(tools.copy(laserStyle = LaserStyle.SOLID))
    for (i in 0..20) pointer.point(420f + i * 10f, y, start + i * 5L)
    pointer.finish()
  }

  // L3: a kept trace is computed once, not at every frame while nothing moves.
  @Test fun keptTracesAreNotRebuiltAtEveryFrame() {
    val pointer = LaserPointer(sheet)
    trace(pointer, 300f, 0)
    trace(pointer, 400f, 200)
    val matrix = android.graphics.Matrix()
    repeat(3) { pointer.draw(canvas, matrix) }
    assertEquals(2, pointer.tessellations)
    assertNotEquals(Color.WHITE, image.getPixel(520, 300))
  }

  // L3: pointing again while the trail fades lets the old marks finish fading.
  @Test fun aNewStrokeDuringTheFadeDoesNotCutTheOldTrailShort() {
    val pointer = LaserPointer(sheet)
    val matrix = android.graphics.Matrix()
    trace(pointer, 300f, 0)
    ShadowSystemClock.advanceBy(Duration.ofMillis(5150))
    image.eraseColor(Color.WHITE)
    pointer.draw(canvas, matrix)
    val fading = image.getPixel(520, 300)
    assertNotEquals(Color.WHITE, fading)
    pointer.begin(tools.copy(laserStyle = LaserStyle.SOLID))
    pointer.point(420f, 500f, 9000)
    pointer.point(620f, 500f, 9040)
    image.eraseColor(Color.WHITE)
    pointer.draw(canvas, matrix)
    assertNotEquals("The old trail vanished at once", Color.WHITE, image.getPixel(520, 300))
    assertNotEquals(Color.WHITE, image.getPixel(520, 500))
    ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    image.eraseColor(Color.WHITE)
    pointer.draw(canvas, matrix)
    assertEquals(Color.WHITE, image.getPixel(520, 300))
    assertNotEquals(Color.WHITE, image.getPixel(520, 500))
  }
}
