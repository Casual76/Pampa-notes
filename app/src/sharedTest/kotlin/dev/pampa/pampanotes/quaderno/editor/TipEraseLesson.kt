package dev.pampa.pampanotes.quaderno.editor

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ink.WetStroke
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import kotlin.math.abs
import org.junit.Assert.*

/** A light letter above the eraser, a broad one below, and a fountain pen whose nib turns through half a turn. */
internal suspend fun tipEraseLesson(root: File, sheet: NotebookSheet, gesture: suspend (() -> Unit) -> Unit) {
  val (part, wav) = lessonAudio(root)
  val store = NotebookStore(root.resolve("notes"))
  fun line(id: String, y: Float, pressure: Float) = PenStroke(
    id, Brush.BRUSH, width = 10f, points = InkPoints.Builder().apply {
      for (i in 0..20) add(300f + 5 * i, y, i * 10, pressure, 0f, 1.57f)
    }.build())
  val light = line("light", 200f, .1f)
  val broad = line("broad", 225f, .8f)
  val fountain = PenStroke("nib", Brush.FOUNTAIN, width = 12f, points = InkPoints.Builder().apply {
    add(300f, 400f, 0, .2f, 0f, 0f)
    add(400f, 400f, 600, .4f, 0f, 3.14f)
  }.build(), audio = AudioAnchor("part", 100, 700))
  val note = store.save(NotebookDocument(info = NoteInfo(id = "tips"),
    pages = listOf(NotePage(id = "a", width = 720f, strokes = listOf(light, broad, fountain))),
    recordings = listOf(Recording("voice", parts = listOf(part)))), mapOf(part.asset.sha256 to wav))
  val session = store.editSession(note, { page, _ -> page }, {})
  val tools = NotebookTools(selected = EditorTool.ERASER, eraserRadius = 8f, wholeStroke = true)
  suspend fun verify() {
    assertTrue(session.flush())
    assertEquals(session.state.value.document, store.load(session.noteId))
    store.verifyAsset(session.noteId, part.asset)
  }
  val pen = MotionEvent.PointerProperties().apply {
    id = 0
    toolType = MotionEvent.TOOL_TYPE_STYLUS
  }
  fun rub(start: SheetPoint, end: SheetPoint) {
    val down = SystemClock.uptimeMillis()
    fun send(point: SheetPoint, delta: Long, action: Int) {
      val at = sheet.pageToScreen(point)
      val pos = MotionEvent.PointerCoords().apply { x = at.x.toFloat(); y = at.y.toFloat(); pressure = .5f }
      val event = MotionEvent.obtain(down, down + delta, action, 1, arrayOf(pen), arrayOf(pos),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    send(start, 0, MotionEvent.ACTION_DOWN)
    send(end, 12, MotionEvent.ACTION_MOVE)
    val live = sheet.displayedStrokes()
    send(end, 24, MotionEvent.ACTION_UP)
    assertEquals(live, sheet.page.strokes)
  }
  gesture {
    assertFalse(WetStroke.of(light, 1, emptyList()).isNativeShape)
    assertFalse(WetStroke.of(broad, 2, emptyList()).isNativeShape)
    sheet.noteId = session.noteId
    sheet.commitPage = { old, next -> session.editFrom(old, next) }
    sheet.commitErase = session::erasePages
    sheet.bind(note.pages, 0, tools, false, false)
    sheet.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(660, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 720, 660)
    sheet.restore(SheetPoint(360.0, 330.0), 1.0)
    rub(SheetPoint(270.0, 211.0), SheetPoint(440.0, 211.0))
    assertEquals(listOf(light, fountain), sheet.page.strokes)
  }
  verify()
  val from = SheetPoint(350.0, 350.0)
  val to = SheetPoint(350.0, 450.0)
  gesture {
    sheet.bind(session.state.value.document.pages, 0, tools.copy(wholeStroke = false), false, false)
    rub(from, to)
    val lines = sheet.page.strokes
    assertEquals(3, lines.size)
    assertEquals(light, lines[0])
    for (i in 1..2) {
      val stroke = lines[i]
      val end = 2 - i
      assertTrue(abs(stroke.points.x(end) - 350f) >= 8f + stroke.tipRadius(end) - .0001f)
      assertEquals("part", stroke.audio?.partId)
    }
  }
  verify()
  val after = session.state.value.page
  gesture {
    rub(to, from)
    assertEquals(after, sheet.page)
    assertTrue(sheet.stepHistory(session, redo = false))
    assertEquals(listOf(light, fountain), sheet.page.strokes)
  }
  verify()
  gesture {
    assertTrue(sheet.stepHistory(session, redo = true))
    assertEquals(after, sheet.page)
  }
  verify()
  assertTrue(session.finishIfSaved(session.state.value.document.revision))
}
