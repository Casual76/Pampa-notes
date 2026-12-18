package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.view.inputmethod.EditorInfo
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.core.graphics.createBitmap
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Only synthetic events on an isolated view. Never opens a user's library or touches the clipboard. */
class NotebookWritingDeviceTest {
  private val runner = InstrumentationRegistry.getInstrumentation()
  private val context = runner.targetContext
  private var time = 0L
  private var start = 0L

  private fun onSheet(settings: NotebookTools, block: NotebookSheet.(Bitmap) -> Unit) {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    var failure: Throwable? = null
    runner.runOnMainSync {
      failure = runCatching {
        val sheet = NotebookSheet(context)
        sheet.bind(NotePage(), settings, dark = false, paginated = false)
        sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 1080, 780)
        val pixels = createBitmap(1080, 780)
        try { sheet.block(pixels) } finally { pixels.recycle() }
      }.exceptionOrNull()
    }
    failure?.let { throw it }
  }

  private fun NotebookSheet.send(action: Int, x: Int, y: Int, finger: Boolean = false) {
    val props = MotionEvent.PointerProperties().apply {
      id = 4
      toolType = if (finger) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
    }
    val screen = transform!!.toScreen(SheetPoint(x.toDouble(), y.toDouble()))
    val coords = MotionEvent.PointerCoords().apply {
      this.x = screen.x.toFloat()
      this.y = screen.y.toFloat()
      pressure = .62f
      setAxisValue(MotionEvent.AXIS_TILT, .3f)
    }
    time += 12
    if (action == MotionEvent.ACTION_DOWN) start = time
    val event = MotionEvent.obtain(start, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
      if (finger) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS, 0)
    try { dispatchTouchEvent(event) } finally { event.recycle() }
  }

  @Test fun oneWritingLineBelowCursiveStaysStillUntilTheNextRowAtBothZoomLevels() {
    onSheet(NotebookTools(keepGuide = true, shapes = false)) { pixels ->
      val canvas = Canvas(pixels)
      fun reference(): Int {
        // The guide grows in and slides to a new row (D44): read it once it has settled.
        android.os.SystemClock.sleep(900)
        draw(canvas)
        val rows = (0 until pixels.height).filter { pixels.getPixel(844, it) != Color.WHITE }
        assertFalse(rows.isEmpty())
        assertTrue(rows.last() - rows.first() < 5)
        return rows.first()
      }
      send(MotionEvent.ACTION_DOWN, 225, 220)
      send(MotionEvent.ACTION_MOVE, 232, 200)
      send(MotionEvent.ACTION_MOVE, 239, 220)
      send(MotionEvent.ACTION_MOVE, 242, 205)
      val first = reference()
      assertTrue(first in 220..225)
      assertTrue(page.strokes.isEmpty())
      send(MotionEvent.ACTION_MOVE, 320, 236)
      send(MotionEvent.ACTION_UP, 389, 217)
      assertEquals(first, reference())
      assertEquals(6, page.strokes.single().points.size)
      assertEquals(236f, page.strokes.single().points.y(4), 0f)
      restore(SheetPoint(330.0, 220.0), 3.0)
      val zoomed = reference()
      assertTrue(zoomed in 393..403)
      send(MotionEvent.ACTION_DOWN, 218, 238)
      send(MotionEvent.ACTION_MOVE, 221, 258)
      send(MotionEvent.ACTION_UP, 225, 245)
      assertEquals(zoomed + 114, reference())
      assertEquals(2, page.strokes.size)
      val written = page
      bind(written, tools.copy(writingGuide = false), false, false)
      draw(canvas)
      assertTrue((0 until pixels.height).all { pixels.getPixel(844, it) == Color.WHITE })
      assertSame(written, page)
    }
  }

  @Test fun aShortLineAndALateAccentStillPermitAConnectedReturn() {
    onSheet(NotebookTools(keepGuide = true, shapes = false)) { pixels ->
      val canvas = Canvas(pixels)
      fun reference(): Int {
        writing.snapAnimations()
        draw(canvas)
        val rows = (0 until pixels.height).filter { row -> pixels.getPixel(844, row) != Color.WHITE }
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.last() - rows.first() < 5)
        return rows.first()
      }
      fun initial(x: Int, y: Int) {
        send(MotionEvent.ACTION_DOWN, x, y)
        send(MotionEvent.ACTION_MOVE, x + 12, y - 33)
        send(MotionEvent.ACTION_MOVE, x + 9, y)
        send(MotionEvent.ACTION_MOVE, x + 21, y - 15)
      }
      send(MotionEvent.ACTION_DOWN, 120, 180)
      send(MotionEvent.ACTION_MOVE, 121, 200)
      send(MotionEvent.ACTION_UP, 143, 186)
      val first = reference()
      assertTrue(first in 200..205)
      initial(120, 231)
      val second = reference()
      assertTrue(second in 232..236)
      send(MotionEvent.ACTION_MOVE, 147, 247)
      send(MotionEvent.ACTION_UP, 160, 226)
      assertEquals(second, reference())

      send(MotionEvent.ACTION_DOWN, 520, 211)
      send(MotionEvent.ACTION_MOVE, 521, 231)
      send(MotionEvent.ACTION_UP, 543, 216)
      send(MotionEvent.ACTION_DOWN, 128, 203)
      send(MotionEvent.ACTION_UP, 123, 207)
      assertEquals(second, reference())
      restore(SheetPoint(265.0, 231.0), 3.0)
      val zoomed = reference()
      send(MotionEvent.ACTION_DOWN, 135, 229)
      send(MotionEvent.ACTION_MOVE, 147, 267)
      send(MotionEvent.ACTION_MOVE, 156, 252)
      val third = reference()
      assertTrue("zoomed $zoomed, next $third", third - zoomed in 106..111)
      send(MotionEvent.ACTION_UP, 166, 278)
      assertEquals(third, reference())
      assertEquals(5, page.strokes.size)
      assertEquals(247f, page.strokes[1].points.y(4), .01f)
    }
  }

  @Test fun repeatedShortRowsFollowTheSameHandwritingHeightAcrossZoom() {
    onSheet(NotebookTools(keepGuide = true, shapes = false)) { pixels ->
      val canvas = Canvas(pixels)
      fun reference(base: Int) {
        writing.snapAnimations()
        draw(canvas)
        val rows = (0 until pixels.height).filter { row -> pixels.getPixel(844, row) != Color.WHITE }
        assertTrue("No guide for $base", rows.isNotEmpty())
        assertTrue(rows.last() - rows.first() < 5)
        val y = transform!!.toScreen(SheetPoint(120.0, base + 3.0)).y
        assertTrue("base=$base expected=$y actual=$rows", kotlin.math.abs(rows.first() - y) < 4)
      }
      send(MotionEvent.ACTION_DOWN, 120, 180)
      send(MotionEvent.ACTION_MOVE, 121, 200)
      send(MotionEvent.ACTION_UP, 143, 186)
      reference(200)
      for (y in listOf(231, 262, 293, 324)) {
        if (y == 293) restore(SheetPoint(200.0, 293.0), 3.0)
        send(MotionEvent.ACTION_DOWN, 120, y - 33)
        send(MotionEvent.ACTION_MOVE, 121, y)
        send(MotionEvent.ACTION_MOVE, 134, y - 15)
        send(MotionEvent.ACTION_MOVE, 143, y + 3)
        send(MotionEvent.ACTION_MOVE, 149, y - 10)
        reference(y)
        send(MotionEvent.ACTION_UP, 154, y + 14)
        reference(y)
      }
      send(MotionEvent.ACTION_DOWN, 158, 283)
      send(MotionEvent.ACTION_MOVE, 159, 293)
      send(MotionEvent.ACTION_MOVE, 181, 283)
      send(MotionEvent.ACTION_UP, 197, 293)
      reference(293)
      assertEquals(6, page.strokes.size)
    }
  }

  @Test fun readingTurnsPenAndFingerIntoNavigationAndRejectsLateKeyboardCommands() {
    onSheet(NotebookTools(selected = EditorTool.TEXT, drawWithFinger = true)) {
      val input = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
      assertTrue(input.commitText("Risonanza", 1))
      editor.finishEditing()
      val original = page
      readingOnly = true
      bind(page, tools.copy(selected = EditorTool.PEN), false, false)
      input.commitText("Sostituzione tardiva", 1)
      input.closeConnection()
      assertFalse(editor.focusForTyping())
      assertNull(editor.onCreateInputConnection(EditorInfo()))
      val oldZoom = transform!!.zoom
      val y = visibleCenter().y
      send(MotionEvent.ACTION_DOWN, 300, 540)
      send(MotionEvent.ACTION_MOVE, 306, 340)
      send(MotionEvent.ACTION_UP, 310, 340)
      assertTrue(visibleCenter().y > y)
      send(MotionEvent.ACTION_DOWN, 300, 540, finger = true)
      send(MotionEvent.ACTION_UP, 300, 540, finger = true)
      assertEquals(oldZoom, transform!!.zoom, 0.0)
      assertSame(original, page)
      assertTrue(page.strokes.isEmpty())
      assertEquals("Risonanza", editor.text.toString())
      readingOnly = false
      bind(page, tools.copy(selected = EditorTool.TEXT), false, false)
      assertNotNull(editor.onCreateInputConnection(EditorInfo()))
    }
  }

  @Test fun allThreeLaserStylesAreTemporaryAndIgnoreTheAudioClock() {
    onSheet(NotebookTools(selected = EditorTool.LASER, laserRainbow = false, laserColor = Color.RED)) { image ->
      val canvas = Canvas(image)
      val source = page
      recordingTime = { fail("A laser should not request recording coordinates"); null }
      for (style in dev.pampa.pampanotes.quaderno.ink.LaserStyle.entries) {
        bind(source, tools.copy(laserStyle = style), false, false)
        send(MotionEvent.ACTION_DOWN, 168, 254)
        send(MotionEvent.ACTION_MOVE, 396, 254)
        draw(canvas)
        assertEquals(Color.RED, image.getPixel(396, 254))
        send(MotionEvent.ACTION_UP, 407, 254)
        draw(canvas)
        assertSame(source, page)
        assertTrue(page.strokes.isEmpty())
        // Losing focus (the notification shade) keeps the trail; another page does not (D42).
        onWindowFocusChanged(false)
        draw(canvas)
        assertEquals(Color.RED, image.getPixel(407, 254))
        onWindowFocusChanged(true)
        bind(dev.pampa.pampanotes.core.quaderno.model.NotePage(), tools.copy(laserStyle = style), false, false)
        draw(canvas)
        assertEquals(Color.WHITE, image.getPixel(407, 254))
      }
    }
  }
}
