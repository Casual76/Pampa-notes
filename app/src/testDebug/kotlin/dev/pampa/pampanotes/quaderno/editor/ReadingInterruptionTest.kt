package dev.pampa.pampanotes.quaderno.editor

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** D47–D49 · La barra e il lancio appartengono alla finestra e alla geometria su cui sono nati. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h1400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReadingInterruptionTest {
  private val activity = Robolectric.buildActivity(Activity::class.java).setup()
  private val tools = NotebookTools(writingGuide = false)
  private val pages = List(80) { NotePage(id = "page-$it") }
  private val sheet = NotebookSheet(activity.get())
  private val interactions = mutableListOf<Boolean>()
  // Come in SheetLiveTest, separa le finestre temporali dei VelocityTracker riusati da Robolectric.
  private companion object {
    val nextStart = AtomicLong(60_000L)
  }
  private var time = nextStart.getAndAdd(60_000L)
  private var down = 0L

  @After fun close() { activity.pause().stop().destroy() }

  private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

  private fun layout(width: Int = 1080, height: Int = 1400) {
    sheet.layoutParams = FrameLayout.LayoutParams(width, height)
    sheet.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, width, height)
  }

  private fun open(list: List<NotePage> = pages) {
    sheet.wet.surfaceFactory = { _, _ -> null }
    activity.get().setContentView(FrameLayout(activity.get()).apply {
      addView(sheet, FrameLayout.LayoutParams(1080, 1400))
    })
    idle(0)
    sheet.bind(list, 0, tools, dark = false, paginated = true)
    layout()
    sheet.onInteractingChange = { interactions += it }
  }

  private fun finger(action: Int, x: Float, y: Float) {
    time += 10
    if (action == MotionEvent.ACTION_DOWN) {
      time += 1000
      down = time
    }
    // Android può riutilizzare subito lo stesso id, anche senza CANCEL per il gesto precedente.
    val props = MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER }
    val coords = MotionEvent.PointerCoords().also { it.x = x; it.y = y; it.pressure = 1f }
    val event = MotionEvent.obtain(down, time, action, 1, arrayOf(props), arrayOf(coords), 0, 0,
      1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
  }

  private fun fling() {
    finger(MotionEvent.ACTION_DOWN, 540f, 1000f)
    for (i in 1..6) finger(MotionEvent.ACTION_MOVE, 540f, 1000f - i * 100f)
    finger(MotionEvent.ACTION_UP, 540f, 400f)
    assertTrue(sheet.scroll.moving)
  }

  private fun grab(): Float {
    assertTrue(sheet.scroll.page(true))
    val bar = requireNotNull(sheet.scroll.thumb())
    finger(MotionEvent.ACTION_DOWN, bar.centerX(), bar.centerY())
    finger(MotionEvent.ACTION_MOVE, bar.centerX(), 500f)
    assertTrue(sheet.scroll.dragging)
    assertTrue(sheet.activeIndex > 1)
    return bar.centerX()
  }

  private fun assertStopped() {
    assertFalse(sheet.scroll.moving)
    assertFalse(sheet.scroll.dragging)
    assertFalse(interactions.last())
    val index = sheet.activeIndex
    val view = requireNotNull(sheet.transform)
    idle(3000)
    assertEquals(index, sheet.activeIndex)
    assertEquals(view.readingPoint, sheet.transform!!.readingPoint)
    assertEquals(view.zoom, sheet.transform!!.zoom, 0.0)
  }

  private fun interruptFling(interrupt: () -> Unit) {
    open()
    sheet.scrollToPage(10)
    fling()
    var requests = 0
    sheet.onVisiblePages = { _, _ -> requests++ }
    interrupt()
    assertStopped()
    assertEquals(0, requests)
    assertEquals(listOf(true, false), interactions)
  }

  @Test fun losingWindowFocusStopsWithoutRequestingMorePages() = interruptFling {
    sheet.onWindowFocusChanged(false)
    sheet.onWindowFocusChanged(false)
  }

  @Test fun hidingTheSheetStopsWithoutRequestingMorePages() = interruptFling {
    sheet.onVisibilityAggregated(false)
    sheet.onVisibilityAggregated(false)
  }

  private fun nextTapAfterGrab(interrupt: () -> Unit) {
    open()
    grab()
    val index = sheet.activeIndex
    val point = sheet.transform!!.readingPoint
    interrupt()
    finger(MotionEvent.ACTION_DOWN, 200f, 950f)
    assertFalse(sheet.scroll.dragging)
    finger(MotionEvent.ACTION_UP, 200f, 950f)
    assertEquals(index, sheet.activeIndex)
    assertEquals(point, sheet.transform!!.readingPoint)
  }

  @Test fun focusRoundTripReleasesTheBarEvenWithoutCancel() = nextTapAfterGrab {
    sheet.onWindowFocusChanged(false)
    assertFalse(sheet.scroll.dragging)
    sheet.onWindowFocusChanged(true)
  }

  @Test fun visibilityRoundTripReleasesTheBarEvenWithoutCancel() = nextTapAfterGrab {
    sheet.onVisibilityAggregated(false)
    assertFalse(sheet.scroll.dragging)
    sheet.onVisibilityAggregated(true)
  }

  @Test fun freshDownCannotInheritAnUnfinishedDrag() = nextTapAfterGrab {}

  @Test fun rotationDoesNotReinterpretTheOldBarReleaseInTheNewViewport() {
    open()
    val x = grab()
    val index = sheet.activeIndex
    layout(1400, 800)
    val point = sheet.transform!!.readingPoint
    assertFalse(sheet.scroll.dragging)
    finger(MotionEvent.ACTION_UP, x, 500f)
    assertEquals(index, sheet.activeIndex)
    assertEquals(point, sheet.transform!!.readingPoint)
    assertStopped()
  }

  @Test fun resizingDuringDecelerationStopsTheNextFrame() {
    open()
    fling()
    layout(1000, 800)
    assertStopped()
  }

  @Test fun zoomAndResetStopEvenAtTheRequestedZoom() {
    open()
    sheet.scrollToPage(10)
    fling()
    sheet.zoomStep(1.25)
    assertEquals(1.25, sheet.transform!!.zoom, 0.0)
    assertStopped()
    repeat(2) {
      fling()
      sheet.resetZoom()
      assertEquals(1.0, sheet.transform!!.zoom, 0.0)
      assertStopped()
    }
  }

  @Test fun controlWheelZoomDiscardsTheOldDragAndKeepsThePointerAnchored() {
    open()
    val x = grab()
    val view = sheet.transform!!
    val focus = ScreenPoint(240.0, 460.0)
    val mouse = MotionEvent.PointerProperties().apply { id = 2; toolType = MotionEvent.TOOL_TYPE_MOUSE }
    val coords = MotionEvent.PointerCoords().apply {
      this.x = focus.x.toFloat()
      y = focus.y.toFloat()
      setAxisValue(MotionEvent.AXIS_VSCROLL, 1f)
    }
    val wheel = MotionEvent.obtain(time, time, MotionEvent.ACTION_SCROLL, 1, arrayOf(mouse), arrayOf(coords),
      KeyEvent.META_CTRL_ON, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    try { assertTrue(sheet.dispatchGenericMotionEvent(wheel)) } finally { wheel.recycle() }
    assertFalse(sheet.scroll.dragging)
    finger(MotionEvent.ACTION_UP, x, 500f)
    val zoomed = sheet.transform!!
    assertTrue(zoomed.zoom > view.zoom)
    assertEquals(view.toSheet(focus).x, zoomed.toSheet(focus).x, .01)
    assertEquals(view.toSheet(focus).y, zoomed.toSheet(focus).y, .01)
    assertStopped()
  }

  @Test fun hidingWhilePublishingANewPageDoesNotScheduleAnotherFrameOrPrefetch() {
    open()
    fling()
    var requests = 0
    sheet.onVisiblePages = { _, _ ->
      requests++
      if (requests == 1) {
        assertTrue(sheet.scroll.moving)
        sheet.onVisibilityAggregated(false)
      }
    }
    idle(3000)
    assertEquals(1, requests)
    assertFalse(sheet.scroll.moving)
  }

  @Test fun precedingPageResizeStopsEvenIfTheActivePageIsUnchanged() {
    open()
    sheet.scrollToPage(10)
    fling()
    val changed = pages.toMutableList()
    changed[9] = changed[9].copy(height = 2500f)
    sheet.bind(changed, 10, tools, dark = false, paginated = true)
    assertStopped()
  }

  @Test fun switchingToHorizontalPagingEndsTheGrabBeforeTheOldUp() {
    open()
    val x = grab()
    val index = sheet.activeIndex
    sheet.bind(pages, index, tools, dark = false, paginated = true, horizontalPaging = true)
    assertFalse(sheet.scroll.dragging)
    finger(MotionEvent.ACTION_UP, x, 500f)
    assertFalse(sheet.strip.continuous)
    assertEquals(index, sheet.activeIndex)
    assertStopped()
  }

  @Test fun changingPaperSizeLocallyStopsBeforeTheNextLayout() {
    open()
    fling()
    sheet.change(sheet.page.copy(height = 2200f))
    assertFalse(sheet.scroll.moving)
    layout()
    assertStopped()
  }

  @Test fun measuredTextOverflowChangesTheScrollableHeight() {
    val page = NotePage(id = "single", height = 4000f)
    open(listOf(page))
    fling()
    sheet.bind(page.copy(text = PageText("Riga\n".repeat(300))), tools, dark = false, paginated = true)
    layout()
    assertTrue(sheet.transform!!.sheetHeight > page.height)
    assertStopped()
  }

  @Test fun sameViewportAndContentUpdatesKeepTheFlingAcrossAutomaticPageChanges() {
    open()
    fling()
    val updated = pages.mapIndexed { i, page -> page.copy(text = PageText("Riga $i")) }
    sheet.bind(updated, sheet.activeIndex, tools, dark = false, paginated = true)
    layout()
    assertTrue(sheet.scroll.moving)
    sheet.onActivePage = { sheet.bind(updated, it, tools, dark = false, paginated = true) }
    idle(3000)
    assertTrue(sheet.activeIndex >= 2)
    assertFalse(sheet.scroll.moving)
    assertEquals(listOf(true, false), interactions)
  }

  @Test fun sameLayoutKeepsTheGrabAndCancelReleasesWithoutMoving() {
    open()
    val x = grab()
    layout()
    assertTrue(sheet.scroll.dragging)
    val index = sheet.activeIndex
    finger(MotionEvent.ACTION_MOVE, x, 800f)
    assertTrue(sheet.activeIndex > index)
    val point = sheet.transform!!.readingPoint
    finger(MotionEvent.ACTION_CANCEL, x, 1000f)
    assertEquals(point, sheet.transform!!.readingPoint)
    assertStopped()
  }

  @Test fun restoringAnExplicitPointStopsTheOldVelocity() {
    open()
    sheet.scrollToPage(10)
    fling()
    sheet.restore(dev.pampa.pampanotes.core.quaderno.input.SheetPoint(500.0, 800.0), 2.0)
    assertStopped()
  }

  @Test fun jumpToPageCannotBeUndoneByThePreviousBarRelease() {
    open()
    val x = grab()
    sheet.scrollToPage(40)
    finger(MotionEvent.ACTION_UP, x, 500f)
    assertEquals(40, sheet.activeIndex)
    assertStopped()
  }

  @Test fun hidingWhileTheFingerIsDownDoesNotFlingOnLateRelease() {
    open()
    finger(MotionEvent.ACTION_DOWN, 540f, 1000f)
    for (i in 1..6) finger(MotionEvent.ACTION_MOVE, 540f, 1000f - i * 100f)
    sheet.onVisibilityAggregated(false)
    val point = sheet.transform!!.readingPoint
    finger(MotionEvent.ACTION_UP, 540f, 400f)
    assertStopped()
    assertEquals(point, sheet.transform!!.readingPoint)
  }
}
