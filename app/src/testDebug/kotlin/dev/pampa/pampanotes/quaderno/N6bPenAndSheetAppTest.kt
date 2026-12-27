package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.ToolPreferences
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** N6b / D49 / U02 · Prove sul foglio vero Android/Robolectric e sulle preferenze persistenti. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class N6bPenAndSheetAppTest {
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup()
  private val sheet = NotebookSheet(context)
  private var time = 5000L

  @After fun tearDown() {
    activity.pause().stop().destroy()
  }

  private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  private fun mount(
    pages: List<NotePage>,
    index: Int = 0,
    tools: NotebookTools = NotebookTools(selected = EditorTool.PEN, writingGuide = false),
    dark: Boolean = false,
    paginated: Boolean = pages.size > 1,
    horizontalPaging: Boolean = false,
  ) {
    sheet.wet.surfaceFactory = { _, _ -> null }
    if (sheet.parent == null) {
      activity.get().setContentView(android.widget.FrameLayout(activity.get()).apply {
        addView(sheet, android.widget.FrameLayout.LayoutParams(1080, 780))
      })
      idle(0)
    }
    sheet.bind(pages, index, tools, dark, paginated, horizontalPaging)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
  }

  private fun fingerEvent(
    action: Int,
    downTime: Long,
    eventTime: Long,
    coords: List<Pair<Float, Float>>,
    ids: List<Int> = coords.indices.toList(),
    toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
  ): MotionEvent {
    val props = Array(coords.size) { i ->
      MotionEvent.PointerProperties().apply {
        id = ids[i]
        this.toolType = toolType
      }
    }
    val pts = Array(coords.size) { i ->
      MotionEvent.PointerCoords().apply {
        x = coords[i].first
        y = coords[i].second
        pressure = 0.5f
      }
    }
    return MotionEvent.obtain(
      downTime, eventTime, action, coords.size, props, pts,
      0, 0, 1f, 1f, 0, 0,
      if (toolType == MotionEvent.TOOL_TYPE_FINGER) InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_STYLUS,
      0,
    )
  }

  // --- S Pen Hover Preview ---

  @Test fun stylusHoverUpdatesDrawsAndClearsOnExitOrTouch() {
    mount(listOf(NotePage()), tools = NotebookTools(selected = EditorTool.PEN, writingGuide = false))

    val enter = fingerEvent(MotionEvent.ACTION_HOVER_ENTER, time, time, listOf(300f to 250f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
    assertTrue(sheet.dispatchGenericMotionEvent(enter))
    enter.recycle()
    assertEquals(ScreenPoint(300.0, 250.0), sheet.currentHoverPoint)

    // Renderizza il foglio col cursore di hover attivo (sia penna sia gomma): nessuna eccezione e pixel disegnati.
    val bmp = createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    sheet.draw(Canvas(bmp))
    assertNotEquals("Il cursore hover penna deve essere disegnato sul foglio", Color.WHITE, bmp.getPixel(300, 250))
    bmp.recycle()

    val exit = fingerEvent(MotionEvent.ACTION_HOVER_EXIT, time, time + 16, listOf(300f to 250f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchGenericMotionEvent(exit)
    exit.recycle()
    assertNull(sheet.currentHoverPoint)

    // In sola lettura l'hover è ignorato.
    sheet.readingOnly = true
    val enterRead = fingerEvent(MotionEvent.ACTION_HOVER_ENTER, time, time + 32, listOf(300f to 250f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchGenericMotionEvent(enterRead)
    enterRead.recycle()
    assertNull(sheet.currentHoverPoint)
  }

  // --- 2-Finger Undo & 3-Finger Redo ---

  @Test fun twoFingerTapUndoesAndThreeFingerTapRedoesEvenWithDrawWithFinger() {
    var undos = 0
    var redos = 0
    var commits = 0
    sheet.onUndoGesture = { undos++ }
    sheet.onRedoGesture = { redos++ }
    sheet.onChange = { commits++ }
    mount(listOf(NotePage()), tools = NotebookTools(selected = EditorTool.PEN, drawWithFinger = true, writingGuide = false))

    // 2 dita -> Annulla (zero tratti salvati anche con drawWithFinger = true)
    val t0 = time
    val evs2 = listOf(
      fingerEvent(MotionEvent.ACTION_DOWN, t0, t0, listOf(200f to 300f)),
      fingerEvent(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, t0 + 15, listOf(200f to 300f, 340f to 310f)),
      fingerEvent(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, t0 + 80, listOf(200f to 300f, 340f to 310f)),
      fingerEvent(MotionEvent.ACTION_UP, t0, t0 + 95, listOf(200f to 300f)),
    )
    evs2.forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals(1, undos)
    assertEquals(0, redos)
    assertEquals(0, commits)

    // 3 dita -> Ripeti
    val t1 = t0 + 500
    val evs3 = listOf(
      fingerEvent(MotionEvent.ACTION_DOWN, t1, t1, listOf(200f to 300f)),
      fingerEvent(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 10, listOf(200f to 300f, 320f to 300f)),
      fingerEvent(MotionEvent.ACTION_POINTER_DOWN or (2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 20, listOf(200f to 300f, 320f to 300f, 440f to 300f)),
      fingerEvent(MotionEvent.ACTION_POINTER_UP or (2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 70, listOf(200f to 300f, 320f to 300f, 440f to 300f)),
      fingerEvent(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t1, t1 + 85, listOf(200f to 300f, 320f to 300f)),
      fingerEvent(MotionEvent.ACTION_UP, t1, t1 + 100, listOf(200f to 300f)),
    )
    evs3.forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals(1, undos)
    assertEquals(1, redos)

    // Se disabilitato da preferenza, non scatta.
    sheet.fingerTapUndo = false
    val t2 = t1 + 500
    val evsOff = listOf(
      fingerEvent(MotionEvent.ACTION_DOWN, t2, t2, listOf(200f to 300f)),
      fingerEvent(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t2, t2 + 15, listOf(200f to 300f, 340f to 310f)),
      fingerEvent(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t2, t2 + 80, listOf(200f to 300f, 340f to 310f)),
      fingerEvent(MotionEvent.ACTION_UP, t2, t2 + 95, listOf(200f to 300f)),
    )
    evsOff.forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals(1, undos)
  }

  // --- Double-tap Finger Zoom ---

  @Test fun doubleTapTogglesBetweenFitWidthAndZoomed() {
    mount(listOf(NotePage()), tools = NotebookTools(selected = EditorTool.PEN, drawWithFinger = false, writingGuide = false))
    assertEquals(1.0, sheet.transform!!.zoom, 0.01)

    fun tapAt(x: Float, y: Float, t: Long) {
      val d = fingerEvent(MotionEvent.ACTION_DOWN, t, t, listOf(x to y))
      val u = fingerEvent(MotionEvent.ACTION_UP, t, t + 40, listOf(x to y))
      sheet.dispatchTouchEvent(d); d.recycle()
      sheet.dispatchTouchEvent(u); u.recycle()
    }

    tapAt(400f, 300f, time)
    tapAt(402f, 301f, time + 120)
    assertEquals(1.75, sheet.transform!!.zoom, 0.05)

    // Secondo doppio tocco riporta a 1.0x
    tapAt(400f, 300f, time + 600)
    tapAt(400f, 300f, time + 720)
    assertEquals(1.0, sheet.transform!!.zoom, 0.02)
  }

  /** Lotto CM · The size which was chosen to write stays: two fingers, and two taps, only move the sheet. */
  @Test fun theZoomCanBeKept() {
    val tools = NotebookTools(selected = EditorTool.PEN, writingGuide = false)
    mount(listOf(NotePage(height = 6_000f)), tools = tools.copy(keepZoom = true))
    sheet.zoomStep(1.75)
    var said = 0
    sheet.onZoomKept = { said++ }
    val second = MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    val lifted = MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    fun spread(at: Long) = listOf(
      fingerEvent(MotionEvent.ACTION_DOWN, at, at, listOf(300f to 400f)),
      fingerEvent(second, at, at + 10, listOf(300f to 400f, 500f to 400f)),
      fingerEvent(MotionEvent.ACTION_MOVE, at, at + 40, listOf(250f to 300f, 550f to 300f)),
      fingerEvent(MotionEvent.ACTION_MOVE, at, at + 400, listOf(200f to 250f, 600f to 250f)),
      fingerEvent(lifted, at, at + 440, listOf(200f to 250f, 600f to 250f)),
      fingerEvent(MotionEvent.ACTION_UP, at, at + 460, listOf(200f to 250f)),
    ).forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    val before = sheet.visibleArea()!!
    spread(time)
    assertEquals(1.75, sheet.transform!!.zoom, .001)
    assertTrue("who asks for another size is told", said > 0)
    assertTrue("the sheet follows the fingers", sheet.visibleArea()!!.top > before.top + 20f)
    for (at in listOf(time + 1_000, time + 1_120)) for ((action, delay) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L)) {
      fingerEvent(action, at, at + delay, listOf(400f to 300f)).let { sheet.dispatchTouchEvent(it); it.recycle() }
    }
    assertEquals(1.75, sheet.transform!!.zoom, .001)
    // Two fingers which only carry the sheet, a little nearer to each other at the end.
    said = 0
    listOf(
      fingerEvent(MotionEvent.ACTION_DOWN, time + 1_500, time + 1_500, listOf(300f to 400f)),
      fingerEvent(second, time + 1_500, time + 1_510, listOf(300f to 400f, 500f to 400f)),
      fingerEvent(MotionEvent.ACTION_MOVE, time + 1_500, time + 1_540, listOf(310f to 300f, 500f to 300f)),
      fingerEvent(MotionEvent.ACTION_MOVE, time + 1_500, time + 1_700, listOf(320f to 200f, 495f to 200f)),
      fingerEvent(lifted, time + 1_500, time + 1_740, listOf(320f to 200f, 495f to 200f)),
      fingerEvent(MotionEvent.ACTION_UP, time + 1_500, time + 1_760, listOf(320f to 200f)),
    ).forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals(0, said)
    sheet.bind(sheet.pages, 0, tools, false, false)
    spread(time + 2_000)
    assertTrue(sheet.transform!!.zoom > 2.5)
    assertEquals("the zoom is free", 0, said)
  }

  // --- Straighten shape callback for "Ripristina tratto" ---

  @Test fun straightenedStrokeNotifiesOriginalAndSnappedStroke() {
    var notified: Triple<String, PenStroke, PenStroke>? = null
    sheet.onShapeStraightened = { pid, raw, straight -> notified = Triple(pid, raw, straight) }
    mount(listOf(NotePage(id = "p-shape")), tools = NotebookTools(selected = EditorTool.PEN, shapes = true, writingGuide = false))

    val t0 = time
    val pts = listOf(100f to 200f, 200f to 205f, 300f to 198f, 400f to 202f, 500f to 200f)
    val down = fingerEvent(MotionEvent.ACTION_DOWN, t0, t0, listOf(pts.first()), toolType = MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchTouchEvent(down); down.recycle()
    pts.drop(1).forEachIndexed { idx, p ->
      val m = fingerEvent(MotionEvent.ACTION_MOVE, t0, t0 + (idx + 1) * 16L, listOf(p), toolType = MotionEvent.TOOL_TYPE_STYLUS)
      sheet.dispatchTouchEvent(m); m.recycle()
    }
    // Tieni ferma la penna 550 ms per raddrizzare.
    idle(550)
    val up = fingerEvent(MotionEvent.ACTION_UP, t0, t0 + 620, listOf(pts.last()), toolType = MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchTouchEvent(up); up.recycle()

    val result = notified
    assertNotNull("Deve notificare tratto originale e raddrizzato", result)
    assertEquals("p-shape", result!!.first)
    assertEquals(result.second.id, result.third.id)
    assertNotEquals(result.second.points, result.third.points)
  }

  // --- Horizontal Book Paging (D49) ---

  @Test fun horizontalBookPagingRendersSinglePageAndFlipsOnSwipe() {
    val pages = listOf(NotePage(id = "p0"), NotePage(id = "p1"), NotePage(id = "p2"))
    var active = 1
    sheet.onActivePage = { active = it }
    mount(pages, index = 1, paginated = true, horizontalPaging = true)

    assertFalse(sheet.strip.continuous)
    assertEquals(1..1, sheet.visiblePageRange())
    assertEquals(listOf("p0", "p2"), sheet.prefetchPages().map { it.id })

    // Scorrimento verso sinistra -> pagina successiva (2)
    val t0 = time
    val d = fingerEvent(MotionEvent.ACTION_DOWN, t0, t0, listOf(800f to 350f))
    val m1 = fingerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 25, listOf(550f to 352f))
    val m2 = fingerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 50, listOf(300f to 354f))
    val u = fingerEvent(MotionEvent.ACTION_UP, t0, t0 + 70, listOf(220f to 355f))
    listOf(d, m1, m2, u).forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals(2, active)

    // Scorrimento verso destra -> pagina precedente (0)
    val t1 = t0 + 500
    active = 1
    val d2 = fingerEvent(MotionEvent.ACTION_DOWN, t1, t1, listOf(220f to 350f))
    val m3 = fingerEvent(MotionEvent.ACTION_MOVE, t1, t1 + 25, listOf(500f to 352f))
    val u2 = fingerEvent(MotionEvent.ACTION_UP, t1, t1 + 60, listOf(780f to 354f))
    listOf(d2, m3, u2).forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals(0, active)
  }

  // --- Left-Handed Mode (U02) ---

  @Test fun leftHandedModeMovesScrollbarLeftAndBiasesWheelPlacement() {
    val tall = NotePage(width = 1080f, height = 5000f)
    mount(listOf(tall), paginated = false)

    val rightThumb = sheet.scroll.thumb()!!
    assertEquals(1080f, rightThumb.right, 1f)

    sheet.leftHanded = true
    val leftThumb = sheet.scroll.thumb()!!
    assertEquals(0f, leftThumb.left, 1f)

    var wheel: WheelPlacement? = null
    sheet.onWheel = { wheel = it }
    sheet.showWheel()
    assertNotNull(wheel)
    assertTrue("In modalità mancini la ruota senza ancora si apre sul lato sinistro", wheel!!.center.x < 540.0)
  }

  // --- Paper Tint on Screen & PNG Output ---

  @Test fun paperTintRendersOnScreenAndLightOutput() {
    val cream = NotePage(id = "cream-1").withPaperTint(PaperTint.CREAM)
    mount(listOf(cream), dark = false, paginated = false)
    val lightBmp = createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    sheet.draw(Canvas(lightBmp))
    assertEquals(PaperTint.CREAM.lightArgb, lightBmp.getPixel(540, 390))
    lightBmp.recycle()

    mount(listOf(cream), dark = true, paginated = false)
    val darkBmp = createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    sheet.draw(Canvas(darkBmp))
    assertEquals(PaperTint.CREAM.darkArgb, darkBmp.getPixel(540, 390))
    darkBmp.recycle()

    // Anche nella condivisione PNG (sempre in chiaro) la tinta carta avorio è rispettata.
    val storeDir = File(context.cacheDir, "n6b-tint-store-${System.nanoTime()}").apply { mkdirs() }
    try {
      val store = NotebookStore(storeDir)
      val media = NotebookMedia(context, store)
      val printer = NotebookPrint(context, media)
      val doc = NotebookDocument(pages = listOf(cream))
      val png = ByteArrayOutputStream()
      runBlocking { printer.writePageImage(doc, 0, png) }
      val decoded = BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size())
      assertNotNull(decoded)
      assertEquals(PaperTint.CREAM.lightArgb, decoded.getPixel(decoded.width / 2, decoded.height / 2))
      decoded.recycle()
    } finally {
      storeDir.deleteRecursively()
    }
  }

  // --- Persisted Recent Colors & DevicePreferences ---

  @Test fun recentColorsAndDevicePreferencesPersistAcrossRestarts() {
    val prefs1 = ToolPreferences(context)
    val colors = listOf(
      0x80ff0000.toInt(), // normalizzato opaco
      0xff00aa44.toInt(),
      0xffff0000.toInt(), // duplicato dopo normalizzazione
      0xff112233.toInt(),
      0xff445566.toInt(),
      0xff778899.toInt(),
      0xffaa11bb.toInt(),
      0xffcc22dd.toInt(),
      0xffee33ff.toInt(),
      0xff998877.toInt(), // oltre limite 8
    )
    prefs1.saveRecentColors(colors)
    val loaded = ToolPreferences(context).recentColors()
    assertEquals(ToolPreferences.MAX_RECENT_COLORS, loaded.size)
    assertEquals(0xffff0000.toInt(), loaded.first())
    assertTrue(loaded.all { (it ushr 24) == 255 })

    val sp = context.getSharedPreferences("quaderno.n6b.device.test", Application.MODE_PRIVATE)
    sp.edit().clear().commit()
    val dev1 = DevicePreferences(sp)
    assertEquals(PageScrollMode.CONTINUOUS, dev1.pageScrollMode)
    assertTrue(dev1.fingerTapUndo)
    assertFalse(dev1.leftHanded)

    dev1.choosePageScrollMode(PageScrollMode.HORIZONTAL)
    dev1.chooseFingerTapUndo(false)
    dev1.chooseLeftHanded(true)

    val dev2 = DevicePreferences(sp)
    assertEquals(PageScrollMode.HORIZONTAL, dev2.pageScrollMode)
    assertFalse(dev2.fingerTapUndo)
    assertTrue(dev2.leftHanded)
  }

  // --- Regression tests from independent adversarial review ---

  @Test fun zoomedHorizontalPanReachingEdgeDoesNotFlipPage() {
    // HIGH #4: zoomed 1.75x on Page 1 away from right edge -> panning left to the right edge must NOT jump to Page 2.
    val pages = listOf(NotePage(id = "p0"), NotePage(id = "p1"), NotePage(id = "p2"))
    var active = 1
    sheet.onActivePage = { active = it }
    mount(pages, index = 1, paginated = true, horizontalPaging = true)
    // Zoom 1.75x anchored at left side so we are at left edge, far from right edge.
    sheet.display(sheet.transform!!.zoomBy(1.75, ScreenPoint(0.0, 390.0)), fromScroll = false)
    assertEquals(1.75, sheet.transform!!.zoom, 0.02)

    val t0 = time
    val d = fingerEvent(MotionEvent.ACTION_DOWN, t0, t0, listOf(900f to 350f))
    val m1 = fingerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 25, listOf(450f to 350f))
    val m2 = fingerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 50, listOf(100f to 350f))
    val u = fingerEvent(MotionEvent.ACTION_UP, t0, t0 + 70, listOf(50f to 350f))
    listOf(d, m1, m2, u).forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals("Il pan fino al bordo destro da pagina ingrandita non deve cambiare pagina", 1, active)
  }

  @Test fun staggeredTwoFingerTapDoesNotPanAndLeftHandedWheelRejectsOutsideViewport() {
    // HIGH #6: staggered finger lift with slight jitter within slop must undo without panning the sheet.
    var undos = 0
    sheet.onUndoGesture = { undos++ }
    mount(listOf(NotePage(width = 1080f, height = 3000f)), paginated = false)
    val originBefore = sheet.transform!!.origin
    val t0 = time
    val evs = listOf(
      fingerEvent(MotionEvent.ACTION_DOWN, t0, t0, listOf(300f to 300f)),
      fingerEvent(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, t0 + 10, listOf(300f to 300f, 450f to 310f)),
      fingerEvent(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), t0, t0 + 60, listOf(300f to 300f, 450f to 310f)),
      fingerEvent(MotionEvent.ACTION_MOVE, t0, t0 + 70, listOf(303f to 304f)),
      fingerEvent(MotionEvent.ACTION_UP, t0, t0 + 80, listOf(303f to 304f)),
    )
    evs.forEach { sheet.dispatchTouchEvent(it); it.recycle() }
    assertEquals(1, undos)
    assertEquals("Il tocco a 2 dita non deve spostare la vista", originBefore, sheet.transform!!.origin)

    // MEDIUM #12: left-handed showWheel(at) outside viewport must be rejected.
    sheet.leftHanded = true
    var wheel: WheelPlacement? = null
    sheet.onWheel = { wheel = it }
    sheet.showWheel(ScreenPoint(-40.0, 200.0))
    assertNull(wheel)
  }

  @Test fun hoverClearsOnTextTouchAndDoesNotPaintOutsideSheetAtMinZoom() {
    // MEDIUM #7: hover clears on ACTION_DOWN even in TEXT mode; hover outside sheet at 75% zoom does not paint pen dot.
    mount(listOf(NotePage()), tools = NotebookTools(selected = EditorTool.TEXT, writingGuide = false))
    val hover = fingerEvent(MotionEvent.ACTION_HOVER_ENTER, time, time, listOf(400f to 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchGenericMotionEvent(hover); hover.recycle()
    assertNotNull(sheet.currentHoverPoint)

    val down = fingerEvent(MotionEvent.ACTION_DOWN, time + 20, time + 20, listOf(400f to 300f))
    sheet.dispatchTouchEvent(down); down.recycle()
    val up = fingerEvent(MotionEvent.ACTION_UP, time + 20, time + 40, listOf(400f to 300f))
    sheet.dispatchTouchEvent(up); up.recycle()
    assertNull("L'hover deve sparire subito al tocco anche in modalità testo", sheet.currentHoverPoint)

    // 75% zoom: surround gray sits at x=10 (left of paper); PEN hover at x=10 must not draw over surround.
    mount(listOf(NotePage()), tools = NotebookTools(selected = EditorTool.PEN, writingGuide = false))
    sheet.surround = Color.GRAY
    sheet.display(sheet.transform!!.zoomBy(0.75, ScreenPoint(540.0, 390.0)), fromScroll = false)
    val hoverOut = fingerEvent(MotionEvent.ACTION_HOVER_ENTER, time + 100, time + 100, listOf(10f to 300f), toolType = MotionEvent.TOOL_TYPE_STYLUS)
    sheet.dispatchGenericMotionEvent(hoverOut); hoverOut.recycle()
    val bmp = createBitmap(1080, 780, Bitmap.Config.ARGB_8888)
    sheet.draw(Canvas(bmp))
    assertEquals(Color.GRAY, bmp.getPixel(10, 300))
    bmp.recycle()
  }
}
