package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** D41 (gomma mentre passa) e D43 (zoom al 75% con il contorno) sul foglio vero. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetInputTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private val edits = mutableListOf<NotePage>()
  private val line = PenStroke("line", Brush.MONOLINE, width = 6f, points = InkPoints.Builder().apply {
    for (i in 0..60) add(200f + i * 10f, 315f, i * 8, 0.5f)
  }.build())

  init {
    sheet.onChange = { edits.add(it) }
  }

  private fun open(page: NotePage, tools: NotebookTools) {
    sheet.bind(page, tools, dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun send(action: Int, x: Float, y: Float, time: Long) {
    val props = MotionEvent.PointerProperties().apply {
      id = 4
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = x
      this.y = y
      pressure = .6f
    }
    val event = MotionEvent.obtain(100, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
      InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun pixels(): Bitmap = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888).also { sheet.draw(Canvas(it)) }

  @Test fun d41_theEraserRemovesInkWhileItMovesAndTheGestureIsOneEdit() {
    val page = NotePage(strokes = listOf(line))
    open(page, NotebookTools(selected = EditorTool.ERASER, wholeStroke = false, eraserRadius = 12f))
    assertEquals(Color.BLACK, pixels().getPixel(500, 315) or 0xff000000.toInt())
    send(MotionEvent.ACTION_DOWN, 500f, 250f, 110)
    send(MotionEvent.ACTION_MOVE, 500f, 380f, 130)
    // Prima del sollevamento la carta è già pulita dove la gomma è passata, il resto del tratto c'è.
    val during = pixels()
    assertEquals(Color.WHITE, during.getPixel(500, 315))
    assertEquals(Color.BLACK, during.getPixel(300, 315) or 0xff000000.toInt())
    assertEquals(2, sheet.displayedStrokes().size)
    assertTrue(edits.isEmpty())
    assertSame(page, sheet.page)
    send(MotionEvent.ACTION_MOVE, 700f, 380f, 150)
    send(MotionEvent.ACTION_MOVE, 700f, 250f, 170)
    send(MotionEvent.ACTION_UP, 700f, 250f, 190)
    // Un solo cambio per l'intero gesto, uguale a quello che si vedeva.
    assertEquals(1, edits.size)
    assertEquals(3, sheet.page.strokes.size)
    assertEquals("line", sheet.page.strokes.first().id)
    assertEquals(sheet.page.strokes, sheet.displayedStrokes())
    assertEquals(Color.WHITE, pixels().getPixel(700, 315))
  }

  @Test fun d41_aCancelledEraserGestureLeavesTheInkWhereItWas() {
    val page = NotePage(strokes = listOf(line))
    open(page, NotebookTools(selected = EditorTool.ERASER, wholeStroke = true))
    send(MotionEvent.ACTION_DOWN, 500f, 250f, 110)
    send(MotionEvent.ACTION_MOVE, 500f, 380f, 130)
    assertTrue(sheet.displayedStrokes().isEmpty())
    send(MotionEvent.ACTION_CANCEL, 500f, 380f, 140)
    assertTrue(edits.isEmpty())
    assertEquals(listOf(line), sheet.displayedStrokes())
    assertEquals(Color.BLACK, pixels().getPixel(500, 315) or 0xff000000.toInt())
  }

  @Test fun d43_atTheMinimumZoomTheSheetIsCentredOnTheSurroundAndInkStaysOnPaper() {
    open(NotePage(), NotebookTools())
    sheet.surround = 0xffd5d5d5.toInt()
    sheet.restore(SheetPoint(540.0, 400.0), zoom = 0.5)
    val view = requireNotNull(sheet.transform)
    assertEquals(0.75, view.zoom, 0.0)
    assertEquals(135.0, view.origin.x, 1e-9)
    val shown = pixels()
    assertEquals(0xffd5d5d5.toInt(), shown.getPixel(60, 400))
    assertEquals(0xffd5d5d5.toInt(), shown.getPixel(1020, 400))
    assertEquals(Color.WHITE, shown.getPixel(540, 400))
    // Una punta che parte dal grigio non scrive.
    send(MotionEvent.ACTION_DOWN, 60f, 400f, 110)
    send(MotionEvent.ACTION_MOVE, 300f, 420f, 130)
    send(MotionEvent.ACTION_UP, 300f, 420f, 150)
    assertTrue(edits.isEmpty())
    // Un tratto che esce dal foglio resta sul bordo della carta.
    send(MotionEvent.ACTION_DOWN, 540f, 400f, 210)
    send(MotionEvent.ACTION_MOVE, 900f, 410f, 230)
    send(MotionEvent.ACTION_MOVE, 1070f, 420f, 250)
    send(MotionEvent.ACTION_UP, 1070f, 420f, 270)
    val stroke = sheet.page.strokes.single()
    assertTrue((0 until stroke.points.size).all { stroke.points.x(it) <= sheet.page.width })
    assertEquals(sheet.page.width, stroke.points.x(stroke.points.size - 1), 0f)
  }
}
