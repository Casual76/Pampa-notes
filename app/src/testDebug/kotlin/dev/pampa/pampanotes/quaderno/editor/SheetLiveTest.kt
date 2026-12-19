package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.time.Duration
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** N1 · Scrittura e selezione dal vivo, sul foglio vero attaccato a una finestra. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SheetLiveTest {
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val sheet = NotebookSheet(context)
  private val edits = mutableListOf<NotePage>()
  private val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup()
  // Robolectric 4.17 can retain the sampled coordinates of a recycled VelocityTracker
  // after clear(). Keep each synthetic gesture sequence outside the preceding time window.
  private companion object {
    val nextStart = java.util.concurrent.atomic.AtomicLong(60_000L)
  }
  private var time = nextStart.getAndAdd(60_000L)
  private var down = 0L
  private val lasso = NotebookTools(selected = EditorTool.LASSO, lassoPartial = false, writingGuide = false)

  init {
    sheet.onChange = { edits.add(it) }
  }

  @Before fun setupClipboard() {
    resetFileProviderCache()
  }

  @After fun close() {
    activity.pause().stop().destroy()
    InkClipboard.clear(context)
    val deadline = System.currentTimeMillis() + 5_000
    while (!InkClipboard.idle && System.currentTimeMillis() < deadline) Thread.sleep(5)
    resetFileProviderCache()
  }

  private fun resetFileProviderCache() {
    // Robolectric crea un nuovo cacheDir per ogni test, ma FileProvider.sCache resta statico nel sandbox.
    runCatching {
      val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
      cache.isAccessible = true
      (cache.get(null) as? MutableMap<*, *>)?.clear()
    }
  }

  private fun open(page: NotePage, tools: NotebookTools = lasso) {
    sheet.wet.surfaceFactory = { _, _ -> null }
    activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
      addView(sheet, android.widget.FrameLayout.LayoutParams(1080, 780))
    })
    idle(0)
    sheet.bind(page, tools, dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  private fun send(action: Int, x: Float, y: Float, step: Long = 8, finger: Boolean = false) {
    time += step
    if (action == MotionEvent.ACTION_DOWN) down = time
    val props = MotionEvent.PointerProperties().apply {
      id = 2
      toolType = if (finger) MotionEvent.TOOL_TYPE_FINGER else MotionEvent.TOOL_TYPE_STYLUS
    }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = x
      this.y = y
      pressure = .5f
    }
    val event = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
      if (finger) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun drag(from: ScreenPoint, to: ScreenPoint, steps: Int = 10, finger: Boolean = false) {
    send(MotionEvent.ACTION_DOWN, from.x.toFloat(), from.y.toFloat(), finger = finger)
    for (i in 1..steps) {
      send(MotionEvent.ACTION_MOVE, (from.x + (to.x - from.x) * i / steps).toFloat(),
        (from.y + (to.y - from.y) * i / steps).toFloat(), finger = finger)
    }
    send(MotionEvent.ACTION_UP, to.x.toFloat(), to.y.toFloat(), finger = finger)
  }

  private fun stroke(id: String, x: Float, y: Float, length: Float = 12f, width: Float = 4f) =
    PenStroke(id, Brush.MONOLINE, Color.BLACK, width, InkPoints.Builder().apply {
      add(x, y, 0, .5f)
      add(x + length, y, 20, .5f)
    }.build())

  private fun select(left: Float, top: Float, right: Float, bottom: Float) {
    send(MotionEvent.ACTION_DOWN, left, top)
    send(MotionEvent.ACTION_MOVE, right, top)
    send(MotionEvent.ACTION_MOVE, right, bottom)
    send(MotionEvent.ACTION_MOVE, left, bottom)
    send(MotionEvent.ACTION_UP, left, bottom)
  }

  private fun dark(pixels: Bitmap, x: Int, y: Int) = Color.red(pixels.getPixel(x, y)) < 100

  // 1 · Il contenuto segue il dito a ogni fotogramma, senza ricostruire geometrie e senza salti al sollevamento.
  @Test fun aStationaryPenMoveCanLeaveTheSheetAloneUntilTheNextSampleOrTheFinalLift() {
    open(NotePage(), NotebookTools(shapes = false, writingGuide = false))
    val shadow = shadowOf(sheet)
    send(MotionEvent.ACTION_DOWN, 120f, 160f)
    send(MotionEvent.ACTION_MOVE, 155f, 180f)
    shadow.clearWasInvalidated()
    repeat(8) { send(MotionEvent.ACTION_MOVE, 155f, 180f) }
    assertFalse(shadow.wasInvalidated())
    send(MotionEvent.ACTION_MOVE, 155f, 181f)
    assertTrue(shadow.wasInvalidated())
    shadow.clearWasInvalidated()
    send(MotionEvent.ACTION_UP, 155f, 181f)
    assertTrue(shadow.wasInvalidated())
    assertEquals(3, edits.single().strokes.single().points.size)
  }

  @Test fun panningAgainstTheTopDoesNotRedrawButAnActualPanStillMovesTheSheet() {
    open(NotePage(height = 3000f), NotebookTools(drawWithFinger = false))
    val top = sheet.transform!!
    val shadow = shadowOf(sheet)
    send(MotionEvent.ACTION_DOWN, 120f, 260f, finger = true)
    shadow.clearWasInvalidated()
    send(MotionEvent.ACTION_MOVE, 120f, 320f, finger = true)
    assertSame(top, sheet.transform)
    assertFalse(shadow.wasInvalidated())
    send(MotionEvent.ACTION_MOVE, 120f, 160f, finger = true)
    assertTrue(shadow.wasInvalidated())
    assertTrue(sheet.transform!!.origin.y < top.origin.y)
    send(MotionEvent.ACTION_UP, 120f, 160f, finger = true)
    assertTrue(edits.isEmpty())
  }

  @Test fun aBlockedPanCanStillReactivateThePageUnderTheViewportCentre() {
    val tools = NotebookTools(shapes = false, drawWithFinger = false)
    open(NotePage(), tools)
    sheet.bind(listOf(NotePage(height = 500f), NotePage(height = 1100f)), 0, tools, false, true)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    send(MotionEvent.ACTION_DOWN, 240f, 640f)
    send(MotionEvent.ACTION_UP, 240f, 640f)
    assertEquals(1, sheet.activeIndex)
    val switched = mutableListOf<Int>()
    sheet.onActivePage = { switched.add(it) }
    send(MotionEvent.ACTION_DOWN, 200f, 200f, finger = true)
    send(MotionEvent.ACTION_MOVE, 200f, 260f, finger = true)
    send(MotionEvent.ACTION_UP, 200f, 260f, finger = true)
    idle(400)
    assertEquals(0, sheet.activeIndex)
    assertEquals(listOf(0), switched)
  }

  @Test fun noStationaryRedrawAfterLeavingAStraightenedShapeOnTheSheet() {
    open(NotePage(), NotebookTools(shapes = true, writingGuide = false))
    send(MotionEvent.ACTION_DOWN, 100f, 300f)
    for (i in 1..30) send(MotionEvent.ACTION_MOVE, 100f + 20 * i, if (i == 30) 300f else 306f)
    idle(560)
    assertEquals(300f, sheet.liveStroke!!.points.y(5), .01f)
    send(MotionEvent.ACTION_MOVE, 710f, 340f)
    val shadow = shadowOf(sheet)
    shadow.clearWasInvalidated()
    repeat(8) { send(MotionEvent.ACTION_MOVE, 710f, 340f) }
    assertFalse(shadow.wasInvalidated())
    send(MotionEvent.ACTION_UP, 710f, 340f)
    assertEquals(306f, edits.single().strokes.single().points.y(5), .01f)
  }

  @Test fun twoHundredSelectedStrokesFollowTheRectangleEveryFrameAndDoNotJumpOnLift() {
    val strokes = List(200) { stroke("s$it", 100f + (it % 20) * 20f, 100f + (it / 20) * 20f) }
    open(NotePage(strokes = strokes))
    select(80f, 80f, 520f, 320f)
    assertEquals(200, sheet.selectedObjects()?.first?.size)
    val frame = Bitmap.createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(frame)
    sheet.draw(canvas)
    val builds = sheet.inkGeometryBuilds
    val start = requireNotNull(sheet.selectionOutline())
    send(MotionEvent.ACTION_DOWN, 300f, 200f)
    val work = LongArray(20)
    for (step in 1..20) {
      send(MotionEvent.ACTION_MOVE, 300f + step * 10f, 200f + step * 5f)
      frame.eraseColor(0)
      val began = System.nanoTime()
      sheet.draw(canvas)
      work[step - 1] = System.nanoTime() - began
      val outline = requireNotNull(sheet.selectionOutline())
      // Nello stesso fotogramma rettangolo e contenuto sono spostati della stessa misura.
      assertEquals(start.left + step * 10f, outline.left, .5f)
      assertEquals(start.top + step * 5f, outline.top, .5f)
      assertTrue("fotogramma $step", dark(frame, 106 + step * 10, 100 + step * 5))
      assertEquals(sheet.inkGeometryBuilds, builds)
    }
    assertFalse(dark(frame, 106, 100))
    assertTrue(edits.isEmpty())
    work.sort()
    println("N1 lazo: 200 tratti, disegno del foglio per fotogramma p50=%.2f max=%.2f ms (JVM, Robolectric)"
      .format(work[10] / 1e6, work[19] / 1e6))
    val moving = frame.copy(Bitmap.Config.ARGB_8888, false)
    send(MotionEvent.ACTION_UP, 500f, 300f)
    assertEquals(1, edits.size)
    assertEquals(300f, sheet.page.strokes.first().points.x(0), 0f)
    frame.eraseColor(0)
    sheet.draw(canvas)
    var differing = 0
    for (y in 150 until 500) for (x in 250 until 800) {
      if (abs(Color.red(frame.getPixel(x, y)) - Color.red(moving.getPixel(x, y))) > 96) differing++
    }
    assertTrue("pixel diversi al sollevamento: $differing", differing <= 40)
  }

  // 2 · Maniglie: un angolo scala tenendo le proporzioni attorno all'angolo opposto, in un passo solo.
  @Test fun aCornerHandleScalesAboutTheOppositeCornerInOneStep() {
    val a = stroke("a", 200f, 200f, 100f)
    val b = stroke("b", 200f, 300f, 100f)
    open(NotePage(strokes = listOf(a, b)))
    select(150f, 150f, 350f, 350f)
    val before = sheet.page
    val (ids, area) = requireNotNull(sheet.selectedObjects())
    val corner = requireNotNull(sheet.gripCenter(Grip.BOTTOM_RIGHT))
    // Il tocco vale anche a una ventina di dp dal centro della maniglia.
    assertEquals(Grip.BOTTOM_RIGHT, sheet.gripAt(ScreenPoint(corner.x + 16, corner.y + 16)))
    val topLeft = requireNotNull(sheet.transform).toScreen(SheetPoint(area.left.toDouble(), area.top.toDouble()))
    drag(corner, ScreenPoint(2 * corner.x - topLeft.x, 2 * corner.y - topLeft.y))
    assertEquals(1, edits.size)
    val expected = requireNotNull(SelectionEdits.transformAround(before, ids, 2f, 0f, area.left.toDouble(), area.top.toDouble()))
    for ((got, want) in sheet.page.strokes.zip(expected.strokes)) {
      assertEquals(want.points.x(1), got.points.x(1), 1f)
      assertEquals(want.points.y(1), got.points.y(1), 1f)
      assertEquals(want.width, got.width, .05f)
    }
  }

  @Test fun theRotateHandleTurnsAndASideHandleStretchesOneAxis() {
    val diagonal = PenStroke("d", Brush.MONOLINE, Color.BLACK, 4f, InkPoints.Builder().apply {
      add(200f, 200f, 0, .5f)
      add(400f, 400f, 20, .5f)
    }.build())
    open(NotePage(strokes = listOf(diagonal)))
    select(150f, 150f, 450f, 450f)
    val (_, area) = requireNotNull(sheet.selectedObjects())
    val center = requireNotNull(sheet.transform).toScreen(SheetPoint(area.centerX().toDouble(), area.centerY().toDouble()))
    val rotate = requireNotNull(sheet.gripCenter(Grip.ROTATE))
    assertTrue(rotate.y < area.top)
    val radius = hypot(rotate.x - center.x, rotate.y - center.y)
    drag(rotate, ScreenPoint(center.x + radius, center.y))
    assertEquals(1, edits.size)
    // Un quarto di giro in senso orario attorno al centro.
    val turned = sheet.page.strokes.single()
    assertEquals(400f, turned.points.x(0), 1.5f)
    assertEquals(200f, turned.points.y(0), 1.5f)
    assertEquals(200f, turned.points.x(1), 1.5f)
    assertEquals(400f, turned.points.y(1), 1.5f)
    select(150f, 150f, 450f, 450f)
    val (_, frame) = requireNotNull(sheet.selectedObjects())
    val right = requireNotNull(sheet.gripCenter(Grip.RIGHT))
    drag(right, ScreenPoint(right.x + frame.width(), right.y))
    assertEquals(2, edits.size)
    // Il lato destro allunga solo in orizzontale, attorno al lato sinistro.
    val stretched = sheet.page.strokes.single()
    assertEquals(frame.left + 2 * (turned.points.x(0) - frame.left), stretched.points.x(0), 1.5f)
    assertEquals(turned.points.y(0), stretched.points.y(0), .5f)
    assertEquals(turned.points.y(1), stretched.points.y(1), .5f)
  }

  @Test fun thePenOutsideTheHandlesEndsTheSelectionAndTalkBackCanScaleIt() {
    open(NotePage(strokes = listOf(stroke("a", 200f, 200f, 100f))))
    select(150f, 150f, 350f, 250f)
    assertNotNull(sheet.selectedObjects())
    val info = AccessibilityNodeInfo.obtain()
    sheet.onInitializeAccessibilityNodeInfo(info)
    val enlarge = info.actionList.single { it.label?.toString() == context.getString(dev.pampa.pampanotes.R.string.qn_selection_enlarge) }
    assertTrue(sheet.performAccessibilityAction(enlarge.id, null))
    assertEquals(1, edits.size)
    assertEquals(4.4f, sheet.page.strokes.single().width, .01f)
    send(MotionEvent.ACTION_DOWN, 900f, 600f)
    send(MotionEvent.ACTION_UP, 900f, 600f)
    assertNull(sheet.selectedObjects())
  }

  // 3 · Copia e incolla fra note, con la versione immagine negli appunti di sistema.
  @Test fun copyingASelectionFillsTheAppClipboardAndAnImageForOtherApps() {
    val a = stroke("a", 200f, 200f, 100f).copy(storedAttributes = listOf("x-futuro" to "1"))
    open(NotePage(strokes = listOf(a, stroke("b", 600f, 600f))))
    select(150f, 150f, 350f, 250f)
    assertTrue(sheet.copySelection(cut = false))
    val entry = requireNotNull(InkClipboard.entry)
    assertEquals(listOf(a.storedAttributes), entry.content.strokes.map { it.storedAttributes })
    val deadline = System.currentTimeMillis() + 10_000
    while (!InkClipboard.idle) {
      assertTrue("in attesa degli appunti di sistema", System.currentTimeMillis() < deadline)
      Thread.sleep(5)
      idle(5)
    }
    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
    assertEquals("image/png", clip?.description?.getMimeType(0))
    assertTrue(sheet.copySelection(cut = true))
    assertEquals(listOf("b"), sheet.page.strokes.map { it.id })
  }

  // 4 · Inerzia, barra di scorrimento, rotellina e Pag↓.
  @Test fun aFingerFlingOverTwentyScreensKeepsGoingAndSlowsDown() {
    open(NotePage(height = 780f * 20), NotebookTools(writingGuide = false))
    val y0 = requireNotNull(sheet.transform).origin.y
    for (i in 0..6) send(if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, 500f, 700f - i * 60f,
      step = 10, finger = true)
    send(MotionEvent.ACTION_UP, 500f, 340f, step = 10, finger = true)
    val atLift = requireNotNull(sheet.transform).origin.y
    val steps = mutableListOf<Double>()
    var previous = atLift
    repeat(40) {
      idle(16)
      val now = requireNotNull(sheet.transform).origin.y
      steps += previous - now
      previous = now
    }
    assertTrue("dopo il sollevamento ha continuato: ${atLift - previous}", atLift - previous > 300)
    assertTrue(steps.first() > steps[20])
    idle(5000)
    val stopped = requireNotNull(sheet.transform).origin.y
    idle(200)
    assertEquals(stopped, requireNotNull(sheet.transform).origin.y, 0.0)
    assertTrue(y0 > stopped)
  }

  @Test fun theScrollbarTakesYouToTheBottomInOneDragAndKeysAndWheelScroll() {
    open(NotePage(height = 780f * 20), NotebookTools(writingGuide = false))
    sheet.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_PAGE_DOWN))
    val afterPage = requireNotNull(sheet.transform).origin.y
    assertTrue(afterPage < -500)
    val thumb = requireNotNull(sheet.scroll.thumb())
    assertTrue(thumb.width() >= 48f && thumb.height() >= 48f)
    drag(ScreenPoint(thumb.centerX().toDouble(), thumb.centerY().toDouble()), ScreenPoint(thumb.centerX().toDouble(), 779.0),
      finger = true)
    val view = requireNotNull(sheet.transform)
    assertEquals(780.0, view.origin.y + view.sheetHeight * view.scale, 2.0)
    val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
    val coords = MotionEvent.PointerCoords().apply { x = 500f; y = 400f; setAxisValue(MotionEvent.AXIS_VSCROLL, 3f) }
    val scroll = MotionEvent.obtain(time, time, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords), 0, 0,
      1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    try { assertTrue(sheet.dispatchGenericMotionEvent(scroll)) } finally { scroll.recycle() }
    assertTrue(requireNotNull(sheet.transform).origin.y > view.origin.y)
    assertTrue(sheet.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
  }

  // 5 · La spunta con un tocco in ogni strumento; un tratto che parte da lì disegna.
  @Test fun aTapTicksTheCheckboxWithEveryToolAndAStrokeStillDraws() {
    val style = ParagraphStyle(list = ParagraphList.CHECKLIST)
    val text = PageText("Latte\nPane", paragraphs = listOf(ParagraphSpan(0, style), ParagraphSpan(6, style)))
    open(NotePage(text = text), NotebookTools(writingGuide = false))
    val layout = requireNotNull(sheet.editor.layout)
    val x = NotebookTextView.MARGIN + layout.getPrimaryHorizontal(0) - 21
    val y = NotebookTextView.MARGIN + layout.getLineBaseline(0).toFloat()
    assertEquals(0, sheet.editor.checkboxAt(SheetPoint(x.toDouble(), y.toDouble())))
    fun checked() = sheet.page.text.paragraphs.first().style.checked
    for ((index, tool) in listOf(EditorTool.PEN, EditorTool.HIGHLIGHTER, EditorTool.ERASER, EditorTool.LASSO).withIndex()) {
      sheet.bind(sheet.page, NotebookTools(selected = tool, writingGuide = false), dark = false, paginated = false)
      send(MotionEvent.ACTION_DOWN, x, y)
      send(MotionEvent.ACTION_MOVE, x + 2, y + 1)
      send(MotionEvent.ACTION_UP, x + 2, y + 1)
      assertEquals("$tool", index % 2 == 0, checked())
      assertTrue(sheet.page.strokes.isEmpty())
    }
    sheet.bind(sheet.page, NotebookTools(writingGuide = false, pen = PenPreset(Brush.MONOLINE, Color.BLACK, 3f)),
      dark = false, paginated = false)
    drag(ScreenPoint(x.toDouble(), y.toDouble()), ScreenPoint(x + 200.0, y + 40.0))
    assertEquals(1, sheet.page.strokes.size)
    assertFalse(checked())
  }
}
