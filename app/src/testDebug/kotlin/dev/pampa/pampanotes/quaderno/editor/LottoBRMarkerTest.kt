package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto BR · The highlighter under the pen has the colors it will have when it is lifted. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
class LottoBRMarkerTest {
  private val sheet = NotebookSheet(ApplicationProvider.getApplicationContext<Application>())
  private var now = 1_000L

  private fun line(id: String, brush: Brush, color: Int, width: Float, y: Float) = PenStroke(id, brush, color, width,
    InkPoints.Builder().apply { for (i in 0..20) add(200f + i * 20f, y, i * 5, .5f) }.build())

  private fun send(action: Int, x: Float, y: Float) {
    now += 10
    val props = MotionEvent.PointerProperties().apply { id = 4; toolType = MotionEvent.TOOL_TYPE_STYLUS }
    val coords = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = .6f }
    val event = MotionEvent.obtain(1_000, now, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
      InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun shown() = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888).also { sheet.draw(Canvas(it)) }

  @Test fun twoHighlightersCrossTheSameWayBeforeAndAfterTheLift() {
    val blue = 0x8000A0FF.toInt()
    val page = NotePage(strokes = listOf(line("evidenziato", Brush.HIGHLIGHTER, blue, 40f, 300f),
      line("scritto", Brush.MONOLINE, Color.BLACK, 20f, 420f)))
    sheet.wet.surfaceFactory = { _, _ -> null }
    sheet.bind(page, NotebookTools(selected = EditorTool.HIGHLIGHTER, writingGuide = false, shapes = false), dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    val alone = shown().getPixel(400, 300)
    send(MotionEvent.ACTION_DOWN, 400f, 200f)
    for (y in 220..500 step 20) send(MotionEvent.ACTION_MOVE, 400f, y.toFloat())
    val writing = shown()
    send(MotionEvent.ACTION_UP, 400f, 500f)
    val lifted = shown()
    assertEquals(3, sheet.page.strokes.size)
    assertNotEquals("they do cross", alone, writing.getPixel(400, 300))
    for (y in listOf(260, 300, 420)) assertEquals("at $y", lifted.getPixel(400, y), writing.getPixel(400, y))
    assertEquals("the ink stays above", Color.BLACK, writing.getPixel(400, 420))
  }
}
