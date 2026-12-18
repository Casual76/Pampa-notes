package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.ToolPreferences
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
class WritingLineTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private val changes = mutableListOf<NotePage>()
  private val tools = NotebookTools(shapes = false)
  private val image: Bitmap = createBitmap(1080, 780)
  private val paint = Canvas(image)

  init {
    sheet.onChange = { changes.add(it) }
    bind(NotePage(), tools)
  }

  private fun bind(page: NotePage = sheet.page, settings: NotebookTools = tools, dark: Boolean = false) {
    sheet.bind(page, settings, dark, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun pen(action: Int, x: Float, y: Float, button: Boolean = false) {
    val p = sheet.transform!!.toScreen(SheetPoint(x.toDouble(), y.toDouble()))
    val props = MotionEvent.PointerProperties().apply {
      id = 4
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = p.x.toFloat()
      this.y = p.y.toFloat()
      pressure = .62f
      orientation = -.25f
      setAxisValue(MotionEvent.AXIS_TILT, .3f)
    }
    val event = MotionEvent.obtain(100L, 103L, action, 1, arrayOf(props), arrayOf(coords), 0,
      if (button) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun letter(x: Float = 175f, y: Float = 220f) {
    pen(MotionEvent.ACTION_DOWN, x, y - 20)
    pen(MotionEvent.ACTION_MOVE, x + 2, y)
    pen(MotionEvent.ACTION_UP, x + 12, y - 18)
  }

  // Read a column well away from every actual mark. There should be exactly
  // one short band of pixels on either light or dark paper. The guide enters and
  // moves with an animation: by default the reading waits until it has settled.
  private fun line(settle: Boolean = true, column: Int = 844): IntRange? {
    if (settle) ShadowSystemClock.advanceBy(Duration.ofMillis(900))
    sheet.draw(paint)
    val pixels = (0 until image.height).filter { row ->
      image.getPixel(column, row) != if (sheet.dark) Color.BLACK else Color.WHITE
    }
    if (pixels.isEmpty()) return null
    assertTrue("Multiple guides $pixels", pixels.last() - pixels.first() < 5)
    return pixels.first()..pixels.last()
  }

  @Test fun followsNewLineNotLettersAndLeavesInkAudioAndUndoAlone() {
    sheet.recordingTime = { AudioAnchor("part", 110L, 124L) }
    assertNull(line())
    letter()
    val first = requireNotNull(line())
    assertTrue(first.first in 220..225)
    val stroke = changes.single().strokes.single()
    assertEquals(3, stroke.points.size)
    assertEquals(220f, stroke.points.y(1), 0f)
    assertEquals(.62f, stroke.points.pressure(1)!!, 0f)
    assertEquals(AudioAnchor("part", 110L, 124L), stroke.audio)
    letter(x = 390f, y = 224f)
    assertEquals(first, line())
    letter(x = 174f, y = 257f)
    assertEquals(first.first + 37, requireNotNull(line()).first)
    assertEquals(3, sheet.page.strokes.size)
    assertEquals(3, changes.size)
  }

  @Test fun theLineIsVisibleWhileThePenIsDownAndFadesOnlyAfterPenUp() {
    pen(MotionEvent.ACTION_DOWN, 300f, 201f)
    pen(MotionEvent.ACTION_MOVE, 303f, 223f)
    pen(MotionEvent.ACTION_MOVE, 308f, 202f)
    val first = requireNotNull(line())
    ShadowSystemClock.advanceBy(Duration.ofSeconds(7))
    assertEquals(first, line())
    assertTrue(changes.isEmpty())
    pen(MotionEvent.ACTION_UP, 312f, 235f)
    assertEquals(first, line())
    val time = SystemClock.uptimeMillis()
    ShadowSystemClock.advanceBy(Duration.ofSeconds(6))
    assertTrue(SystemClock.uptimeMillis() > time)
    assertNull(line())
    assertEquals(1, changes.size)
    letter(x = 360f, y = 227f)
    assertEquals(first, line())
  }

  @Test fun theLineMovesWithThePageButIsStillHairlineAtTripleZoom() {
    bind(dark = true)
    letter()
    val first = requireNotNull(line())
    assertTrue(first.first in 220..225)
    val center = SheetPoint(290.0, 220.0)
    sheet.restore(center, 3.0)
    val enlarged = requireNotNull(line())
    assertTrue(enlarged.first in 394..402)
    assertTrue(kotlin.math.abs(first.count() - enlarged.count()) <= 1)
    sheet.display(sheet.transform!!.panBy(0.0, -101.0))
    assertEquals(enlarged.first - 101, requireNotNull(line()).first)
    assertEquals(1, changes.size)
  }

  @Test fun cancellingOrSwitchingPagesNeverLeavesALineBehind() {
    letter()
    val page = sheet.page
    pen(MotionEvent.ACTION_DOWN, 180f, 350f)
    pen(MotionEvent.ACTION_MOVE, 184f, 372f)
    pen(MotionEvent.ACTION_MOVE, 192f, 361f)
    assertNotNull(line())
    pen(MotionEvent.ACTION_CANCEL, 196f, 364f)
    assertNull(line())
    assertSame(page, sheet.page)
    letter()
    assertNotNull(line())
    bind(NotePage())
    assertNull(line())
    assertTrue(sheet.page.strokes.isEmpty())
  }

  @Test fun keyboardWithStylusIsStillWritingButEraserMarkersLaserLassoAndPanningNeverAre() {
    bind(settings = tools.copy(selected = EditorTool.TEXT))
    letter()
    assertNotNull(line())
    for (t in listOf(EditorTool.ERASER, EditorTool.HIGHLIGHTER, EditorTool.LASER, EditorTool.LASSO)) {
      bind(NotePage(), tools.copy(selected = t))
      letter()
      assertNull(t.name, line())
    }
    bind(NotePage())
    pen(MotionEvent.ACTION_DOWN, 455f, 120f, button = true)
    pen(MotionEvent.ACTION_MOVE, 455f, 152f, button = true)
    pen(MotionEvent.ACTION_UP, 477f, 117f, button = true)
    assertNull(line())
    val before = sheet.page
    listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP).forEachIndexed { index, action ->
      val finger = MotionEvent.obtain(400L, 400L + index * 10, action, 818f, 200f + 32 * index, 0)
      try { sheet.dispatchTouchEvent(finger) } finally { finger.recycle() }
    }
    assertSame(before, sheet.page)
    assertNull(line())
  }

  @Test fun disablingDuringAPauseRemovesOnlyTheLineAndPersistsAcrossNewNotes() {
    letter()
    assertNotNull(line())
    val original = sheet.page
    val settings = tools.copy(writingGuide = false, guideStrength = 74, keepGuide = true)
    bind(original, settings)
    assertSame(original, sheet.page)
    assertNull(line())
    val prefs = ToolPreferences(sheet.context)
    prefs.save(settings)
    assertEquals(settings, ToolPreferences(sheet.context).load())
    letter()
    assertNull(line())
    bind(settings = settings.copy(writingGuide = true))
    letter()
    ShadowSystemClock.advanceBy(Duration.ofSeconds(35))
    assertNotNull(line())
    assertEquals(3, changes.size)
  }

  @Test fun anErasedLineNoLongerDeterminesTheNextWritingPosition() {
    letter()
    val y = requireNotNull(line()).first
    pen(MotionEvent.ACTION_DOWN, 181f, 210f, button = true)
    pen(MotionEvent.ACTION_UP, 181f, 210f, button = true)
    assertTrue(sheet.page.strokes.isEmpty())
    assertNull(line())
    letter(y = 230f)
    assertEquals(y + 10, requireNotNull(line()).first)
  }

  private fun fingers(action: Int, right: Float, count: Int, y0: Float = 220f) {
    val e = MotionEvent.obtain(200L, 220L, action, count,
      Array(count) { i -> MotionEvent.PointerProperties().apply {
        id = 4 + i
        toolType = MotionEvent.TOOL_TYPE_FINGER
      } }, Array(count) { i -> MotionEvent.PointerCoords().apply {
        x = if (i == 0) 300f else right
        this.y = y0
      } }, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    try { sheet.dispatchTouchEvent(e) } finally { e.recycle() }
  }

  @Test fun pinchWithFingerDrawingEnabledRestoresTheCommittedLineAndOnlyZooms() {
    bind(settings = tools.copy(drawWithFinger = true, keepGuide = true))
    letter()
    val y = requireNotNull(line()).first
    val before = sheet.page
    fingers(MotionEvent.ACTION_DOWN, 600f, 1)
    val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    fingers(MotionEvent.ACTION_POINTER_DOWN or second, 600f, 2)
    fingers(MotionEvent.ACTION_MOVE, 900f, 2)
    fingers(MotionEvent.ACTION_POINTER_UP or second, 900f, 2)
    fingers(MotionEvent.ACTION_UP, 0f, 1)
    assertEquals(2.0, sheet.transform!!.zoom, .001)
    assertSame(before, sheet.page)
    assertEquals(1, changes.size)
    val newLine = requireNotNull(line())
    assertTrue(newLine.first in y..y + 5)
  }

  @Test fun switchingToTimedWhileAttachedSchedulesAFrameEvenIfTheUserStopsWriting() {
    val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
    try {
      activity.get().setContentView(sheet)
      val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
      looper.idle()
      bind(settings = tools.copy(keepGuide = true))
      letter()
      looper.idleFor(Duration.ofMillis(100))
      bind(settings = tools)
      looper.idleFor(Duration.ofMillis(400))
      val shadow = org.robolectric.Shadows.shadowOf(sheet)
      shadow.clearWasInvalidated()
      looper.idleFor(Duration.ofSeconds(4))
      assertTrue("The display needs refreshing after the writing pause", shadow.wasInvalidated())
    } finally { activity.pause().stop().destroy() }
  }

  @Test fun theGuideGrowsOutOfThePenAndLeavesSoftly() {
    pen(MotionEvent.ACTION_DOWN, 300f, 201f)
    pen(MotionEvent.ACTION_MOVE, 303f, 223f)
    pen(MotionEvent.ACTION_MOVE, 308f, 202f)
    assertNull(line(settle = false, column = 330))
    ShadowSystemClock.advanceBy(Duration.ofMillis(120))
    val growing = requireNotNull(line(settle = false, column = 330))
    assertNull(line(settle = false, column = 844))
    val settled = requireNotNull(line())
    assertEquals(growing, settled)
    assertEquals(settled, line(settle = false, column = 330))
    pen(MotionEvent.ACTION_UP, 312f, 235f)
    fun shade(): Int {
      sheet.draw(paint)
      return Color.red(image.getPixel(844, settled.first))
    }
    ShadowSystemClock.advanceBy(Duration.ofMillis(3000))
    val full = shade()
    ShadowSystemClock.advanceBy(Duration.ofMillis(330))
    val leaving = shade()
    assertTrue("$full then $leaving", leaving in full + 1..254)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    assertNull(line(settle = false))
    assertEquals(1, changes.size)
  }

  @Test fun aNewLineMovesTheGuideWithoutItEverDisappearing() {
    letter()
    val first = requireNotNull(line())
    pen(MotionEvent.ACTION_DOWN, 174f, 237f)
    assertEquals(first, line(settle = false))
    pen(MotionEvent.ACTION_MOVE, 176f, 257f)
    pen(MotionEvent.ACTION_UP, 186f, 239f)
    val moving = requireNotNull(line(settle = false))
    assertTrue("$moving", moving.first in first.first until first.first + 37)
    ShadowSystemClock.advanceBy(Duration.ofMillis(90))
    val between = requireNotNull(line(settle = false))
    assertTrue("$between", between.first in first.first + 1 until first.first + 37)
    assertEquals(first.first + 37, requireNotNull(line()).first)
  }

  @Test fun withReducedMotionTheGuideAppearsAndMovesAtOnce() {
    val scale = android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
    scale.invoke(null, 0f)
    try {
      letter()
      val first = requireNotNull(line(settle = false))
      assertTrue(first.first in 220..225)
      letter(x = 174f, y = 257f)
      assertEquals(first.first + 37, requireNotNull(line(settle = false)).first)
    } finally { scale.invoke(null, 1f) }
  }

  // L1: a dot or an accent that starts a new line does not find a base: the guide stays put.
  @Test fun aDotOnANewLineDoesNotMakeTheGuideBlink() {
    letter()
    val first = requireNotNull(line())
    pen(MotionEvent.ACTION_DOWN, 300f, 300f)
    pen(MotionEvent.ACTION_UP, 300f, 300f)
    assertEquals(first, line(settle = false))
    assertEquals(first, line())
    assertEquals(2, changes.size)
  }

  @Test fun outOfBandTapStillSchedulesExpiryOfTheVisibleGuide() {
    val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
    try {
      activity.get().setContentView(sheet)
      val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
      looper.idle()
      bind(settings = tools.copy(keepGuide = false))
      letter()
      val first = requireNotNull(line())
      pen(MotionEvent.ACTION_DOWN, 300f, 300f)
      pen(MotionEvent.ACTION_UP, 300f, 300f)
      assertEquals(first, line(settle = false))
      looper.idleFor(Duration.ofMillis(1200))
      assertEquals(first, line(settle = false))
      val shadow = org.robolectric.Shadows.shadowOf(sheet)
      shadow.clearWasInvalidated()
      // Evitare sheet.draw() prima dell'assert. Forzarlo nasconderebbe il problema.
      looper.idleFor(Duration.ofMillis(2100))
      assertTrue("The retained guide must request its own expiry frame", shadow.wasInvalidated())
      looper.idleFor(Duration.ofMillis(1200))
      assertNull(line(settle = false))
      assertEquals(2, changes.size)
    } finally { activity.pause().stop().destroy() }
  }

  @Test fun aSlowFirstLetterGetsTheSameEntranceAsAFastOne() {
    pen(MotionEvent.ACTION_DOWN, 300f, 201f)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
    pen(MotionEvent.ACTION_MOVE, 303f, 223f)
    pen(MotionEvent.ACTION_MOVE, 308f, 202f)
    assertNull(line(settle = false, column = 844))
    ShadowSystemClock.advanceBy(Duration.ofMillis(120))
    assertNotNull(line(settle = false, column = 330))
    assertNull(line(settle = false, column = 844))
    assertTrue(checkNotNull(line()).first in 223..228)
    pen(MotionEvent.ACTION_UP, 325f, 221f)
    assertEquals(1, changes.size)
  }

  @Test fun aConnectedLoopAfterAShortLineMovesOnceAndLeavesTheDescendingStrokeUntouched() {
    bind(settings = tools.copy(keepGuide = true))
    letter(120f, 220f)
    val first = requireNotNull(line())
    pen(MotionEvent.ACTION_DOWN, 120f, 251f)
    pen(MotionEvent.ACTION_MOVE, 132f, 218f)
    assertEquals(first, line(settle = false))
    pen(MotionEvent.ACTION_MOVE, 129f, 251f)
    pen(MotionEvent.ACTION_MOVE, 141f, 236f)
    ShadowSystemClock.advanceBy(Duration.ofMillis(90))
    assertTrue(requireNotNull(line(settle = false)).first in first.first + 1 until first.first + 31)
    val next = requireNotNull(line())
    assertTrue(next.first in 252..256)
    pen(MotionEvent.ACTION_MOVE, 153f, 268f)
    pen(MotionEvent.ACTION_UP, 163f, 245f)
    assertEquals(next, line())
    assertEquals(2, changes.size)
    val ink = sheet.page.strokes.last().points
    assertEquals(6, ink.size)
    assertEquals(268f, ink.y(4), .01f)
  }

  @Test fun anInteriorTurnNeverFlashesASecondHigherGuide() {
    pen(MotionEvent.ACTION_DOWN, 120f, 188f)
    pen(MotionEvent.ACTION_MOVE, 129f, 193f)
    pen(MotionEvent.ACTION_MOVE, 132f, 187f)
    assertNull(line())
    pen(MotionEvent.ACTION_MOVE, 130f, 180f)
    pen(MotionEvent.ACTION_MOVE, 130f, 200f)
    pen(MotionEvent.ACTION_MOVE, 141f, 189f)
    val baseline = requireNotNull(line())
    assertTrue(baseline.first in 201..205)
    pen(MotionEvent.ACTION_UP, 152f, 213f)
    assertEquals(baseline, line())
  }

  @Test fun aDotBeforeAnyWritingCannotSetTheOriginOfTheEntrance() {
    pen(MotionEvent.ACTION_DOWN, 930f, 350f)
    pen(MotionEvent.ACTION_UP, 930f, 350f)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(15))
    letter(120f, 220f)
    ShadowSystemClock.advanceBy(Duration.ofMillis(70))
    assertNotNull(line(settle = false, column = 160))
    assertNull(line(settle = false, column = 910))
    assertNotNull(line())
  }

  @Test fun anOffscreenFadeCannotResumeAsASlideFromTheOldWritingPosition() {
    letter()
    assertNotNull(line())
    sheet.restore(SheetPoint(420.0, 600.0), 3.0)
    ShadowSystemClock.advanceBy(Duration.ofMillis(2350))
    assertNull(line(settle = false))
    // No intervening frames while the old row is off screen.
    ShadowSystemClock.advanceBy(Duration.ofMillis(1200))
    letter(420f, 620f)
    ShadowSystemClock.advanceBy(Duration.ofMillis(90))
    val shown = requireNotNull(line(settle = false, column = 500))
    assertTrue("Unexpected entrance from above $shown", shown.first in 455..461)
    assertEquals(shown, line())
  }

  @Test fun switchingMotionBackOnDoesNotReplayTheLastLineBreak() {
    letter()
    assertNotNull(line())
    sheet.reducedMotion = true
    letter(120f, 250f)
    val next = requireNotNull(line(settle = false))
    assertTrue(next.first in 250..255)
    sheet.reducedMotion = false
    assertEquals(next, line(settle = false))
    ShadowSystemClock.advanceBy(Duration.ofMillis(80))
    assertEquals(next, line(settle = false))
  }

  @Test fun aDotBeforeAPinchCannotTurnThePinchIntoAPermanentLine() {
    bind(settings = tools.copy(drawWithFinger = true, keepGuide = true))
    pen(MotionEvent.ACTION_DOWN, 930f, 350f)
    pen(MotionEvent.ACTION_UP, 930f, 350f)
    val before = sheet.page
    assertFalse(sheet.writing.active)
    fingers(MotionEvent.ACTION_DOWN, 600f, 1, 200f)
    fingers(MotionEvent.ACTION_MOVE, 600f, 1, 240f)
    fingers(MotionEvent.ACTION_MOVE, 600f, 1, 220f)
    assertTrue(sheet.writing.active)
    val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    fingers(MotionEvent.ACTION_POINTER_DOWN or second, 600f, 2)
    fingers(MotionEvent.ACTION_MOVE, 900f, 2)
    fingers(MotionEvent.ACTION_POINTER_UP or second, 900f, 2)
    fingers(MotionEvent.ACTION_UP, 0f, 1)
    assertEquals(2.0, sheet.transform!!.zoom, .001)
    assertSame(before, sheet.page)
    ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
    assertFalse(sheet.writing.active)
    assertNull(line())
  }

  @Test fun theLastPenSampleCanStartTheGuideEvenWhenInkIsOnTheFrontBuffer() {
    val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
    try {
      sheet.wet.surfaceFactory = { _, scene -> FakeWetSurface(activity.get(), scene) }
      activity.get().setContentView(sheet)
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      bind(settings = tools.copy(keepGuide = true))
      sheet.wet.attach()
      pen(MotionEvent.ACTION_DOWN, 175f, 200f)
      pen(MotionEvent.ACTION_MOVE, 177f, 220f)
      assertTrue(sheet.wet.drawing)
      assertFalse(sheet.writing.active)
      val shadow = org.robolectric.Shadows.shadowOf(sheet)
      shadow.clearWasInvalidated()
      pen(MotionEvent.ACTION_UP, 187f, 202f)
      assertTrue(sheet.wet.pending.isNotEmpty())
      assertTrue(sheet.writing.active)
      assertTrue(shadow.wasInvalidated())
      assertTrue(requireNotNull(line()).first in 220..225)
      assertEquals(3, sheet.page.strokes.single().points.size)
    } finally { activity.pause().stop().destroy() }
  }
}
