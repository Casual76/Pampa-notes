package dev.pampa.pampanotes.quaderno.editor

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.io.File
import java.time.Duration
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** N2b (D49) sulla JVM: scorrimento continuo fra pagine e PDF, caricamento limitato, scrittura e selezione per pagina. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h1400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContinuousPagesTest {
  @get:Rule val folder = TemporaryFolder()
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private val activity = Robolectric.buildActivity(Activity::class.java).setup()
  private var time = 1000L
  private var down = 0L

  @After fun close() {
    activity.pause().stop().destroy()
  }

  private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  private fun attach(
    pages: List<NotePage>,
    index: Int = 0,
    tools: NotebookTools = NotebookTools(pen = PenPreset(Brush.MONOLINE, Color.BLACK, 6f), writingGuide = false),
    dark: Boolean = false,
    width: Int = 1080,
    height: Int = 1400,
    onCreate: (NotebookSheet) -> Unit = {},
  ): NotebookSheet {
    val sheet = NotebookSheet(context)
    onCreate(sheet)
    activity.get().setContentView(FrameLayout(activity.get()).apply {
      addView(sheet, FrameLayout.LayoutParams(width, height))
    })
    idle(0)
    sheet.bind(pages, index, tools, dark = dark, paginated = true)
    sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, width, height)
    return sheet
  }

  private fun send(
    sheet: NotebookSheet,
    action: Int,
    x: Float,
    y: Float,
    toolType: Int = MotionEvent.TOOL_TYPE_FINGER,
    step: Long = 12L,
  ) {
    time += step
    if (action == MotionEvent.ACTION_DOWN) down = time
    val props = MotionEvent.PointerProperties().apply {
      id = 1
      this.toolType = toolType
    }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = x
      this.y = y
      pressure = if (toolType == MotionEvent.TOOL_TYPE_STYLUS) .6f else 1f
    }
    val source = if (toolType == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
    val event = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0, source, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  @Test fun sixtyPagePdfBookScrollsContinuouslyThroughFlingAndScrollbarWithoutStoppingAtBoundaries() {
    val pages = List(60) { NotePage(id = "pdf-$it", width = 595f, height = 842f) }
    val activeHistory = mutableListOf<Int>()
    val sheet = attach(pages) { it.onActivePage = { idx -> activeHistory += idx } }
    assertTrue(sheet.strip.continuous)
    assertEquals(0, sheet.activeIndex)

    // Fast upward finger fling starts on page 0 and crosses multiple page boundaries after lift.
    send(sheet, MotionEvent.ACTION_DOWN, 540f, 1000f)
    for (i in 1..6) send(sheet, MotionEvent.ACTION_MOVE, 540f, 1000f - i * 100f, step = 10L)
    send(sheet, MotionEvent.ACTION_UP, 540f, 400f, step = 10L)
    assertTrue("Il lancio deve partire", sheet.scroll.moving)
    val yAtLift = requireNotNull(sheet.transform).origin.y
    val pageAtLift = sheet.activeIndex
    assertEquals("Al sollevamento siamo ancora su pagina 1", 0, pageAtLift)
    idle(3000)
    val yAfter = requireNotNull(sheet.transform).origin.y
    assertTrue("Il lancio deve proseguire ben oltre il sollevamento (lift=$yAtLift, after=$yAfter)", yAtLift - yAfter > 2000.0)
    assertTrue("Il lancio deve attraversare più confini di pagina senza fermarsi (active=${sheet.activeIndex}, history=$activeHistory)",
      sheet.activeIndex >= 2 && activeHistory.size >= 2)
    assertFalse("A fine frenata il lancio si ferma", sheet.scroll.moving)

    // Drag scrollbar all the way to the bottom -> reaches page 60 (index 59) in one gesture.
    val thumb = requireNotNull(sheet.scroll.thumb())
    val barX = thumb.centerX()
    send(sheet, MotionEvent.ACTION_DOWN, barX, thumb.centerY())
    send(sheet, MotionEvent.ACTION_MOVE, barX, 1390f)
    send(sheet, MotionEvent.ACTION_UP, barX, 1390f)
    assertEquals(59, sheet.activeIndex)

    // Jump straight back to page 1 (as tapping page 1 in PageGrid does).
    sheet.scrollToPage(0)
    assertEquals(0, sheet.activeIndex)
    assertEquals(0.0, sheet.pageOrigin(sheet.strip.slot(0)).y, 1.0)
  }

  @Test fun onlyVisibleAndAdjacentPagesAreRequestedInSixtyPagePdf() {
    val asset = Asset("a".repeat(64), 4096L, "application/pdf")
    val pages = List(60) { i -> NotePage(id = "p$i", width = 595f, height = 842f, pdf = PdfBackground(asset, i)) }
    val requestedDraw = mutableSetOf<Int>()
    var lastVisible = emptyList<String>()
    var lastPrefetch = emptyList<String>()
    val sheet = attach(pages) {
      it.onVisiblePages = { visible, prefetch ->
        lastVisible = visible.map { p -> p.id }
        lastPrefetch = prefetch.map { p -> p.id }
      }
      it.bitmap = { _, index ->
        if (index != null) requestedDraw += index
        null
      }
    }
    val bmp = createBitmap(1080, 1400)
    try {
      val canvas = Canvas(bmp)
      sheet.draw(canvas)
      // At page 0 (height ~1528 px on 1080×1400 viewport), only page 0 is visible and page 1 is prefetched.
      assertTrue("Solo le prime pagine devono essere visibili: $lastVisible", lastVisible.size <= 2)
      assertTrue("p0" in lastVisible)
      assertTrue("Prefetch limitato alle pagine adiacenti: $lastPrefetch", lastPrefetch.size <= 2)
      assertFalse("p10 non deve mai essere richiesta stando a pagina 1", "p10" in lastVisible || "p10" in lastPrefetch)
      assertTrue("Il disegno non deve chiedere pagine fuori vista: $requestedDraw", requestedDraw.all { it <= 1 })

      // Jump to page 30 -> visible & draw stay strictly local to the viewport around page 30.
      requestedDraw.clear()
      sheet.scrollToPage(30)
      sheet.draw(canvas)
      assertTrue("p30" in lastVisible)
      assertTrue(lastVisible.all { id -> id.removePrefix("p").toInt() in 29..31 })
      assertTrue(lastPrefetch.all { id -> id.removePrefix("p").toInt() in 28..32 })
      assertTrue(requestedDraw.all { it in 29..31 })
    } finally {
      bmp.recycle()
    }
  }

  @Test fun writingAndLassoOnSecondVisiblePageActivateItWithoutJumpingScroll() {
    val book = NotebookDocument(paginated = true, pages = listOf(
      NotePage(id = "p0"), NotePage(id = "p1"), NotePage(id = "p2"),
    ))
    val session = NotebookSession(book) { doc, _ -> doc.copy(revision = doc.revision + 1) }
    val activated = mutableListOf<Int>()
    val sheet = attach(session.state.value.document.pages, 0) { s ->
      s.commitPage = { before, edited -> session.editFrom(before, edited) }
      s.onActivePage = { idx ->
        activated += idx
        session.showPage(idx)
      }
    }
    // Pan down so bottom of page 0 and top ~445 px of page 1 are both on screen, while page 0 stays active.
    val view0 = requireNotNull(sheet.transform)
    sheet.display(view0.panBy(0.0, -600.0), fromScroll = true)
    assertEquals(0, sheet.activeIndex)
    val originBefore = requireNotNull(sheet.transform).origin

    // Start writing with stylus directly on page 1 (which is visible below the gap).
    val p1Start = sheet.pageToScreen(SheetPoint(200.0, 120.0), sheet.strip.slot(1))
    val p1End = sheet.pageToScreen(SheetPoint(500.0, 180.0), sheet.strip.slot(1))
    assertTrue("Il punto di pagina 1 deve essere dentro la finestra", p1Start.y in 0.0..1400.0)
    send(sheet, MotionEvent.ACTION_DOWN, p1Start.x.toFloat(), p1Start.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    send(sheet, MotionEvent.ACTION_MOVE, p1End.x.toFloat(), p1End.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    send(sheet, MotionEvent.ACTION_UP, p1End.x.toFloat(), p1End.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)

    assertEquals(1, sheet.activeIndex)
    assertEquals(1, session.state.value.index)
    assertEquals("Scrivere su pagina 2 non deve spostare la vista", originBefore, requireNotNull(sheet.transform).origin)
    assertTrue("Pagina 1 deve restare vuota", session.state.value.document.pages[0].strokes.isEmpty())
    assertEquals("Il tratto deve finire su pagina 2", 1, session.state.value.document.pages[1].strokes.size)
    val drawn = session.state.value.document.pages[1].strokes.single()
    assertEquals(200f, drawn.points.x(0), 2f)
    assertEquals(120f, drawn.points.y(0), 2f)

    // Switch to lasso and drag the stroke on page 1 live.
    val lasso = NotebookTools(selected = EditorTool.LASSO, rectangle = true, drawWithFinger = true, writingGuide = false)
    sheet.bind(session.state.value.document.pages, session.state.value.index, lasso, dark = false, paginated = true)
    val a = sheet.pageToScreen(SheetPoint(150.0, 80.0), sheet.strip.slot(1))
    val b = sheet.pageToScreen(SheetPoint(550.0, 220.0), sheet.strip.slot(1))
    send(sheet, MotionEvent.ACTION_DOWN, a.x.toFloat(), a.y.toFloat())
    send(sheet, MotionEvent.ACTION_MOVE, b.x.toFloat(), b.y.toFloat())
    send(sheet, MotionEvent.ACTION_UP, b.x.toFloat(), b.y.toFloat())
    assertEquals(setOf(drawn.id), sheet.selection.ids)

    val center = sheet.pageToScreen(SheetPoint(350.0, 150.0), sheet.strip.slot(1))
    send(sheet, MotionEvent.ACTION_DOWN, center.x.toFloat(), center.y.toFloat())
    send(sheet, MotionEvent.ACTION_MOVE, center.x.toFloat() + 60f, center.y.toFloat() + 40f)
    send(sheet, MotionEvent.ACTION_UP, center.x.toFloat() + 60f, center.y.toFloat() + 40f)
    val moved = session.state.value.document.pages[1].strokes.single()
    assertEquals(drawn.points.x(0) + 60f, moved.points.x(0), 3f)
    assertEquals(drawn.points.y(0) + 40f, moved.points.y(0), 3f)
  }

  @Test fun fingerPanStartingOnPeekingSecondPageDoesNotFlickerActivePage() {
    val pages = listOf(NotePage(id = "p0"), NotePage(id = "p1"))
    val activeCalls = mutableListOf<Int>()
    val sheet = attach(pages) { it.onActivePage = { idx -> activeCalls += idx } }
    // Pan down 500 px so page 0 fills top ~1028 px, gap ~27 px, page 1 peeks at bottom ~345 px.
    sheet.display(requireNotNull(sheet.transform).panBy(0.0, -500.0), fromScroll = true)
    assertEquals(0, sheet.activeIndex)
    activeCalls.clear()

    // Finger touches down inside peeking page 1 and drags down to scroll back up toward top of page 0.
    val peek = sheet.pageToScreen(SheetPoint(540.0, 120.0), sheet.strip.slot(1))
    assertTrue(peek.y in 1050.0..1390.0)
    send(sheet, MotionEvent.ACTION_DOWN, peek.x.toFloat(), peek.y.toFloat())
    send(sheet, MotionEvent.ACTION_MOVE, peek.x.toFloat(), peek.y.toFloat() + 200f)
    send(sheet, MotionEvent.ACTION_UP, peek.x.toFloat(), peek.y.toFloat() + 200f)

    assertEquals(0, sheet.activeIndex)
    assertTrue("Trascinare col dito partendo dal bordo di pagina 2 non deve far lampeggiare pagina 2: $activeCalls",
      activeCalls.isEmpty())
  }

  @Test fun nonActiveVisiblePagesRenderTextInkAndGapInLightAndDarkModes() {
    val redStroke = PenStroke("s1", Brush.MONOLINE, Color.RED, 20f, InkPoints.Builder().apply {
      add(200f, 300f, 0); add(600f, 300f, 20)
    }.build())
    val pages = listOf(
      NotePage(id = "p0", text = PageText("Prima pagina")),
      NotePage(id = "p1", text = PageText("Seconda pagina visibile"), strokes = listOf(redStroke)),
    )
    for (dark in listOf(false, true)) {
      val surroundColor = if (dark) 0xFF202024.toInt() else 0xFFD8D8DC.toInt()
      val paperColor = if (dark) Color.BLACK else Color.WHITE
      val sheet = attach(pages, dark = dark) { it.surround = surroundColor }
      // Pan so bottom of page 0, gap, and top 500 px of page 1 are all visible simultaneously.
      sheet.display(requireNotNull(sheet.transform).panBy(0.0, -800.0), fromScroll = true)
      assertEquals(0, sheet.activeIndex)
      val bmp = createBitmap(1080, 1400)
      sheet.draw(Canvas(bmp))

      // Gap pixel between page 0 and page 1 must be surroundColor.
      val gapY = ((sheet.strip.slot(0).bottom + sheet.strip.slot(1).top) / 2.0)
      val gapScreen = requireNotNull(sheet.transform).toScreen(SheetPoint(540.0, gapY))
      assertEquals("Lo spazio fra pagine deve mostrare il colore surround (dark=$dark)",
        surroundColor, bmp.getPixel(540, gapScreen.y.toInt()))

      // Red stroke on non-active visible page 1 must be painted.
      val strokeScreen = sheet.pageToScreen(SheetPoint(400.0, 300.0), sheet.strip.slot(1))
      assertEquals("Il tratto rosso di pagina 2 deve disegnarsi anche da non attiva (dark=$dark)",
        Color.RED, bmp.getPixel(strokeScreen.x.toInt(), strokeScreen.y.toInt()))

      // Text on non-active visible page 1 must paint non-paper ink pixels near the top-left text margin.
      val textTopLeft = sheet.pageToScreen(SheetPoint(72.0, 72.0), sheet.strip.slot(1))
      val textBottomRight = sheet.pageToScreen(SheetPoint(500.0, 170.0), sheet.strip.slot(1))
      var inkPixels = 0
      for (y in textTopLeft.y.toInt().coerceAtLeast(0) until textBottomRight.y.toInt().coerceAtMost(1400)) {
        for (x in textTopLeft.x.toInt().coerceAtLeast(0) until textBottomRight.x.toInt().coerceAtMost(1080)) {
          if (bmp.getPixel(x, y) != paperColor) inkPixels++
        }
      }
      assertTrue("Il testo di pagina 2 non attiva deve vedersi (dark=$dark, pixel=$inkPixels)", inkPixels > 30)
      bmp.recycle()
    }
  }

  @Test fun mixedPortraitAndLandscapePagesKeepUniformWidthAndAnchorAcrossReorder() {
    val portrait = NotePage(id = "v", width = 1080f, height = 1528f)
    val landscape = NotePage(id = "h", width = 1528f, height = 1080f)
    val pdf = NotePage(id = "f", width = 595f, height = 842f)
    val sheet = attach(listOf(portrait, landscape, pdf), index = 1)
    val view = requireNotNull(sheet.transform)
    // All three slots span full 1080 px viewport width at zoom 1.0.
    for (slot in sheet.strip.slots) {
      val rect = sheet.pageScreenRect(slot)
      assertEquals(1080f, rect.width(), 1f)
    }
    // Zoom to 1.5x centered on landscape page (764, 540), then reorder pages around it (keeping room below).
    val localTarget = SheetPoint(764.0, 540.0)
    sheet.restore(localTarget, 1.5)
    val reordered = listOf(pdf, landscape, portrait)
    sheet.bind(reordered, index = 1, sheet.tools, dark = false, paginated = true)
    assertEquals("h", sheet.page.id)
    assertEquals(1.5, requireNotNull(sheet.transform).zoom, 1e-4)
    val restoredLocal = sheet.screenToPage(requireNotNull(sheet.transform).viewport.center)
    assertEquals(localTarget.x, restoredLocal.x, 2.0)
    assertEquals(localTarget.y, restoredLocal.y, 2.0)
  }

  @Test fun wetInkUsesActivePageMatrixAndClipInsideContinuousStrip() {
    lateinit var fake: FakeWetSurface
    val pages = listOf(NotePage(id = "p0"), NotePage(id = "p1"), NotePage(id = "p2"))
    val wetPixels = createBitmap(1080, 1400)
    val sheet = attach(pages, index = 1) { s ->
      s.wet.surfaceFactory = { _, scene -> FakeWetSurface(context, scene, wetPixels).also { fake = it } }
    }
    sheet.wet.attach()
    val start = sheet.pageToScreen(SheetPoint(200.0, 300.0), sheet.strip.slot(1))
    val end = sheet.pageToScreen(SheetPoint(420.0, 340.0), sheet.strip.slot(1))
    send(sheet, MotionEvent.ACTION_DOWN, start.x.toFloat(), start.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    send(sheet, MotionEvent.ACTION_MOVE, end.x.toFloat(), end.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    assertTrue("Lo strato bagnato deve disegnare anche su pagina 2 della striscia", sheet.wet.drawing)
    assertTrue(fake.retained.isNotEmpty())
    val midX = ((start.x + end.x) / 2.0).toInt()
    val midY = ((start.y + end.y) / 2.0).toInt()
    assertNotEquals("Lo strato bagnato deve dipingere i pixel nel posto esatto di pagina 2", 0, wetPixels.getPixel(midX, midY))
    send(sheet, MotionEvent.ACTION_UP, end.x.toFloat(), end.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    assertEquals(1, sheet.pages[1].strokes.size)
    assertEquals(0, sheet.pages[0].strokes.size)
    wetPixels.recycle()
  }

  @Test fun readingPositionSavesAndRestoresLocalPageCoordinatesAcrossReorder() {
    val pages = List(5) { NotePage(id = "p$it") }
    val saved = DoubleArray(3)
    val first = attach(pages, index = 2) { it.lastView = saved }
    first.restore(SheetPoint(500.0, 620.0), 1.6)
    assertEquals(1.6, saved[0], 1e-6)
    assertEquals(500.0, saved[1], 1.0)
    assertEquals(620.0, saved[2], 1.0)

    // Reopen with two extra pages inserted before p2: local spot on p2 must still restore identically.
    val shifted = listOf(NotePage(id = "x0"), NotePage(id = "x1")) + pages
    val reopened = attach(shifted, index = 4) { it.lastView = saved.copyOf() }
    val view = requireNotNull(reopened.transform)
    assertEquals(1.6, view.zoom, 1e-4)
    val centerLocal = reopened.screenToPage(view.viewport.center)
    assertEquals(500.0, centerLocal.x, 2.0)
    assertEquals(620.0, centerLocal.y, 2.0)
  }

  @Test fun checkboxOnVisibleNonActivePageTogglesWithFingerAndStylusWithoutInk() {
    val checklist = PageText("Compito", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST))))
    val book = NotebookDocument(paginated = true, pages = listOf(NotePage(id = "p0"), NotePage(id = "p1", text = checklist)))
    val session = NotebookSession(book) { doc, _ -> doc.copy(revision = doc.revision + 1) }
    val sheet = attach(session.state.value.document.pages, 0) { s ->
      s.commitPage = { before, edited -> session.editFrom(before, edited) }
      s.onActivePage = { idx -> session.showPage(idx) }
    }
    sheet.display(requireNotNull(sheet.transform).panBy(0.0, -600.0), fromScroll = true)
    assertEquals(0, sheet.activeIndex)

    // Checkbox sits in the left list margin of line 0 on page 1 (~x=80, y=82 in page coords).
    val boxPt = sheet.pageToScreen(SheetPoint(80.0, 82.0), sheet.strip.slot(1))
    // 1. Finger tap (default panning=true) toggles checkbox on page 1 cleanly.
    send(sheet, MotionEvent.ACTION_DOWN, boxPt.x.toFloat(), boxPt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    send(sheet, MotionEvent.ACTION_UP, boxPt.x.toFloat(), boxPt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER, step = 40L)
    assertEquals(1, sheet.activeIndex)
    assertTrue("Tocco col dito su casella di pagina 2 deve spuntarla",
      session.state.value.document.pages[1].text.paragraphs.single().style.checked)
    assertTrue(session.state.value.document.pages[1].strokes.isEmpty())

    // Switch back to page 0 at same viewport so page 1 is non-active again, then tap with stylus.
    sheet.activatePage(0, notifySession = true)
    assertEquals(0, sheet.activeIndex)
    send(sheet, MotionEvent.ACTION_DOWN, boxPt.x.toFloat(), boxPt.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    send(sheet, MotionEvent.ACTION_UP, boxPt.x.toFloat(), boxPt.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS, step = 40L)
    assertEquals(1, sheet.activeIndex)
    assertFalse("Tocco con la penna su casella di pagina 2 deve togliere la spunta",
      session.state.value.document.pages[1].text.paragraphs.single().style.checked)
    assertTrue("La penna sulla casella non deve lasciare un tratto",
      session.state.value.document.pages[1].strokes.isEmpty())
  }

  @Test fun switchingPagesInTextModeKeepsKeyboardInputAliveAndProtectsPreviousPageSavedState() {
    val pages = listOf(NotePage(id = "p0", text = PageText("Uno")), NotePage(id = "p1", text = PageText("Due")))
    val savedViews = mutableMapOf<String, DoubleArray>()
    val p0Sel = intArrayOf(1, 3)
    val sheet = attach(pages, 0, tools = NotebookTools(selected = EditorTool.TEXT, writingGuide = false)) { s ->
      s.savedSelectionPageId = "p0"
      s.savedSelection = p0Sel
      s.onReadingView = { id, z, x, y ->
        savedViews.getOrPut(id) { DoubleArray(3) }.also { it[0] = z; it[1] = x; it[2] = y }
      }
    }
    sheet.editor.focusForTyping(false)
    val oldConn = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    sheet.display(requireNotNull(sheet.transform).panBy(0.0, -600.0), fromScroll = true)
    val p0ViewBefore = savedViews["p0"]?.copyOf()

    // Tap on visible page 1 in TEXT mode -> activates page 1 without corrupting p0's saved view or selection.
    val p1Tap = sheet.pageToScreen(SheetPoint(200.0, 100.0), sheet.strip.slot(1))
    send(sheet, MotionEvent.ACTION_DOWN, p1Tap.x.toFloat(), p1Tap.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    send(sheet, MotionEvent.ACTION_UP, p1Tap.x.toFloat(), p1Tap.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    assertEquals(1, sheet.activeIndex)
    assertArrayEquals("savedSelection di p0 non deve essere sovrascritta", intArrayOf(1, 3), p0Sel)
    if (p0ViewBefore != null) assertArrayEquals(p0ViewBefore, savedViews["p0"], 1e-6)
    // Old connection is retired (must not write to page 1); fresh InputConnection writes directly to page 1.
    oldConn.commitText("X", 1)
    assertEquals("Due", sheet.pages[1].text.value)
    assertEquals("Uno", sheet.pages[0].text.value)
    val freshConn = requireNotNull(sheet.editor.onCreateInputConnection(android.view.inputmethod.EditorInfo()))
    assertTrue(freshConn.commitText("!", 1))
    assertTrue(sheet.pages[1].text.value.contains("!"))
    assertEquals("Uno", sheet.pages[0].text.value)
  }

  @Test fun mixedWidthDeleteAndTwoToOneShrinkPreserveAlignmentAndAnchor() {
    // H5-1: deleting page 0 (width 1080) when pages 1..2 are PDF (width 595) must align new page 0 to y=0.
    val a4 = NotePage(id = "a4", width = 1080f, height = 1528f)
    val pdf1 = NotePage(id = "pdf1", width = 595f, height = 842f)
    val pdf2 = NotePage(id = "pdf2", width = 595f, height = 842f)
    val sheet = attach(listOf(a4, pdf1, pdf2), index = 0)
    sheet.bind(listOf(pdf1, pdf2), index = 0, sheet.tools, dark = false, paginated = true)
    assertEquals("pdf1", sheet.page.id)
    assertEquals(0.0, sheet.pageOrigin(sheet.strip.slot(0)).y, 1.0)

    // H5-2: shrinking 2 -> 1 page while viewing the top of page 1 must stay anchored to page 1's local point.
    val p0 = NotePage(id = "s0", width = 1080f, height = 1528f)
    val p1 = NotePage(id = "s1", width = 1080f, height = 1528f)
    val sheet2 = attach(listOf(p0, p1), index = 1)
    sheet2.restore(SheetPoint(540.0, 720.0), 1.5)
    val beforeLocal = sheet2.screenToPage(requireNotNull(sheet2.transform).viewport.center)
    sheet2.bind(listOf(p1), index = 0, sheet2.tools, dark = false, paginated = true)
    assertEquals("s1", sheet2.page.id)
    assertFalse(sheet2.strip.continuous)
    val afterLocal = sheet2.screenToPage(requireNotNull(sheet2.transform).viewport.center)
    assertEquals(beforeLocal.x, afterLocal.x, 2.0)
    assertEquals(beforeLocal.y, afterLocal.y, 2.0)
  }

  @Test fun narrowNonActivePageAndBlankChecklistParagraphDrawWithoutCrashing() {
    val narrow = NotePage(id = "narrow", width = 128.4f, height = 200f, text = PageText("x"))
    val blankCheck = NotePage(id = "blankCheck", width = 1080f, height = 1528f,
      text = PageText("", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.CHECKLIST)))))
    val sheet = attach(listOf(NotePage(id = "p0"), narrow, blankCheck), index = 0)
    sheet.display(requireNotNull(sheet.transform).panBy(0.0, -1400.0), fromScroll = true)
    val bmp = createBitmap(1080, 1400)
    try {
      sheet.draw(Canvas(bmp))
    } finally {
      bmp.recycle()
    }
  }

  @Test fun laserClearsOnPageChangeGrayMarginDoesNotSwitchPageAndPeekingTapePanDoesNotFlicker() {
    val tape = PenStroke("t1", Brush.TAPE, 0xFFF8E7A6.toInt(), 36f, InkPoints.Builder().apply {
      add(200f, 180f, 0); add(500f, 180f, 20)
    }.build())
    val stroke0 = PenStroke("k0", Brush.MONOLINE, Color.BLACK, 6f, InkPoints.Builder().apply {
      add(200f, 200f, 0); add(400f, 200f, 20)
    }.build())
    val pages = listOf(NotePage(id = "p0", strokes = listOf(stroke0)), NotePage(id = "p1", strokes = listOf(tape)))
    val activeEvents = mutableListOf<Int>()
    val sheet = attach(pages, 0, tools = NotebookTools(selected = EditorTool.LASER, writingGuide = false)) {
      it.onActivePage = { idx -> activeEvents += idx }
    }
    // M2: draw laser on page 0, then activate page 1 -> laser trail is cleared and doesn't teleport onto page 1.
    val lp1 = sheet.pageToScreen(SheetPoint(200.0, 300.0), sheet.strip.slot(0))
    val lp2 = sheet.pageToScreen(SheetPoint(400.0, 300.0), sheet.strip.slot(0))
    send(sheet, MotionEvent.ACTION_DOWN, lp1.x.toFloat(), lp1.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    send(sheet, MotionEvent.ACTION_MOVE, lp2.x.toFloat(), lp2.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    send(sheet, MotionEvent.ACTION_UP, lp2.x.toFloat(), lp2.y.toFloat(), MotionEvent.TOOL_TYPE_STYLUS)
    sheet.activatePage(1, notifySession = false)
    val bmp = createBitmap(1080, 1400)
    sheet.draw(Canvas(bmp))
    val teleported = sheet.pageToScreen(SheetPoint(300.0, 300.0), sheet.strip.slot(1))
    if (teleported.y in 0.0..1399.0) {
      assertEquals("La scia laser di pagina 1 non deve teletrasportarsi su pagina 2", Color.WHITE,
        bmp.getPixel(teleported.x.toInt(), teleported.y.toInt()))
    }
    bmp.recycle()

    // M7: at 75% zoom (D43), touching gray margin beside page 1 must NOT switch active page or clear selection on page 0.
    sheet.bind(pages, 0, NotebookTools(selected = EditorTool.PEN, writingGuide = false), dark = false, paginated = true)
    sheet.restore(SheetPoint(540.0, 900.0), 0.75)
    sheet.selection.select(setOf("k0"))
    activeEvents.clear()
    val p1MidY = sheet.pageToScreen(SheetPoint(200.0, 180.0), sheet.strip.slot(1)).y.toFloat()
    assertTrue(p1MidY in 0f..1400f)
    send(sheet, MotionEvent.ACTION_DOWN, 10f, p1MidY, MotionEvent.TOOL_TYPE_STYLUS)
    send(sheet, MotionEvent.ACTION_UP, 10f, p1MidY, MotionEvent.TOOL_TYPE_STYLUS)
    assertEquals(0, sheet.activeIndex)
    assertEquals(setOf("k0"), sheet.selection.ids)
    assertTrue(activeEvents.isEmpty())

    // M8: finger pan starting on peeking page 1's study tape does NOT flicker activeIndex; stationary tap DOES uncover it.
    sheet.clearSelection()
    sheet.restore(SheetPoint(540.0, 1200.0), 1.0)
    assertEquals(0, sheet.activeIndex)
    activeEvents.clear()
    val tapePt = sheet.pageToScreen(SheetPoint(350.0, 180.0), sheet.strip.slot(1))
    assertTrue(tapePt.y in 0.0..1400.0)
    send(sheet, MotionEvent.ACTION_DOWN, tapePt.x.toFloat(), tapePt.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    send(sheet, MotionEvent.ACTION_MOVE, tapePt.x.toFloat(), tapePt.y.toFloat() + 200f, MotionEvent.TOOL_TYPE_FINGER)
    send(sheet, MotionEvent.ACTION_UP, tapePt.x.toFloat(), tapePt.y.toFloat() + 200f, MotionEvent.TOOL_TYPE_FINGER)
    assertEquals(0, sheet.activeIndex)
    assertTrue("Trascinare partendo da un nastro di pagina 2 non deve far lampeggiare pagina 2: $activeEvents",
      activeEvents.isEmpty())
    assertFalse(sheet.study.isRevealed("t1"))

    val tapePt2 = sheet.pageToScreen(SheetPoint(350.0, 180.0), sheet.strip.slot(1))
    send(sheet, MotionEvent.ACTION_DOWN, tapePt2.x.toFloat(), tapePt2.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER)
    send(sheet, MotionEvent.ACTION_UP, tapePt2.x.toFloat(), tapePt2.y.toFloat(), MotionEvent.TOOL_TYPE_FINGER, step = 30L)
    assertEquals(1, sheet.activeIndex)
    assertTrue("Un tocco fermo sul nastro di pagina 2 deve scoprirlo", sheet.study.isRevealed("t1"))
  }

  @Test fun sheetBitmapsRendersVisibleBeforePrefetchWithoutEvictionThrashing() {
    val pdfBytes = folder.newFile("fake.pdf").apply { writeBytes("%PDF-1.4\n%%EOF\n".toByteArray()) }
    val asset = Asset(NotebookArchive.sha256(pdfBytes), pdfBytes.length(), "application/pdf")
    val store = NotebookStore(folder.newFolder())
    val pages = List(20) { i -> NotePage(id = "pdf-$i", width = 595f, height = 842f, pdf = PdfBackground(asset, i)) }
    val saved = store.save(NotebookDocument(paginated = true, pages = pages), mapOf(asset.sha256 to pdfBytes))
    val renderOrder = Collections.synchronizedList(ArrayList<Pair<Int, Int>>())
    var opens = 0
    val media = NotebookMedia(context, store) { _, _ ->
      opens++
      object : NotebookPdf {
        override val count = 20
        override val locked = false
        override suspend fun size(index: Int) = IntSize(595, 842)
        override suspend fun render(index: Int, target: IntSize) =
          createBitmap(target.width, target.height).also {
            renderOrder += index to maxOf(target.width, target.height)
          }.asImageBitmap()
        override fun close() {}
      }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Tight 32 MiB cache (192 MB device tier) while straddling 2 visible A4 PDF pages + 2 prefetch pages.
    val bitmaps = SheetBitmaps(saved.info.id, media, scope, maxBytes = 32 shl 20)
    val bmp = createBitmap(1080, 1400)
    try {
      val sheet = attach(saved.pages, index = 10) { s ->
        s.bitmap = { a, idx -> bitmaps.get(s, a, idx, allowLoad = true) }
        s.onVisiblePages = { vis, pre -> bitmaps.bindVisible(vis, pre, emptySet(), s, allowPrefetch = true) }
      }
      // Position across the boundary between page 10 and page 11 so both are visible simultaneously.
      sheet.display(requireNotNull(sheet.transform).panBy(0.0, -600.0), fromScroll = true)
      val visibleIndices = sheet.visiblePages().map { it.pdf!!.index }
      assertEquals(listOf(10, 11), visibleIndices)
      val canvas = Canvas(bmp)
      // Draw several frames, letting background IO + main looper complete fully.
      repeat(8) {
        sheet.draw(canvas)
        Thread.sleep(60)
        idle(50)
      }
      val renderedPages = renderOrder.map { it.first }
      assertTrue("Le pagine visibili 10 e 11 devono caricarsi: $renderOrder", 10 in renderedPages && 11 in renderedPages)
      // First two renders must be visible pages (10, 11), NEVER prefetch pages (9, 12) jumping ahead!
      assertTrue("Le pagine visibili devono precedere il prefetch: $renderOrder",
        renderedPages.take(2).toSet() == setOf(10, 11))
      // Bounded total renders: zero infinite eviction/thrashing loop!
      assertTrue("Nessun ciclo di sfratto LRU/thrashing (render totali=${renderOrder.size}): $renderOrder",
        renderOrder.size <= 4)
      // Both visible pages stay cached on subsequent draws.
      val before = renderOrder.size
      sheet.draw(canvas)
      Thread.sleep(60)
      idle(50)
      assertEquals("A pagina ferma le pagine visibili restano in cache senza rilanci", before, renderOrder.size)
      assertEquals("Una sola sessione PDF aperta per tutto il giro", 1, opens)
    } finally {
      bmp.recycle()
      bitmaps.dispose()
      scope.cancel()
    }
  }
}
