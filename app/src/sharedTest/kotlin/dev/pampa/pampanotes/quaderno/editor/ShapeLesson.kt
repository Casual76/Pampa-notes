package dev.pampa.pampanotes.quaderno.editor

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*

/** A slow stroke, a real pause with a trembling tip, and a slow restart on the same line. */
internal class ShapeLesson(private val root: File) {
  private val store = NotebookStore(root)
  private val note = store.save(NotebookDocument(info = NoteInfo(id = "hand"), pages = listOf(NotePage())))
  private val session = NotebookSession(note) { current, files -> store.save(current, files) }
  private val props = arrayOf(MotionEvent.PointerProperties().apply {
    id = 0
    toolType = MotionEvent.TOOL_TYPE_STYLUS
  })

  enum class Gesture { SLOW, HOLD, RESUME, SHORT_END, PRESSURE }

  suspend fun write(
    sheet: NotebookSheet, gesture: Gesture, zoom: Double, highlighter: Boolean = false,
    checkWet: Boolean = false, wait: suspend (Long) -> Unit,
  ) {
    check(session.reserveRecording(CaptureDraft(recordingId = "lesson", partId = "part")))
    val tools = NotebookTools(
      selected = if (highlighter) EditorTool.HIGHLIGHTER else EditorTool.PEN,
      pen = PenPreset(Brush.MONOLINE, 0xff000000.toInt(), 3f),
      shapes = true, writingGuide = false,
    )
    sheet.bind(session.state.value.page, tools, false, false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    sheet.restore(SheetPoint(540.0, 400.0), zoom)
    assertEquals(zoom, checkNotNull(sheet.transform).zoom, .001)
    sheet.commitPage = { before, after -> session.editFrom(before, after) }
    var raw: PenStroke? = null
    var straight: PenStroke? = null
    sheet.onShapeStraightened = { _, original, shape ->
      raw = original
      straight = shape
    }
    val start = SystemClock.uptimeMillis()
    var tick = 0
    sheet.recordingTime = { AudioAnchor("part", 1000L + tick) }
    val expected = InkPoints.Builder()
    fun send(action: Int, indices: IntRange, point: (Int) -> SheetPoint) {
      fun coords(i: Int): MotionEvent.PointerCoords {
        val p = point(i)
        val screen = sheet.pageToScreen(p)
        val force = .25f + (i % 7) * .075f
        if (action != MotionEvent.ACTION_UP) {
          expected.add(p.x.toFloat(), p.y.toFloat(), tick, force, .25f, .5f)
        }
        return MotionEvent.PointerCoords().apply {
          x = screen.x.toFloat()
          y = screen.y.toFloat()
          pressure = force
          orientation = .5f
          setAxisValue(MotionEvent.AXIS_TILT, .25f)
        }
      }
      val event = MotionEvent.obtain(start, start + tick, action, 1, props, arrayOf(coords(indices.first)),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try {
        for (i in indices.first + 1..indices.last) {
          tick += 4
          event.addBatch(start + tick, arrayOf(coords(i)), 0)
        }
        sheet.dispatchTouchEvent(event)
      } finally { event.recycle() }
    }

    fun line(i: Int) = SheetPoint(440.0 + 160.0 * i / 192, 400.0 + 3.0 * sin(i * PI / 192))
    fun jitter(i: Int) = SheetPoint(600.0 + (if (i % 2 == 0) .6 else -.6) / zoom, 400.0)
    fun resume(i: Int) = SheetPoint(600.0 + i * .125, 400.0 + i * .0625)

    fun preview() = checkNotNull(sheet.liveStroke).points.also { shown ->
      if (checkWet) assertEquals(shown, checkNotNull(sheet.wet.currentWet).committed().points)
    }

    send(MotionEvent.ACTION_DOWN, 0..0, ::line)
    for (group in 0 until 12) {
      if (gesture == Gesture.SLOW) wait(64)
      tick += 4
      send(MotionEvent.ACTION_MOVE, group * 16 + 1..group * 16 + 16, ::line)
    }
    if (gesture == Gesture.SLOW) {
      assertEquals(403f, preview().y(96), .001f)
      send(MotionEvent.ACTION_UP, 192..192, ::line)
    } else {
      tick += 4
      val shortEnd = SheetPoint(600.0 + .5 / zoom, 400.0)
      when (gesture) {
        Gesture.SHORT_END -> send(MotionEvent.ACTION_MOVE, 1..1) { shortEnd }
        Gesture.PRESSURE -> send(MotionEvent.ACTION_MOVE, 193..198) { line(192) }
        else -> send(MotionEvent.ACTION_MOVE, 1..64, ::jitter)
      }
      wait(570)
      assertEquals(400f, preview().y(96), .02f)
      tick += 570
      if (gesture == Gesture.RESUME) {
        send(MotionEvent.ACTION_MOVE, 1..160, ::resume)
        assertEquals(403f, preview().y(96), .001f)
        send(MotionEvent.ACTION_UP, 160..160, ::resume)
      } else if (gesture == Gesture.PRESSURE) {
        send(MotionEvent.ACTION_MOVE, 199..203) { line(192) }
        send(MotionEvent.ACTION_UP, 203..203) { line(192) }
      } else if (gesture == Gesture.SHORT_END) {
        val fitted = preview()
        assertEquals(shortEnd.x.toFloat(), fitted.x(fitted.size - 1), .001f)
        send(MotionEvent.ACTION_UP, 1..1) { shortEnd }
      } else {
        send(MotionEvent.ACTION_MOVE, 65..82, ::jitter)
        send(MotionEvent.ACTION_UP, 82..82, ::jitter)
      }
    }
    val committed = session.state.value.page.strokes.single()
    val audio = AudioAnchor("part", 1000L, 1000L + tick)
    assertEquals(audio, committed.audio)
    if (gesture == Gesture.HOLD || gesture == Gesture.SHORT_END || gesture == Gesture.PRESSURE) {
      assertEquals(straight, committed)
      assertEquals(audio, raw?.audio)
      assertEquals(committed.id, raw?.id)
    } else {
      assertNull(raw)
      assertNull(straight)
    }
    val actual = (raw ?: committed).points
    val trace = expected.build()
    assertEquals(trace.size, actual.size)
    for (i in 0 until trace.size) {
      assertEquals(trace.x(i), actual.x(i), .001f)
      assertEquals(trace.y(i), actual.y(i), .001f)
      assertEquals(trace.pressure(i), actual.pressure(i))
      assertEquals(trace.timeMs(i), actual.timeMs(i))
      assertEquals(trace.tilt(i), actual.tilt(i))
      assertEquals(trace.orientation(i), actual.orientation(i))
    }
    saved()
    if (raw != null) {
      // The exact replacement used by the offer to restore the handwritten version.
      val before = session.state.value.page
      sheet.change(before.copy(strokes = listOf(checkNotNull(raw))))
      saved()
      assertTrue(sheet.stepHistory(session, redo = false))
      assertEquals(committed, session.state.value.page.strokes.single())
      assertTrue(sheet.stepHistory(session, redo = true))
      assertEquals(raw, session.state.value.page.strokes.single())
      saved()
    }
  }

  private suspend fun saved() {
    assertTrue(session.flush())
    val disk = NotebookStore(root).load(note.info.id)
    assertEquals(session.state.value.document, disk)
  }
}
