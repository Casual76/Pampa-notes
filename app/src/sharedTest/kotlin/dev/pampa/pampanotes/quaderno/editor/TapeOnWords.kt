package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextPaint
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.TapeThickness
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*

/** Place a real strip on the small word after a large heading, then hide and reveal it. */
internal suspend fun tapeOnWords(context: Context, directory: File): Float {
  val source = PageText("Titolo    appunti\nSeconda riga", spans = listOf(
    TextSpan(0, 6, TextStyle(fontSize = 60f)), TextSpan(10, 17, TextStyle(fontSize = 12f))))
  val page = NotePage(text = source)
  val tools = NotebookTools(selected = EditorTool.TAPE, tapeFitText = true, tapeStraight = true).let {
    it.copy(tape = it.tape.copy(width = TapeThickness.THICK.width))
  }
  val saved = withContext(Dispatchers.Main.immediate) {
    val sheet = NotebookSheet(context)
    sheet.wet.surfaceFactory = { _, _ -> null }
    sheet.bind(page, tools, false, false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    val editor = sheet.editor
    val layout = requireNotNull(editor.layout)
    val box = RectF()
    val path = Path()
    layout.getSelectionPath(10, 17, path)
    @Suppress("DEPRECATION")
    path.computeBounds(box, true)
    val font = TextPaint(editor.paint).apply { textSize = 12f }.fontMetricsInt
    val height = (font.descent - font.ascent).toFloat()
    val center = editor.totalPaddingTop + layout.getLineBaseline(0) + (font.ascent + font.descent) / 2f
    val x = editor.totalPaddingLeft + box.left + 1
    val end = editor.totalPaddingLeft + box.right - 1
    val start = SystemClock.uptimeMillis()
    var time = start
    fun stylus(action: Int, at: Float) {
      val p = requireNotNull(sheet.transform).toScreen(SheetPoint(at.toDouble(), center + 3.0))
      val pointer = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_STYLUS }
      val point = MotionEvent.PointerCoords().also { it.x = p.x.toFloat(); it.y = p.y.toFloat(); it.pressure = .65f }
      val event = MotionEvent.obtain(start, time, action, 1, arrayOf(pointer), arrayOf(point),
        0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
      try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      time += 12L
    }
    stylus(MotionEvent.ACTION_DOWN, x)
    stylus(MotionEvent.ACTION_MOVE, end)
    val preview = checkNotNull(sheet.liveStroke)
    assertEquals(height, preview.width, 1f)
    assertEquals(center, preview.points.y(0), 1f)
    stylus(MotionEvent.ACTION_UP, end)
    val stroke = sheet.page.strokes.single()
    assertEquals(Brush.TAPE, stroke.brush)
    assertEquals(preview.width, stroke.width, 0f)
    assertEquals(preview.points.y(0), stroke.points.y(0), 0f)
    assertEquals(source, sheet.page.text)
    repeat(2) { i ->
      stylus(MotionEvent.ACTION_DOWN, (x + end) / 2)
      stylus(MotionEvent.ACTION_UP, (x + end) / 2)
      assertEquals(i == 0, sheet.study.isRevealed(stroke.id))
      assertEquals(stroke, sheet.page.strokes.single())
    }
    sheet.page
  }
  return withContext(Dispatchers.IO) {
    val root = File(directory, "word-masks")
    val note = NotebookStore(root).save(NotebookDocument(pages = listOf(saved)))
    val reopened = NotebookStore(root).load(note.info.id).pages.single()
    assertEquals(saved, reopened)
    reopened.strokes.single().width
  }
}
