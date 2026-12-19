package dev.pampa.pampanotes.quaderno.editor

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import org.junit.Assert.*

/** A single pass in each direction across two pages displayed at different scales. */
internal suspend fun eraserPass(root: File, sheet: NotebookSheet, gesture: suspend (() -> Unit) -> Unit) {
  val (part, wav) = lessonAudio(root)
  val store = NotebookStore(root.resolve("notes"))
  fun line(id: String, y: Float, width: Float) = PenStroke(
    id = id, brush = Brush.MONOLINE, width = 4f, audio = AudioAnchor("part", 400, 800),
    points = InkPoints.Builder().apply { add(100f, y, 0); add(width - 100f, y, 400) }.build(),
  )
  val note = store.save(NotebookDocument(info = NoteInfo(id = "eraser"), paginated = true, pages = listOf(
    NotePage(id = "a", height = 780f, strokes = listOf(line("first", 710f, 1080f))),
    NotePage(id = "b", width = 720f, strokes = listOf(line("second", 60f, 720f))),
    NotePage(id = "c", strokes = listOf(line("other", 60f, 1080f))),
  ), recordings = listOf(Recording("voice", parts = listOf(part)))), mapOf(part.asset.sha256 to wav))
  val session = store.editSession(note, { page, _ -> page }, {})
  suspend fun verify() {
    assertTrue(session.flush())
    assertEquals(session.state.value.document, store.load(session.noteId))
    store.verifyAsset(session.noteId, part.asset)
  }
  val tools = NotebookTools(selected = EditorTool.ERASER, eraserRadius = 12f, wholeStroke = false)
  val pen = MotionEvent.PointerProperties().apply {
    id = 0
    toolType = MotionEvent.TOOL_TYPE_STYLUS
  }
  for (reverse in listOf(false, true)) {
    val start = if (reverse) 1 else 0
    gesture {
      sheet.noteId = session.noteId
      sheet.commitPage = { old, next -> session.editFrom(old, next) }
      sheet.commitErase = session::erasePages
      sheet.onActivePage = session::showPage
      session.showPage(start)
      sheet.bind(session.state.value.document.pages, start, tools, false, true)
      sheet.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(660, MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 720, 660)
      sheet.restore(if (reverse) SheetPoint(360.0, 0.0) else SheetPoint(540.0, 780.0), 1.0)
      assertEquals(0..1, sheet.visiblePageRange())
      val down = SystemClock.uptimeMillis()
      fun sample(action: Int, page: Int, ms: Long) {
        val at = sheet.pageToScreen(if (page == 0) SheetPoint(540.0, 640.0) else SheetPoint(360.0, 110.0),
          sheet.strip.slot(page))
        assertTrue(at.y in 0.0..sheet.height.toDouble())
        val coords = MotionEvent.PointerCoords().apply { x = at.x.toFloat(); y = at.y.toFloat(); pressure = .5f }
        val e = MotionEvent.obtain(down, down + ms, action, 1, arrayOf(pen), arrayOf(coords),
          0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        try { sheet.dispatchTouchEvent(e) } finally { e.recycle() }
      }
      sample(MotionEvent.ACTION_DOWN, start, 0)
      if (!reverse) sample(MotionEvent.ACTION_MOVE, 1, 8)
      assertEquals(note.pages, session.state.value.document.pages)
      sample(MotionEvent.ACTION_UP, 1 - start, 16)
      assertEquals(start, session.state.value.index)
      assertEquals(session.state.value.document.pages, sheet.pages)
      for (page in sheet.pages.take(2)) {
        assertEquals(2, page.strokes.size)
        val (left, right) = page.strokes
        assertEquals("part", left.audio?.partId)
        assertEquals("part", right.audio?.partId)
        assertTrue(checkNotNull(left.audio).endMs < checkNotNull(right.audio).startMs)
      }
      assertEquals(note.pages[2], sheet.pages[2])
    }
    val cut = session.state.value.document.pages
    verify()
    gesture {
      assertTrue(sheet.stepHistory(session, redo = false))
      assertFalse(session.state.value.canUndo)
      assertEquals(note.pages, sheet.pages)
    }
    verify()
    gesture {
      assertTrue(sheet.stepHistory(session, redo = true))
      assertFalse(session.state.value.canRedo)
      assertEquals(cut, sheet.pages)
    }
    verify()
    if (!reverse) gesture { assertTrue(sheet.stepHistory(session, redo = false)) }
  }
  assertTrue(session.finishIfSaved(session.state.value.document.revision))
}
