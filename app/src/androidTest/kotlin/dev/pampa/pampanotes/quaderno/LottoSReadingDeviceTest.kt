package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.inputmethod.EditorInfo
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic views and strokes. No real library, preferences or input method. */
class LottoSReadingDeviceTest : LongNoteDeviceBench() {
  @Test fun s01RecreateAtTheReadingPointAndInterruptTheScrollBar() = probe("S01", generate = false) {
    withContext(Dispatchers.Main.immediate) {
      val typed = NotePage(id = "a", height = 100_000f, text = PageText("Una frase semplice.\n".repeat(900)))
      val view = NotebookSheet(context)
      view.wet.surfaceFactory = { _, _ -> null }
      view.lastViewPageId = typed.id
      view.lastView = doubleArrayOf(1.5, 540.0, 23_000.0)
      view.savedSelectionPageId = typed.id
      view.savedSelection = intArrayOf(20, 20)
      view.bind(typed, NotebookTools(selected = EditorTool.TEXT), false, false)
      view.size(1400, 800)
      assertEquals(20, view.editor.selectionEnd)
      assertEquals(23_000.0, view.transform!!.readingPoint.y, .01)
      assertEquals(1.5, view.transform!!.zoom, .001)
      assertTrue(view.editor.hasFocus())
      val ime = requireNotNull(view.editor.onCreateInputConnection(EditorInfo()))
      assertTrue(ime.commitText("x", 1))
      view.size(1400, 800)
      assertEquals('x', view.page.text.value[20])
      assertTrue(view.transform!!.readingPoint.y < 1_000.0)

      val book = NotebookSheet(context)
      book.wet.surfaceFactory = { _, _ -> null }
      book.bind(List(80) { NotePage(id = "p$it") }, 0, NotebookTools(), dark = false, paginated = true)
      book.size(1080, 1400)
      val down = SystemClock.uptimeMillis()
      fun touch(action: Int, x: Float, y: Float, elapsed: Long) {
        val props = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coords = MotionEvent.PointerCoords().also { it.x = x; it.y = y; it.pressure = 1f }
        val start = if (elapsed < 100) down else down + 100
        val event = MotionEvent.obtain(start, down + elapsed, action, 1, arrayOf(props), arrayOf(coords), 0, 0,
          1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { book.dispatchTouchEvent(event) } finally { event.recycle() }
      }
      assertTrue(book.scroll.page(true))
      val handle = checkNotNull(book.scroll.thumb())
      touch(MotionEvent.ACTION_DOWN, handle.centerX(), handle.centerY(), 0)
      touch(MotionEvent.ACTION_MOVE, handle.centerX(), 500f, 10)
      assertTrue(book.scroll.dragging)
      val page = book.activeIndex
      val position = book.transform!!.readingPoint
      assertTrue(page > 1)
      book.onWindowFocusChanged(false)
      book.onWindowFocusChanged(true)
      touch(MotionEvent.ACTION_DOWN, 200f, 950f, 100)
      touch(MotionEvent.ACTION_UP, 200f, 950f, 120)
      assertFalse(book.scroll.dragging)
      assertEquals(position, book.transform!!.readingPoint)
      assertEquals(page, book.activeIndex)
      report("phase=verified initialY=23000 cursor=20 pageIndex=$page unchanged=1")
    }
  }

  private fun NotebookSheet.size(w: Int, h: Int) {
    measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    layout(0, 0, w, h)
  }

  @Test fun s02ReturnToEightBandsOfALongStroke() = probe("S02", generate = false) {
    val index = InkIndex()
    val renderer = NotebookInkRenderer(index, cachePaths = true)
    val line = PenStroke(id = "line", brush = Brush.FOUNTAIN, width = 4f, points = InkPoints.Builder(5_121).apply {
      for (i in 0..5_120) add(16f, i * 3f, i, .5f)
    }.buildOwned())
    val strokes = listOf(line)
    val returns = ColdDrawStats()
    val target = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(target)
      repeat(32) { i ->
        val matrix = Matrix().apply { setTranslate(0f, -700f - (i % 8) * 1536f) }
        index.stats = if (i < 8) null else returns
        target.eraseColor(0)
        renderer.drawSnapshot(canvas, strokes, matrix, false)
        assertTrue((12..20).any { (target.getPixel(it, 48) ushr 24) > 0 })
      }
      assertEquals(0, returns.evictions)
      assertEquals(24, returns.hits)
      assertEquals(0, returns.longBuilds)
      assertEquals(8, renderer.geometryBuilds)
      report("phase=verified hits=24 longBuilds=0 evictions=0")
    } finally { target.recycle() }
  }
}
